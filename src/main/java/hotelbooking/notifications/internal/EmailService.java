package hotelbooking.notifications.internal;

import hotelbooking.notifications.NotificationSender;
import hotelbooking.notifications.internal.RedisStreamBroker.Delivery;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

/**
 * P12c Step 2: email service. Reads notes from the broker every 200 ms on its own connections and records
 * each emailed note id, so a redelivered note is emailed once (unless it stops between send and record).
 */
public class EmailService {
    /** The email service's own record of handled notes (its inbox). */
    public interface EmailLog {
        /** True the first time a note id is recorded, false afterwards. */
        boolean record(long noteId, String reservationId) throws SQLException;
    }

    private final DataSource database;
    private final RedisStreamBroker broker;
    private final NotificationSender sender;
    private final CountDownLatch stopping = new CountDownLatch(1);

    /** database: the email service's own single-connection hotel pool; sender: the P10 email sender. */
    public EmailService(DataSource database, RedisStreamBroker broker, NotificationSender sender) {
        this.database = database;
        this.broker = broker;
        this.sender = sender;
    }

    /**
     * Sends the note's email unless already handled; true if an email went out. Dedup is by note id, not
     * broker entry id: a note published twice arrives as two entries with one note id.
     */
    public static boolean handle(Delivery delivery, EmailLog emails, NotificationSender sender) throws SQLException {
        Note note = delivery.note();
        if (!emails.record(note.id(), note.reservationId())) {
            System.out.println("Note " + note.id() + " again: already handled, no second email.");
            return false;
        }
        sender.sendConfirmation(note.confirmation());
        System.out.println("Email for " + note.reservationId() + " sent (note " + note.id() + ").");
        return true;
    }

    /** The emails table, within one transaction on the email service's own connection. */
    public static class PostgresEmailLog implements EmailLog {
        private final Connection connection;

        public PostgresEmailLog(Connection connection) {
            this.connection = connection;
        }

        /** The primary key decides: a row is returned only if the note id is new. */
        @Override
        public boolean record(long noteId, String reservationId) throws SQLException {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO emails (note_id, reservation_id) VALUES (?, ?) ON CONFLICT (note_id) DO NOTHING RETURNING note_id")) {
                insert.setLong(1, noteId);
                insert.setString(2, reservationId);
                try (ResultSet row = insert.executeQuery()) {
                    return row.next();
                }
            }
        }
    }

    public void start() {
        Thread loop = new Thread(this::run, "email-service");
        loop.setDaemon(true);
        loop.start();
    }

    public void stop() {
        stopping.countDown();
    }

    public int passOnce() throws SQLException {
        int handled = 0;
        for (Delivery delivery : broker.read()) {
            try (Connection connection = database.getConnection()) {
                connection.setAutoCommit(false);
                handle(delivery, new PostgresEmailLog(connection), sender);
                connection.commit();
            }
            /*
             * Acknowledge only after commit: if killed before this, the broker redelivers the pending note
             * after restart and the emails table decides whether a second email is sent.
             */
            broker.acknowledge(delivery);
            handled++;
        }
        return handled;
    }

    private void run() {
        boolean failing = false;
        boolean ready = false;
        while (stopping.getCount() > 0) {
            int handled;
            try {
                if (!ready) {
                    broker.ensureGroup();
                    ready = true;
                }
                handled = passOnce();
            } catch (Exception error) {
                /* Loop boundary, as in the relay: log once, then retry every second. */
                if (!failing) System.out.println("Email service: " + OutboxRelay.describe(error) + " - trying again every second.");
                failing = true;
                ready = false;
                OutboxRelay.reconnectQuietly(broker);
                if (pause(1000)) return;
                continue;
            }
            if (failing) {
                System.out.println("Email service: reading again.");
                failing = false;
            }
            if (handled == 0 && pause(200)) return;
        }
    }

    /** Waits up to the given time, returning early on stop; true when the service should stop. */
    private boolean pause(long milliseconds) {
        try {
            return stopping.await(milliseconds, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return true;
        }
    }
}
