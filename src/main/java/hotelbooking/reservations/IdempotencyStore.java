package hotelbooking.reservations;

/**
 * P11: idempotency keys. Lives in Reservations because the key and the booking must be written in the
 * same transaction, which two modules on separate connections cannot guarantee.
 */
public interface IdempotencyStore {
    /**
     * Claims the key. It is the table's primary key, so a duplicate claim - even a concurrent one, which
     * waits for the first transaction to finish - is rejected by the database, not by application code.
     */
    KeyClaim claim(String key, String requestHash);

    /** The booking succeeded: record which reservation this key produced. */
    void complete(String key, String reservationId);

    /**
     * The booking was refused (409): drop the key so a later attempt can retry. A rollback would also
     * drop it; this is the orderly path.
     */
    void release(String key);

    /** P12c Step 3: the saga released this reservation, so its key is freed and a retry books afresh. */
    void releaseFor(String reservationId);
}
