package hotelbooking.reservations;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** Check-in is included; check-out is excluded. */
public record DateRange(LocalDate checkIn, LocalDate checkOut) {
    public boolean isValid() {
        return checkOut.isAfter(checkIn);
    }

    /** P12b: number of nights, for the deposit (12-14 November is two). */
    public long nights() {
        return ChronoUnit.DAYS.between(checkIn, checkOut);
    }

    /** Two stays overlap when they share at least one night. */
    public boolean overlaps(DateRange other) {
        return checkIn.isBefore(other.checkOut) && other.checkIn.isBefore(checkOut);
    }
}
