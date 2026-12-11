package hotelbooking.api;

import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Reservation;
import hotelbooking.reservations.ReservationStore;
import hotelbooking.reservations.SpecialRequestState;
import hotelbooking.rooms.Room;
import java.util.Map;

/** Delegates to the real store and counts each call as one database query. */
public class CountingReservationStore implements ReservationStore {
    private final ReservationStore store;
    private final Stats stats;

    public CountingReservationStore(ReservationStore store, Stats stats) {
        this.store = store;
        this.stats = stats;
    }

    @Override
    public int count() {
        stats.databaseQueries.incrementAndGet();
        return store.count();
    }

    @Override
    public boolean hasOverlap(Room room, DateRange stay) {
        stats.databaseQueries.incrementAndGet();
        return store.hasOverlap(room, stay);
    }

    @Override
    public String nextReservationId() {
        stats.databaseQueries.incrementAndGet();
        return store.nextReservationId();
    }

    @Override
    public void save(Reservation reservation) {
        stats.databaseQueries.incrementAndGet();
        store.save(reservation);
    }

    @Override
    public Reservation find(String id) {
        stats.databaseQueries.incrementAndGet();
        return store.find(id);
    }

    @Override
    public int countConfirmed(Room room, DateRange stay) {
        stats.databaseQueries.incrementAndGet();
        return store.countConfirmed(room, stay);
    }

    /** P12c Step 5: the three special-request statements count as database queries too. */
    @Override
    public SpecialRequestState lockSpecialRequest(String id) {
        stats.databaseQueries.incrementAndGet();
        return store.lockSpecialRequest(id);
    }

    @Override
    public void writeSpecialRequest(String id, String text, Map<String, Integer> version) {
        stats.databaseQueries.incrementAndGet();
        store.writeSpecialRequest(id, text, version);
    }

    @Override
    public void keepClash(String id, SpecialRequestState kept, String otherText, Map<String, Integer> otherVersion) {
        stats.databaseQueries.incrementAndGet();
        store.keepClash(id, kept, otherText, otherVersion);
    }
}
