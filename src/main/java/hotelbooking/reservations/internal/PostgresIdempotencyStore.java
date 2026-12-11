package hotelbooking.reservations.internal;

import hotelbooking.reservations.IdempotencyStore;
import hotelbooking.reservations.KeyClaim;
import jakarta.persistence.EntityManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.time.Duration;

import org.hibernate.Session;

/**
 * Idempotency keys in PostgreSQL, on the connection holding the request's transaction, so the key and the
 * booking commit together. Plain JDBC, not JPA: a failed JPA statement marks the transaction rollback-only,
 * but a retry is detected by a failing INSERT and its 201 must still commit.
 */
public class PostgresIdempotencyStore implements IdempotencyStore {
    /** SQLSTATE unique_violation: the key already exists, so this request is a retry. */
    private static final String UNIQUE_VIOLATION = "23505";

    /**
     * ADR-005: keys are kept 24 hours, well beyond any client's retry window; deleting them sooner would
     * turn a late retry into a new booking.
     */
    public static final Duration KEEP_KEYS = Duration.ofHours(24);

    private final EntityManager db;

    /**
     * Cleanup job: deletes keys older than keep and returns the count. Must run in a transaction
     * (Main runs it at start-up, then hourly).
     */
    public static int deleteExpired(EntityManager db, Duration keep) {
        return db.createNativeQuery("DELETE FROM idempotency_keys WHERE created_at < now() - make_interval(secs => ?1)")
            .setParameter(1, (double) keep.toSeconds())
            .executeUpdate();
    }

    public PostgresIdempotencyStore(EntityManager db) {
        this.db = db;
    }

    @Override
    public KeyClaim claim(String key, String requestHash) {
        return db.unwrap(Session.class).doReturningWork(connection -> {
            /*
             * Savepoint so a refused INSERT rolls back only this statement; otherwise PostgreSQL aborts the
             * request's whole transaction and the SELECT below cannot run.
             */
            Savepoint savepoint = connection.setSavepoint("claim_key");
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO idempotency_keys (key, request_hash) VALUES (?, ?)")) {
                insert.setString(1, key);
                insert.setString(2, requestHash);
                insert.executeUpdate(); /* INSERT now: the primary key answers here */
            } catch (SQLException failure) {
                if (!UNIQUE_VIOLATION.equals(failure.getSQLState())) {
                    throw failure; /* any other failure is a real fault, not a retry */
                }
                connection.rollback(savepoint);
                return stored(connection, key);
            }
            connection.releaseSavepoint(savepoint);
            return new KeyClaim(true, null, null);
        });
    }

    /** The hash and the reservation the first request stored under this key. */
    private static KeyClaim stored(Connection connection, String key) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT request_hash, reservation_id FROM idempotency_keys WHERE key = ?")) {
            select.setString(1, key);
            try (ResultSet row = select.executeQuery()) {
                row.next();
                return new KeyClaim(false, row.getString("request_hash"), row.getString("reservation_id"));
            }
        }
    }

    @Override
    public void complete(String key, String reservationId) {
        update("UPDATE idempotency_keys SET reservation_id = ? WHERE key = ?", reservationId, key);
    }

    @Override
    public void release(String key) {
        update("DELETE FROM idempotency_keys WHERE key = ?", key);
    }

    @Override
    public void releaseFor(String reservationId) {
        update("DELETE FROM idempotency_keys WHERE reservation_id = ?", reservationId);
    }

    private void update(String sql, String... values) {
        db.unwrap(Session.class).doWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int index = 0; index < values.length; index++) {
                    statement.setString(index + 1, values[index]);
                }
                statement.executeUpdate();
            }
        });
    }
}
