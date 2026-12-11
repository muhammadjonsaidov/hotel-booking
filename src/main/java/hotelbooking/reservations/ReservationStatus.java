package hotelbooking.reservations;

public enum ReservationStatus {
    CONFIRMED("Confirmed"),
    CANCELLED("Cancelled"),
    /**
     * P12c: saga in progress (deposit, front-desk check); holds the room until Confirmed or Cancelled.
     * Declared last so the existing constants keep their ordinals.
     */
    PENDING("Pending");

    private final String text;

    ReservationStatus(String text) {
        this.text = text;
    }

    /** The status as the reservations table and the API write it. */
    public String text() {
        return text;
    }

    /** Parses a reservations row's status; any other text is not one this app writes. */
    public static ReservationStatus fromText(String text) {
        for (ReservationStatus status : values()) {
            if (status.text.equals(text)) return status;
        }
        throw new IllegalArgumentException("Unknown reservation status: " + text);
    }
}
