package hotelbooking.reservations;

// What one step of a booking answered: Held (with the reservation id), Unavailable or InvalidDates.
// P12c: no notificationFailed - the confirmation is a row in the same commit as the booking, so it
// cannot fail on its own.
public record BookingResult(String outcome, String reservationId) {
    public BookingResult(String outcome) {
        this(outcome, null);
    }

    @Override
    public String toString() {
        return reservationId == null ? outcome : outcome + " " + reservationId;
    }
}
