package hotelbooking.reservations;

import hotelbooking.rooms.Room;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

public class Reservation {
    /**
     * Statuses that hold a room. Pending is a semantic lock the database does not understand, so every
     * availability query must count it.
     */
    public static final Set<ReservationStatus> HOLDS_THE_ROOM = Set.of(ReservationStatus.PENDING, ReservationStatus.CONFIRMED);

    private final String id;
    private final Guest guest;
    private final Room room;
    private final DateRange stay;
    private ReservationStatus status;
    /** P12c Step 5: the guest's special request (null: none) and its version, one counter per machine. */
    private String specialRequest;
    private Map<String, Integer> version = Map.of();

    /** P12c: a reservation starts Pending - the saga holds the room before charging the deposit. */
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

    /** P07: guest, room and stay are exposed so the PostgreSQL store can write the row. */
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

    public String specialRequest() {
        return specialRequest;
    }

    /** Sorted by machine name, so a version always serialises the same way: {"A":1,"B":1}. */
    public Map<String, Integer> version() {
        return version;
    }

    /** P12c Step 5: the store always sets text and version together, on read and on write. */
    public void setSpecialRequest(String text, Map<String, Integer> version) {
        this.specialRequest = text;
        this.version = Collections.unmodifiableMap(new TreeMap<>(version));
    }

    /** A reservation blocks a request when it holds the same room and shares a night. */
    public boolean blocks(Room room, DateRange stay) {
        return HOLDS_THE_ROOM.contains(status) && this.room.equals(room) && this.stay.overlaps(stay);
    }

    /** P12c: the saga's last step; only a Pending reservation can be confirmed. */
    public boolean confirm() {
        if (status != ReservationStatus.PENDING) return false;
        status = ReservationStatus.CONFIRMED;
        return true;
    }

    /** P12c: saga compensation; a Pending reservation releases its room. */
    public boolean release() {
        if (status != ReservationStatus.PENDING) return false;
        status = ReservationStatus.CANCELLED;
        return true;
    }

    /** Guest cancellation: only a Confirmed reservation. */
    public boolean cancel() {
        if (status != ReservationStatus.CONFIRMED) return false;
        status = ReservationStatus.CANCELLED;
        return true;
    }
}
