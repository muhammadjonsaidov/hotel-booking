package hotelbooking;

import hotelbooking.reservations.BookingService;
import hotelbooking.reservations.internal.InMemoryReservationStore;
import hotelbooking.payments.internal.InMemoryPaymentService;

import hotelbooking.notifications.internal.SmsNotificationSender;

import static hotelbooking.BookingServiceTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

public class BookingNotificationTests {
    @Test
    public void one_confirmation_per_accepted_booking() {
        Fixture fixture = newService(false);
        fixture.service().reserve(MAYA, R7, nov(12, 14));
        fixture.service().reserve(OMAR, R7, nov(13, 15));
        fixture.service().reserve(NORA, R7, nov(14, 16));
        assertEquals(List.of("R101", "R102"), fixture.sender().sent());
    }

    // P12c Step 2 turns P10's rule round: the confirmation is a row in the booking's own transaction,
    // so one that cannot be written fails the booking, and the unit of work rolls the booking back.
    @Test
    public void a_confirmation_that_cannot_be_written_fails_the_booking() {
        Fixture fixture = newService(true);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> fixture.service().reserve(MAYA, R7, nov(12, 14)));
        assertEquals("The mail server is down.", failure.getMessage());
        assertTrue(fixture.sender().sent().isEmpty());
    }

    @Test
    public void sms_confirmations_need_no_change_to_BookingService() {
        SmsNotificationSender sms = new SmsNotificationSender();
        BookingService service = new BookingService(List.of(R7, R8), new InMemoryReservationStore(),
                new InMemoryPaymentService(InMemoryPaymentService.STARTING_BALANCES), sms);
        service.reserve(MAYA, R7, nov(12, 14));
        assertEquals(1, sms.sent());
    }
}
