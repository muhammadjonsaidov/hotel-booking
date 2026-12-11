package hotelbooking.reservations;

import java.util.Map;

// P12c Step 5: a reservation's special request as the store holds it, locked for one edit: its status, the
// text (null: nothing) and the version.
public record SpecialRequestState(ReservationStatus status, String text, Map<String, Integer> version) {}
