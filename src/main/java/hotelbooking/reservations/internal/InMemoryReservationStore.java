package hotelbooking.reservations.internal;

import hotelbooking.reservations.Reservation;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.OverlapRejectedException;
import hotelbooking.reservations.ReservationStore;
import hotelbooking.reservations.SpecialRequestState;

import hotelbooking.rooms.Room;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

// Keeps reservations in a list. save checks and appends while holding one lock, so two threads of
// this process can never both save an overlapping reservation (P09 Step 3). The lock knows nothing
// about a second copy of the app.
public class InMemoryReservationStore implements ReservationStore {
    // P12c Step 5: one row of the clashes table - the request that stayed and the one that did not.
    public record Clash(String reservationId, String keptRequest, Map<String, Integer> keptVersion,
                        String otherRequest, Map<String, Integer> otherVersion) {}

    private final List<Reservation> rows = new ArrayList<>();
    private final List<Clash> clashes = new ArrayList<>();
    private final Object gate = new Object();

    @Override
    public int count() {
        synchronized (gate) {
            return rows.size();
        }
    }

    @Override
    public boolean hasOverlap(Room room, DateRange stay) {
        synchronized (gate) {
            return rows.stream().anyMatch(row -> row.blocks(room, stay));
        }
    }

    // Safe here for the same reason save is: it holds the same lock.
    @Override
    public String nextReservationId() {
        synchronized (gate) {
            return "R" + (101 + rows.size());
        }
    }

    @Override
    public void save(Reservation reservation) {
        synchronized (gate) {
            if (rows.stream().anyMatch(row -> row.blocks(reservation.room(), reservation.stay()))) {
                throw new OverlapRejectedException(
                        reservation.room().number() + " already has a reservation holding these nights.");
            }
            rows.add(reservation);
        }
    }

    // Returns null when no reservation has that id.
    @Override
    public Reservation find(String id) {
        synchronized (gate) {
            return rows.stream().filter(row -> row.id().equals(id)).findFirst().orElse(null);
        }
    }

    @Override
    public int countConfirmed(Room room, DateRange stay) {
        synchronized (gate) {
            return (int) rows.stream().filter(row -> row.blocks(room, stay)).count();
        }
    }

    // The list's lock stands in for FOR UPDATE: BookingService reads, compares and writes one edit at a time
    // only in PostgreSQL; in memory the tests send one request at a time.
    @Override
    public SpecialRequestState lockSpecialRequest(String id) {
        Reservation reservation = find(id);
        return reservation == null ? null
            : new SpecialRequestState(reservation.status(), reservation.specialRequest(), reservation.version());
    }

    @Override
    public void writeSpecialRequest(String id, String text, Map<String, Integer> version) {
        find(id).setSpecialRequest(text, version);
    }

    @Override
    public void keepClash(String id, SpecialRequestState kept, String otherText, Map<String, Integer> otherVersion) {
        synchronized (gate) {
            Clash clash = new Clash(id, kept.text(), new TreeMap<>(kept.version()), otherText, new TreeMap<>(otherVersion));
            if (!clashes.contains(clash)) clashes.add(clash);
        }
    }

    // What the clashes table would hold.
    public List<Clash> clashes() {
        synchronized (gate) {
            return List.copyOf(clashes);
        }
    }
}
