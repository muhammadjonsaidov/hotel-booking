package hotelbooking.reservations.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDate;

/** One row of the reservations table in db/init.sql (Spring Boot maps guestName to guest_name). */
@Entity
@Table(name = "reservations")
class ReservationRow {
    @Id
    String id;
    String guestName;
    String guestEmail;
    String room;
    LocalDate checkIn;
    LocalDate checkOut;
    String status;
    /**
     * P12c Step 5: read-only here. Only the special-request edit writes these, in plain SQL on the row it locked,
     * so a row loaded for another reason cannot write back a stale copy.
     */
    @Column(insertable = false, updatable = false)
    String specialRequest;
    @Column(insertable = false, updatable = false)
    String version; /* jsonb, read as its text: {"A": 1} */
}
