package hotelbooking;

import hotelbooking.api.BookingSaga;
import hotelbooking.api.BookingSaga.HotelWork;
import hotelbooking.api.InMemorySagaLog;
import hotelbooking.payments.internal.InMemoryCardCompany;
import hotelbooking.reservations.internal.InMemoryIdempotencyStore;
import hotelbooking.rooms.internal.InMemoryFrontDesk;

import hotelbooking.reservations.BookingService;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Guest;
import hotelbooking.reservations.internal.InMemoryReservationStore;

import hotelbooking.rooms.Room;

import java.time.LocalDate;
import java.util.List;

public final class BookingServiceTestSupport {
    private BookingServiceTestSupport() {}

    public static final Room R7 = new Room("R7", "Standard");
    public static final Room R8 = new Room("R8", "Deluxe");
    public static final Guest MAYA = new Guest("Maya", "maya@example.com");
    public static final Guest OMAR = new Guest("Omar", "omar@example.com");
    public static final Guest NORA = new Guest("Nora", "nora@example.com");

    public static DateRange nov(int checkIn, int checkOut) {
        return new DateRange(LocalDate.of(2026, 11, checkIn), LocalDate.of(2026, 11, checkOut));
    }

    // The only place that builds the service, so construction changes stay in one place.
    // P12c Step 3: a booking is a saga - hold, charge, confirm - so the fixture books through one, on a
    // hotel kept in memory: the store, the keys, saga_runs, the front desk and the card company with the
    // four guests' accounts. book() answers as the saga does: "Booked R101", "Unavailable", "InvalidDates".
    public record Fixture(BookingService service, BookingSaga saga, InMemoryReservationStore store,
                          FakeNotificationSender sender, InMemoryCardCompany card) {
        public String book(Guest guest, Room room, DateRange stay) {
            return saga.book(guest, room, stay).toString();
        }
    }

    public static Fixture newService(boolean failingSender) {
        InMemoryReservationStore store = new InMemoryReservationStore();
        FakeNotificationSender sender = new FakeNotificationSender(failingSender);
        BookingService service = new BookingService(List.of(R7, R8), store, new InMemoryFrontDesk(), sender);
        InMemoryIdempotencyStore keys = new InMemoryIdempotencyStore();
        InMemorySagaLog runs = new InMemorySagaLog();
        InMemoryCardCompany card = new InMemoryCardCompany(InMemoryCardCompany.STARTING_BALANCES);
        BookingSaga saga = new BookingSaga(work -> work.accept(new HotelWork(service, keys, runs)), card);
        return new Fixture(service, saga, store, sender, card);
    }
}
