package hotelbooking.notifications.internal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;
import javax.sql.DataSource;

/**
 * P12c Step 2: relay that publishes outbox notes to the broker (publish, then mark sent) every 200 ms on
 * its own connection. Errors are logged and the next pass retries; the relay never stops on a failure.
 */
public class OutboxRelay {
    /**
     * SQLSTATE classes for an unreachable database: 08 connection exception, 57 operator intervention
     * (shutting down, starting up). Same rule as the payments database.
     */
    private static final String[] UNREACHABLE_CLASSES = {"08", "57"};

    /** The outbox table as seen by one relay pass, within one transaction. */
    public interface Outbox {
        /** Oldest unsent note, locked for this pass; null if none. */
        Note lockNextUnsent() throws SQLException;

        void markSent(long noteId) throws SQLException;
    }

    public interface Publisher {
        void publish(Note note);

        void reconnect();
    }

    private final DataSource database;
    private final Publisher broker;
    private final LongConsumer beforeMark;
    private final CountDownLatch stopping = new CountDownLatch(1);

    /** database: the relay's own single-connection hotel pool; beforeMark: hook for P12c Step 2's crash switch. */
    public OutboxRelay(DataSource database, Publisher broker, LongConsumer beforeMark) {
        this.database = database;
        this.broker = broker;
        this.beforeMark = beforeMark;
    }

    /**
     * Publishes the oldest unsent note, then marks it sent; false if none. Publish-before-mark gives
     * at-least-once: a crash in between only republishes (the email service dedups); the reverse loses it.
     */
    public static boolean relayOne(Outbox outbox, Publisher broker, LongConsumer beforeMark) throws SQLException {
        Note note = outbox.lockNextUnsent();
        if (note == null) return false;
        broker.publish(note);           /* 1. publish */
        beforeMark.accept(note.id());
        outbox.markSent(note.id());     /* 2. only then mark sent */
        return true;
    }

    /** JDBC Outbox for one pass: one transaction, one note. */
    public static class PostgresOutbox implements Outbox {
        private final Connection connection;

        public PostgresOutbox(Connection connection) {
            this.connection = connection;
        }

        /**
         * FOR UPDATE SKIP LOCKED: the row stays locked until this pass commits; a relay in another app
         * instance skips it instead of publishing it concurrently.
         */
        @Override
        public Note lockNextUnsent() throws SQLException {
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT id, event, reservation_id, payload::text AS payload FROM outbox WHERE NOT sent
                    ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED""");
                 ResultSet row = select.executeQuery()) {
                if (!row.next()) return null;
                return new Note(row.getLong("id"), row.getString("event"), row.getString("reservation_id"),
                    row.getString("payload"));
            }
        }

        @Override
        public void markSent(long noteId) throws SQLException {
            try (PreparedStatement mark = connection.prepareStatement("UPDATE outbox SET sent = true WHERE id = ?")) {
                mark.setLong(1, noteId);
                mark.executeUpdate();
            }
        }
    }

    public void start() {
        Thread loop = new Thread(this::run, "outbox-relay");
        loop.setDaemon(true);
        loop.start();
    }

    public void stop() {
        stopping.countDown();
    }

    /**
     * One pass: one transaction, one note. A failure before commit closes the connection uncommitted,
     * rolling back the pass and releasing the row lock.
     */
    public boolean passOnce() throws SQLException {
        try (Connection connection = database.getConnection()) {
            connection.setAutoCommit(false);
            boolean published = relayOne(new PostgresOutbox(connection), broker, beforeMark);
            connection.commit();
            return published;
        }
    }

    private void run() {
        boolean failing = false;
        while (stopping.getCount() > 0) {
            boolean published;
            try {
                published = passOnce();
            } catch (Exception error) {
                /* Loop boundary for every failure: log once, then retry quietly every second until it recovers. */
                if (!failing) System.out.println("Relay: " + describe(error) + " - trying again every second.");
                failing = true;
                reconnectQuietly(broker);
                if (pause(1000)) return;
                continue;
            }
            if (failing) {
                System.out.println("Relay: publishing again.");
                failing = false;
            }
            /* Idle: poll again in 200 ms; after a note, poll immediately. */
            if (!published && pause(200)) return;
        }
    }

    /** Waits up to the given time, returning early on stop; true when the relay should stop. */
    private boolean pause(long milliseconds) {
        try {
            return stopping.await(milliseconds, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return true;
        }
    }

    /** Log text for the relay and email service: which store did not answer, otherwise the error itself. */
    static String describe(Throwable error) {
        if (RedisStreamBroker.didNotAnswer(error)) return "the broker did not answer";
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLTransientConnectionException) return "the hotel database did not answer";
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                for (String unreachable : UNREACHABLE_CLASSES) {
                    if (sql.getSQLState().startsWith(unreachable)) return "the hotel database did not answer";
                }
            }
        }
        return error.toString();
    }

    /**
     * Drops the broker connection after a failure so the next pass reconnects; if dropping fails while
     * the broker is down, the next pass deals with it.
     */
    static void reconnectQuietly(Publisher broker) {
        try {
            broker.reconnect();
        } catch (RuntimeException ignored) {
            /* ignored: the next pass retries */
        }
    }
}
