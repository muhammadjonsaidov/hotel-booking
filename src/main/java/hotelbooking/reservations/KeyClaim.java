package hotelbooking.reservations;

/**
 * P11: result of claiming an idempotency key.
 *   claimed = true     new key: do the work
 *   claimed = false    key already exists, with the stored request hash and reservation id
 */
public record KeyClaim(boolean claimed, String storedHash, String storedReservationId) {}
