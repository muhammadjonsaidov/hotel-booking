package hotelbooking.reservations;

import hotelbooking.rooms.Room;
import java.util.Set;

public class Reservation {
    // The statuses that hold a room. Pending is the semantic lock: the database does not know what it
    // means, so every query that asks "is this room free?" has to count it.
    public static final Set<ReservationStatus> HOLDS_THE_ROOM = Set.of(ReservationStatus.PENDING, ReservationStatus.CONFIRMED);

    private final String id;
    private final Guest guest;
    private final Room room;
    private final DateRange stay;
    private ReservationStatus status;

    // P12c: a reservation is born Pending - the saga holds the room before it takes the deposit.
    public Reservation(String id, Guest guest, Room room, DateRange stay) {
        this(id, guest, room, stay, ReservationStatus.PENDING);
    }

    public Reservation(String id, Guest guest, Room room, DateRange stay, ReservationStatus status) {
        this.id = id;
        this.guest = guest;
        this.room = room;
        this.stay = stay;
        this.status = status;
    }

    public String id() {
        return id;
    }

    // P07: the PostgreSQL store needs the guest, room and stay to write the reservation's row.
    public Guest guest() {
        return guest;
    }

    public Room room() {
        return room;
    }

    public DateRange stay() {
        return stay;
    }

    public ReservationStatus status() {
        return status;
    }

    // A reservation blocks a request when it holds the same room and shares a night.
    public boolean blocks(Room room, DateRange stay) {
        return HOLDS_THE_ROOM.contains(status) && this.room.equals(room) && this.stay.overlaps(stay);
    }

    // P12c: the saga's last step. Only a held reservation can be confirmed.
    public boolean confirm() {
        if (status != ReservationStatus.PENDING) return false;
        status = ReservationStatus.CONFIRMED;
        return true;
    }

    // P12c: the saga decided "not booked", so the held room is let go.
    public boolean release() {
        if (status != ReservationStatus.PENDING) return false;
        status = ReservationStatus.CANCELLED;
        return true;
    }

    // The guest's own cancel: only a Confirmed reservation.
    public boolean cancel() {
        if (status != ReservationStatus.CONFIRMED) return false;
        status = ReservationStatus.CANCELLED;
        return true;
    }
}
