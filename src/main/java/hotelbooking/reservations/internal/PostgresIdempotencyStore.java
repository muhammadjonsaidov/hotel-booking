package hotelbooking.reservations.internal;

import hotelbooking.reservations.IdempotencyStore;
import hotelbooking.reservations.KeyClaim;
import jakarta.persistence.EntityManager;

import java.sql.PreparedStatement;

import org.hibernate.Session;

// Keeps idempotency keys in PostgreSQL, on the SAME connection as the reservations - the one
// holding the request's transaction, which is what puts the key and the booking in one transaction.
//
// It talks to that connection in plain JDBC rather than through JPA: when a statement sent through
// JPA fails, Hibernate marks the whole transaction rollback-only, and Step 4 finds a retry BY a
// failing INSERT.
//
// P11 Step 3: the claim is a plain INSERT. A second request with the same key fails here with
// SQLSTATE 23505 (duplicate key) - nothing answers that yet; Step 4 does.
public class PostgresIdempotencyStore implements IdempotencyStore {
    private final EntityManager db;

    public PostgresIdempotencyStore(EntityManager db) {
        this.db = db;
    }

    @Override
    public KeyClaim claim(String key, String requestHash) {
        update("INSERT INTO idempotency_keys (key, request_hash) VALUES (?, ?)", key, requestHash);
        return new KeyClaim(true, null, null);
    }

    @Override
    public void complete(String key, String reservationId) {
        update("UPDATE idempotency_keys SET reservation_id = ? WHERE key = ?", reservationId, key);
    }

    @Override
    public void release(String key) {
        update("DELETE FROM idempotency_keys WHERE key = ?", key);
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
