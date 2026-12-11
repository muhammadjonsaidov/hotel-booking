package hotelbooking.reservations;

import hotelbooking.notifications.NotificationSender;
import hotelbooking.notifications.Confirmation;

import hotelbooking.rooms.Room;

import java.util.List;

public class BookingService {
    private final List<Room> rooms;
    private final ReservationStore store;
    private final NotificationSender notifications;
    private final int slowStepMs;

    public BookingService(List<Room> rooms, ReservationStore store, NotificationSender notifications) {
        this(rooms, store, notifications, 0);
    }

    public BookingService(List<Room> rooms, ReservationStore store, NotificationSender notifications, int slowStepMs) {
        this.rooms = rooms;
        this.store = store;
        this.notifications = notifications;
        this.slowStepMs = slowStepMs;
    }

    public List<Room> findFreeRooms(DateRange stay) {
        return rooms.stream().filter(room -> !store.hasOverlap(room, stay)).toList();
    }

    public BookingResult reserve(Guest guest, Room room, DateRange stay) {
        if (!stay.isValid()) return new BookingResult("InvalidDates");
        if (store.hasOverlap(room, stay)) return new BookingResult("Unavailable");

        pause(); // does nothing normally; the race demo makes this step slow

        Reservation reservation = new Reservation(store.nextReservationId(), guest, room, stay);
        try {
            store.save(reservation);
        } catch (OverlapRejectedException rejected) {
            // Another request saved an overlapping reservation after our check and before our save.
            // The check was honest when it ran; it had simply stopped being true. The guest gets the
            // same answer either way.
            return new BookingResult("Unavailable");
        }
        try {
            notifications.sendConfirmation(new Confirmation(reservation.id(), guest.email(), room.number(), stay.checkIn(), stay.checkOut()));
        } catch (RuntimeException failure) {
            // The booking is already saved; report the notification failure without losing it.
            return new BookingResult("Accepted", reservation.id(), true);
        }
        return new BookingResult("Accepted", reservation.id());
    }

    // P12: one reservation by id, Confirmed or Cancelled, for the guest's booking page; null when the
    // store has none. On a replica that is behind, that includes a booking made a moment ago.
    public Reservation findReservation(String reservationId) {
        return store.find(reservationId);
    }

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
