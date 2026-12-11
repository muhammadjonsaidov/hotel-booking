package hotelbooking.reservations;

/**
 * Outcome of one booking step: Held (with the reservation id), Unavailable or InvalidDates.
 * P12c: no notificationFailed - the confirmation is written in the booking's commit, so it cannot fail alone.
 */
public record BookingResult(String outcome, String reservationId) {
    public BookingResult(String outcome) {
        this(outcome, null);
    }

    @Override
    public String toString() {
        return reservationId == null ? outcome : outcome + " " + reservationId;
    }
}
