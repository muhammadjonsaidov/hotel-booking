package hotelbooking.reservations;

import java.util.Map;

/** P12c Step 5: a reservation's special request, locked for one edit: status, text (null: none) and version. */
public record SpecialRequestState(ReservationStatus status, String text, Map<String, Integer> version) {}
