package hotelbooking.reservations;

import hotelbooking.notifications.NotificationSender;
import hotelbooking.notifications.Confirmation;

import hotelbooking.rooms.FrontDesk;
import hotelbooking.rooms.Room;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;

import hotelbooking.reservations.SpecialRequestEdit.Outcome;
import hotelbooking.reservations.Versions.Comparison;

/**
 * P12c Step 3: the local steps of the booking saga (api/BookingSaga) - hold, confirm, release. The deposit
 * is charged by the saga between hold and confirm, since the card processor is an external system.
 */
public class BookingService {
    /** P12b: deposit per night, in euros; not refunded on guest cancellation (docs/adr/adr-007-two-phase-commit.md). */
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

    /** Rooms with no Pending or Confirmed reservation on any night of the stay. */
    public List<Room> findFreeRooms(DateRange stay) {
        return rooms.stream().filter(room -> !store.hasOverlap(room, stay)).toList();
    }

    /** Saga step 1: save the reservation as Pending, which holds the room; nothing is charged yet. */
    public BookingResult hold(Guest guest, Room room, DateRange stay) {
        if (!stay.isValid()) return new BookingResult("InvalidDates");
        if (!frontDesk.inService(room) || store.hasOverlap(room, stay)) return new BookingResult("Unavailable");

        pause(); /* no-op unless slowStepMs is set (race demo) */

        Reservation reservation = new Reservation(store.nextReservationId(), guest, room, stay); /* starts Pending */
        try {
            store.save(reservation);
        } catch (OverlapRejectedException rejected) {
            /* The store's guard caught an overlap saved after the pre-check; same answer as the pre-check. */
            return new BookingResult("Unavailable");
        }
        return new BookingResult("Held", reservation.id());
    }

    /** Saga step 3 precondition: the held room must still be in service; the front desk decides. */
    public boolean canConfirm(String reservationId) {
        Reservation reservation = store.find(reservationId);
        return reservation != null && frontDesk.inService(reservation.room());
    }

    /**
     * Saga step 3: mark Confirmed and write the confirmation (outbox row) in the same transaction.
     * P12c Step 2: a failed confirmation write fails the step; nothing here catches it.
     */
    public void confirm(String reservationId) {
        Reservation reservation = store.find(reservationId);
        if (reservation == null || !reservation.confirm()) {
            throw new NoSuchElementException("There is no held reservation " + reservationId + " to confirm.");
        }
        /* Notifications receives its own message with only the fields it needs, not the Reservation. */
        notifications.sendConfirmation(new Confirmation(reservation.id(), reservation.guest().email(),
            reservation.room().number(), reservation.stay().checkIn(), reservation.stay().checkOut()));
    }

    /** Saga compensation: release the held room. Idempotent. */
    public void release(String reservationId) {
        Reservation reservation = store.find(reservationId);
        if (reservation != null) reservation.release();
    }

    /**
     * P12: one reservation by id in any status, for the guest's booking page; null if absent, which on a
     * lagging replica includes a booking made moments ago.
     */
    public Reservation findReservation(String reservationId) {
        return store.find(reservationId);
    }

    /** Guest cancellation: only a Confirmed reservation; the deposit is kept (ADR-007). */
    public boolean cancel(String reservationId) {
        Reservation reservation = store.find(reservationId);
        return reservation != null && reservation.cancel();
    }

    /** P12c Step 5: compare the edit's base version with the stored (locked) one, counter by counter. */
    public SpecialRequestEdit editSpecialRequest(String reservationId, String text, Map<String, Integer> basedOn) {
        SpecialRequestState current = store.lockSpecialRequest(reservationId);
        if (current == null || current.status() != ReservationStatus.CONFIRMED) return new SpecialRequestEdit(Outcome.NOT_FOUND);
        if (basedOn.getOrDefault(Versions.MACHINE, 0) > current.version().getOrDefault(Versions.MACHINE, 0)) {
            return new SpecialRequestEdit(Outcome.AHEAD); /* only this machine advances its own counter */
        }
        Comparison comparison = Versions.compare(basedOn, current.version());
        if (comparison == Comparison.SAME || comparison == Comparison.NEWER) {
            Map<String, Integer> version = Versions.advance(basedOn, current.version());
            store.writeSpecialRequest(reservationId, text, version);
            return new SpecialRequestEdit(Outcome.APPLIED, text, version);
        }
        if (comparison == Comparison.OLDER) {
            if (Objects.equals(current.text(), text)) {
                /* Retry of an edit whose reply was lost: already stored. */
                return new SpecialRequestEdit(Outcome.APPLIED, current.text(), current.version());
            }
            return new SpecialRequestEdit(Outcome.STALE);
        }
        store.keepClash(reservationId, current, text, basedOn);
        return new SpecialRequestEdit(Outcome.CLASH);
    }

    private void pause() {
        try {
            Thread.sleep(slowStepMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
