package hotelbooking.reservations;

import java.util.Map;

// P12c Step 5: what happened to one special-request edit - and, when it was applied, the text and version now
// stored.
public record SpecialRequestEdit(Outcome outcome, String text, Map<String, Integer> version) {
    public enum Outcome {
        APPLIED,    // stored and counted, or already stored (the same edit again)
        STALE,      // based on an older version: read again, then change
        CLASH,      // made without seeing the stored change: both kept for the front desk
        AHEAD,      // claims changes on this machine that this machine never made
        NOT_FOUND   // no Confirmed reservation with that id
    }

    public SpecialRequestEdit(Outcome outcome) {
        this(outcome, null, null);
    }
}
