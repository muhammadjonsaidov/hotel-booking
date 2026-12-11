package hotelbooking.api;

import hotelbooking.reservations.BookingService;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Function;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.util.WebUtils;

/**
 * P12: read-your-writes. After a booking or cancel, the client's reads go to the primary for the window, since
 * the replica may lag; other clients read the replica. The marker is a client cookie, so it reaches any
 * instance and ends with the session (another device is a new reader).
 */
public class ReadYourWrites {
    /**
     * P12: read targets. The primary takes every write and is always current; the replica lags slightly
     * and serves reads that tolerate that.
     */
    public enum ReadFrom { REPLICA, PRIMARY }

    /**
     * A read's result and the database that actually answered it; the wiring may fall back to the primary
     * when the replica is unreachable.
     */
    public record ReadAnswer(ResponseEntity<?> result, ReadFrom from) {}

    /** Runs one read on the requested database; Main wires the two databases. */
    @FunctionalInterface
    public interface ReadWork {
        ReadAnswer run(ReadFrom wanted, Function<BookingService, ResponseEntity<?>> work);
    }

    public static final String COOKIE_NAME = "hotel-wrote-at";

    private final Clock clock;
    private final Duration window;

    public ReadYourWrites(Clock clock, Duration window) {
        this.clock = clock;
        this.window = window;
    }

    public Duration window() {
        return window;
    }

    /** Current time in epoch milliseconds. */
    public long nowMs() {
        return clock.millis();
    }

    /** True when the given time is within the window, so a replica may not have that write yet. */
    public boolean withinWindow(Long writtenAtMs) {
        if (writtenAtMs == null) return false;
        return Duration.between(Instant.ofEpochMilli(writtenAtMs), clock.instant()).compareTo(window) < 0;
    }

    /** Called after a booking or cancel is committed on the primary. */
    public void remember(HttpServletResponse response) {
        ResponseCookie note = ResponseCookie.from(COOKIE_NAME, String.valueOf(clock.millis()))
            .maxAge(window).path("/").sameSite("Lax").httpOnly(true).build();
        response.addHeader(HttpHeaders.SET_COOKIE, note.toString());
    }

    /**
     * Primary while the note is younger than the window, replica otherwise. An unreadable note is ignored;
     * a forged cookie can at worst send its own reads to the primary.
     */
    public ReadFrom choose(HttpServletRequest request) {
        Cookie note = WebUtils.getCookie(request, COOKIE_NAME);
        Long wroteAtMs = note == null ? null : parseMillis(note.getValue());
        if (wroteAtMs == null) return ReadFrom.REPLICA;
        Duration age = Duration.between(Instant.ofEpochMilli(wroteAtMs), clock.instant());
        return age.compareTo(window) < 0 ? ReadFrom.PRIMARY : ReadFrom.REPLICA;
    }

    /** Digits-only milliseconds, otherwise null: rejects the sign Long.parseLong accepts, and long overflow. */
    private static Long parseMillis(String text) {
        if (!text.matches("[0-9]+")) return null;
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException tooLarge) {
            return null;
        }
    }
}
