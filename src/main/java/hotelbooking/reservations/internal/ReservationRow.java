package hotelbooking.reservations.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDate;

// One row of the reservations table in db/init.sql (Spring Boot maps guestName to guest_name).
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
    // P12c Step 5: read with the row, never written through it. Only the special-request edit writes them, in
    // plain SQL on the row it locked - a row loaded for another reason must not write back an old copy.
    @Column(insertable = false, updatable = false)
    String specialRequest;
    @Column(insertable = false, updatable = false)
    String version; // jsonb, read as its text: {"A": 1}
}
