package hotelbooking.reservations;

import hotelbooking.notifications.NotificationSender;
import hotelbooking.notifications.Confirmation;

import hotelbooking.rooms.FrontDesk;
import hotelbooking.rooms.Room;

import java.math.BigDecimal;
import java.util.List;
import java.util.NoSuchElementException;

// P12c Step 3: the booking is a saga now (api/BookingSaga), and this service holds its three local steps -
// hold, confirm, release. The deposit is no longer taken here: the card company is another company's
// system, and the saga calls it between hold and confirm.
public class BookingService {
    // P12b: what a booking takes from the guest's card, per night, in euros. The deposit is not given
    // back when a guest cancels: that is the hotel's rule (docs/adr/adr-007-two-phase-commit.md).
    public static final BigDecimal DEPOSIT_PER_NIGHT = BigDecimal.valueOf(120);

    private final List<Room> rooms;
    private final ReservationStore store;
    private final FrontDesk frontDesk;
    private final NotificationSender notifications;
    private final int slowStepMs;

    public BookingService(List<Room> rooms, ReservationStore store, FrontDesk frontDesk, NotificationSender notifications) {
        this(rooms, store, frontDesk, notifications, 0);
    }

    public BookingService(List<Room> rooms, ReservationStore store, FrontDesk frontDesk, NotificationSender notifications, int slowStepMs) {
        this.rooms = rooms;
        this.store = store;
        this.frontDesk = frontDesk;
        this.notifications = notifications;
        this.slowStepMs = slowStepMs;
    }

    // Rooms with no Pending or Confirmed reservation on any night of the stay.
    public List<Room> findFreeRooms(DateRange stay) {
        return rooms.stream().filter(room -> !store.hasOverlap(room, stay)).toList();
    }

    // Saga step 1: write the reservation as Pending, which holds the room. Nothing is paid yet.
    public BookingResult hold(Guest guest, Room room, DateRange stay) {
        if (!stay.isValid()) return new BookingResult("InvalidDates");
        if (!frontDesk.inService(room) || store.hasOverlap(room, stay)) return new BookingResult("Unavailable");

        pause(); // does nothing normally; the race demo makes this step slow

        Reservation reservation = new Reservation(store.nextReservationId(), guest, room, stay); // born Pending
        try {
            store.save(reservation);
        } catch (OverlapRejectedException rejected) {
            // Another request saved an overlapping reservation after our check and before our save.
            // The check was honest when it ran; it had simply stopped being true. The guest gets the
            // same answer either way.
            return new BookingResult("Unavailable");
        }
        return new BookingResult("Held", reservation.id());
    }

    // Saga step 3, asked first: is the held room still in service? The front desk has the last word.
    public boolean canConfirm(String reservationId) {
        Reservation reservation = store.find(reservationId);
        return reservation != null && frontDesk.inService(reservation.room());
    }

    // Saga step 3: the reservation is Confirmed, and its confirmation is written in the same transaction -
    // the outbox row. A note that cannot be written fails the step: nothing here catches it (P12c Step 2).
    public void confirm(String reservationId) {
        Reservation reservation = store.find(reservationId);
        if (reservation == null || !reservation.confirm()) {
            throw new NoSuchElementException("There is no held reservation " + reservationId + " to confirm.");
        }
        // Notifications gets its own message: the five fields it needs, not the Reservation.
        notifications.sendConfirmation(new Confirmation(reservation.id(), reservation.guest().email(),
            reservation.room().number(), reservation.stay().checkIn(), reservation.stay().checkOut()));
    }

    // The saga decided "not booked": the held room is let go. Already let go is fine.
    public void release(String reservationId) {
        Reservation reservation = store.find(reservationId);
        if (reservation != null) reservation.release();
    }

    // P12: one reservation by id, Pending, Confirmed or Cancelled, for the guest's booking page; null when
    // the store has none. On a replica that is behind, that includes a booking made a moment ago.
    public Reservation findReservation(String reservationId) {
        return store.find(reservationId);
    }

    // The guest's own cancel: only a Confirmed reservation. The deposit is kept (ADR-007's rule).
    public boolean cancel(String reservationId) {
        Reservation reservation = store.find(reservationId);
        return reservation != null && reservation.cancel();
    }

    private void pause() {
        try {
            Thread.sleep(slowStepMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
