package hotelbooking.reservations;

import hotelbooking.notifications.NotificationSender;
import hotelbooking.notifications.Confirmation;

import hotelbooking.payments.PaymentService;
import hotelbooking.payments.PaymentStatus;

import hotelbooking.rooms.Room;

import java.math.BigDecimal;
import java.util.List;

public class BookingService {
    // P12b: what a booking takes from the guest's account, per night, in euros. The deposit is not given
    // back when a guest cancels: that is the hotel's rule (docs/adr/adr-007-two-phase-commit.md).
    public static final BigDecimal DEPOSIT_PER_NIGHT = BigDecimal.valueOf(120);

    private final List<Room> rooms;
    private final ReservationStore store;
    private final PaymentService payments;
    private final NotificationSender notifications;
    private final int slowStepMs;

    public BookingService(List<Room> rooms, ReservationStore store, PaymentService payments, NotificationSender notifications) {
        this(rooms, store, payments, notifications, 0);
    }

    public BookingService(List<Room> rooms, ReservationStore store, PaymentService payments, NotificationSender notifications, int slowStepMs) {
        this.rooms = rooms;
        this.store = store;
        this.payments = payments;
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
        // P12b: the deposit comes before the save, so a guest who cannot pay leaves nothing behind -
        // in a list in memory as well as in PostgreSQL. In PostgreSQL the two writes are in two
        // databases, and the unit of work in Main commits them both or neither.
        PaymentStatus paid = payments.takeDeposit(reservation.id(), guest.email(),
            DEPOSIT_PER_NIGHT.multiply(BigDecimal.valueOf(stay.nights())));
        if (paid == PaymentStatus.DECLINED) return new BookingResult("DepositDeclined");
        if (paid == PaymentStatus.UNAVAILABLE) return new BookingResult("PaymentsUnavailable");
        try {
            store.save(reservation);
        } catch (OverlapRejectedException rejected) {
            // Another request saved an overlapping reservation after our check and before our save.
            // The check was honest when it ran; it had simply stopped being true. The guest gets the
            // same answer either way.
            return new BookingResult("Unavailable");
        }
        // P12c Step 2: no try block. The confirmation is a row in the booking's own transaction now (the
        // outbox), so a confirmation that cannot be written must fail the booking: kept, the booking
        // would commit with nothing remembering that an email is owed. P10's rule - a failed message
        // must not undo the booking - was right for a queue in memory and is wrong for a row in the
        // same commit.
        notifications.sendConfirmation(new Confirmation(reservation.id(), guest.email(), room.number(), stay.checkIn(), stay.checkOut()));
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
