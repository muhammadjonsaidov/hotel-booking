package hotelbooking.reservations;

import java.util.Map;

/** P12c Step 5: outcome of one special-request edit, with the stored text and version when applied. */
public record SpecialRequestEdit(Outcome outcome, String text, Map<String, Integer> version) {
    public enum Outcome {
        APPLIED,    /* stored and counted, or already stored (a repeat of the same edit) */
        STALE,      /* based on an older version: re-read before editing */
        CLASH,      /* made without seeing the stored change: both kept for the front desk */
        AHEAD,      /* claims changes on this machine that this machine never made */
        NOT_FOUND   /* no Confirmed reservation with that id */
    }

    public SpecialRequestEdit(Outcome outcome) {
        this(outcome, null, null);
    }
}
