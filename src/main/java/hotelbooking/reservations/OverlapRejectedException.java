package hotelbooking.reservations;

/**
 * Thrown by ReservationStore.save when the room would have two reservations holding it on one night. This is
 * the real guard: the list store checks under a lock, PostgreSQL (P09 Step 7) refuses via an exclusion constraint.
 * BookingService maps it to Unavailable, the pre-check's answer, so a guest never sees a storage error.
 */
public class OverlapRejectedException extends RuntimeException {
    public OverlapRejectedException(String message) {
        super(message);
    }
}
