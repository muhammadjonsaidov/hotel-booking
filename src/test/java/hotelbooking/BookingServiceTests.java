package hotelbooking;

import static hotelbooking.BookingServiceTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** P12c Step 3: every booking goes through the saga (BookingServiceTestSupport), as it does in the app. */
public class BookingServiceTests {
    @Test
    public void maya_gets_R7_when_it_is_free() {
        Fixture fixture = newService(false);
        assertEquals("Booked R101", fixture.book(MAYA, R7, nov(12, 14)));
    }

    @Test
    public void omar_is_refused_when_a_night_is_shared() {
        Fixture fixture = newService(false);
        fixture.book(MAYA, R7, nov(12, 14));
        assertEquals("Unavailable", fixture.book(OMAR, R7, nov(13, 15)));
        assertEquals(1, fixture.store().count());
    }

    @Test
    public void nora_can_arrive_on_the_day_maya_leaves() {
        Fixture fixture = newService(false);
        fixture.book(MAYA, R7, nov(12, 14));
        assertEquals("Booked R102", fixture.book(NORA, R7, nov(14, 16)));
    }

    @Test
    public void check_out_must_be_after_check_in() {
        Fixture fixture = newService(false);
        assertEquals("InvalidDates", fixture.book(OMAR, R8, nov(15, 15)));
        assertEquals(0, fixture.store().count());
    }

    @Test
    public void cancelling_frees_the_room_again() {
        Fixture fixture = newService(false);
        fixture.book(MAYA, R7, nov(12, 14));
        assertTrue(fixture.service().cancel("R101"));
        assertTrue(fixture.service().findFreeRooms(nov(12, 14)).contains(R7));
    }
}
