package hotelbooking.reservations;

import hotelbooking.rooms.Room;
import java.util.Map;

public interface ReservationStore {
    public int count();

    public boolean hasOverlap(Room room, DateRange stay);

    /**
     * Next reservation id, owned by the store: "count + 1" gives concurrent requests the same id, since each
     * request's uncommitted row is invisible to the other, and the INSERT then fails on the primary key.
     * PostgreSQL uses a sequence; the list store counts under its lock.
     */
    public String nextReservationId();

    /**
     * Writes the reservation. Throws OverlapRejectedException if the room would have two reservations holding it
     * (Pending or Confirmed) on one night - the guarantee that holds when concurrent requests pass the pre-check.
     */
    public void save(Reservation reservation);

    /** Returns null when no reservation has that id. */
    public Reservation find(String id);

    /** P12c: reservations holding this room (Pending or Confirmed) that share a night with the stay. */
    public int countConfirmed(Room room, DateRange stay);

    /**
     * P12c Step 5: the special request and its version, locked until the transaction ends so concurrent edits
     * are compared in turn. null when there is no such reservation.
     */
    public SpecialRequestState lockSpecialRequest(String id);

    public void writeSpecialRequest(String id, String text, Map<String, Integer> version);

    /**
     * Concurrent edits that never saw each other: the stored one stays, both are kept for the front desk.
     * Keeping the same clash twice records it once.
     */
    public void keepClash(String id, SpecialRequestState kept, String otherText, Map<String, Integer> otherVersion);
}
