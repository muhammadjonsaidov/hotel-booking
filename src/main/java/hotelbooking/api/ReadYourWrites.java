package hotelbooking.api;

import hotelbooking.reservations.BookingService;

import java.time.Clock;
import java.time.Duration;
import java.util.function.Function;

import org.springframework.http.ResponseEntity;

// P12: where a read goes. Step 3 sends every read that may be a moment old to the replica; Step 4
// makes this the router that keeps a guest who has just written on the primary for a few seconds.
public class ReadYourWrites {
    // P12: the two databases a read can go to. The primary takes every write and always has the
    // latest answer; the replica copies the primary a moment later and takes the reads that may be
    // a moment old.
    public enum ReadFrom { REPLICA, PRIMARY }

    // What a read answered, and which database actually answered it: the wiring may send a read to
    // the primary when the replica cannot be reached.
    public record ReadAnswer(ResponseEntity<?> result, ReadFrom from) {}

    // Runs one read on the database it was asked for. Main decides what the two databases are.
    @FunctionalInterface
    public interface ReadWork {
        ReadAnswer run(ReadFrom wanted, Function<BookingService, ResponseEntity<?>> work);
    }

    private final Clock clock;
    private final Duration window;

    public ReadYourWrites(Clock clock, Duration window) {
        this.clock = clock;
        this.window = window;
    }

    public Duration window() {
        return window;
    }
}
