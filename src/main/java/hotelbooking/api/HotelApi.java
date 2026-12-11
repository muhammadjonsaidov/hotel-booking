package hotelbooking.api;

import hotelbooking.api.ReadYourWrites.ReadAnswer;
import hotelbooking.api.ReadYourWrites.ReadFrom;
import hotelbooking.api.ReadYourWrites.ReadWork;
import hotelbooking.api.BookingSaga.Outcome;
import hotelbooking.api.BookingSaga.SagaAnswer;
import hotelbooking.notifications.CountingNotificationSender;
import hotelbooking.reservations.BookingService;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Guest;
import hotelbooking.reservations.IdempotencyStore;
import hotelbooking.reservations.Reservation;
import hotelbooking.reservations.SpecialRequestEdit;
import hotelbooking.rooms.Room;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.HexFormat;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// The HTTP API: three endpoints that turn HTTP requests into BookingService calls and back,
// and GET /stats with what the searches cost. It lives outside the four modules and uses only
// their public contracts; Main decides which store the endpoints use, through the unit of work.
@RestController
public class HotelApi {
    // Runs one request's work with a BookingService and the idempotency keys, then saves whatever
    // changed. P11: the real app runs both in one transaction and commits only a 2xx answer.
    // P12c Step 3: a booking runs the saga instead (several transactions); a cancel still runs here.
    @FunctionalInterface
    public interface UnitOfWork {
        ResponseEntity<?> run(BiFunction<BookingService, IdempotencyStore, ResponseEntity<?>> work);
    }

    static final List<String> FIELDS = List.of("guestName", "guestEmail", "room", "checkIn", "checkOut");
    static final String BODY_DETAIL = "The body must be JSON with guestName, guestEmail, room, checkIn and checkOut.";
    static final String DATE_DETAIL = "checkIn and checkOut must be dates such as 2026-11-12.";

    record RoomJson(String number, String type) {}
    record Availability(String checkIn, String checkOut, List<RoomJson> rooms, String next) {}
    record Booked(String id, String status, boolean notificationFailed) {}
    // P12: one reservation, as the guest's booking page shows it.
    // P12c Step 5: with the special request (null: nothing) and its version, which an edit sends back as basedOn.
    record ReservationJson(String id, String room, String checkIn, String checkOut, String status,
                           String specialRequest, Map<String, Integer> version) {}
    // P12c Step 5: the special request as an edit left it.
    record SpecialRequestJson(String id, String specialRequest, Map<String, Integer> version) {}
    // P12c Step 5: what a special-request body asked for - the text, and the version it was based on.
    record EditRequest(String text, Map<String, Integer> basedOn) {}

    // The column's own limit: 1 to 200 characters, or null for nothing.
    static final int SPECIAL_REQUEST_LIMIT = 200;
    static final String EDIT_DETAIL = "The body must be JSON with specialRequest (1 to 200 characters, or null) and basedOn, "
        + "the version you read: an object of whole numbers, 0 or more, such as {\"A\":1}.";

    // P12: which database answered a read, primary or replica. A search Redis answered has none.
    public static final String READ_FROM_HEADER = "Hotel-Read-From";
    // Problem details (RFC 9457): every error has the same three keys.
    record Problem(String title, int status, String detail) {}

    private final List<Room> rooms;
    // P12c Step 3: POST /reservations runs the booking saga - hold, charge, confirm.
    private final BookingSaga saga;
    private final UnitOfWork unitOfWork;
    // P12: reads that may be a moment old go here, beside the unit of work rather than through it.
    private final ReadWork reads;
    private final ReadYourWrites ownWrites;
    private final Stats stats;
    private final AvailabilityCache cache;
    // P10: the notification queue, whose counters GET /stats also publishes; null when there is none.
    private final CountingNotificationSender notifications;

    public HotelApi(List<Room> rooms, BookingSaga saga, UnitOfWork unitOfWork, ReadWork reads, ReadYourWrites ownWrites,
                    Stats stats, AvailabilityCache cache) {
        this(rooms, saga, unitOfWork, reads, ownWrites, stats, cache, null);
    }

    public HotelApi(List<Room> rooms, BookingSaga saga, UnitOfWork unitOfWork, ReadWork reads, ReadYourWrites ownWrites,
                    Stats stats, AvailabilityCache cache, CountingNotificationSender notifications) {
        this.rooms = rooms;
        this.saga = saga;
        this.unitOfWork = unitOfWork;
        this.reads = reads;
        this.ownWrites = ownWrites;
        this.stats = stats;
        this.cache = cache;
        this.notifications = notifications;
    }

    // P12 fix: tell the cache a write was just saved, for as long as a replica may still lack it.
    private void noteWrite() {
        cache.recordWrite(ownWrites.nowMs(), (int) Math.max(1, ownWrites.window().toSeconds()));
    }

    // P12: a read's answer, with the database that gave it in Hotel-Read-From.
    static ResponseEntity<?> answered(HttpServletResponse response, ReadAnswer answer) {
        response.setHeader(READ_FROM_HEADER, answer.from() == ReadFrom.PRIMARY ? "primary" : "replica");
        return answer.result();
    }

    public static ResponseEntity<?> problem(int status, String title, String detail) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(new Problem(title, status, detail));
    }

    // A date written exactly like 2026-11-12, otherwise null.
    static LocalDate parseDate(Object text) {
        if (!(text instanceof String date) || !date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) return null;
        try {
            return LocalDate.parse(date);
        } catch (DateTimeParseException notADate) {
            return null;
        }
    }

    // Turns the saga's answer into an HTTP status code and a JSON body (L04).
    static ResponseEntity<?> toHttp(SagaAnswer answer) {
        if (answer.outcome() == Outcome.BOOKED) {
            // The confirmation is a row in the same commit as the booking (the outbox): it cannot fail apart.
            return ResponseEntity.status(201).body(new Booked(answer.reservationId(), "Confirmed", false));
        }
        if (answer.outcome() == Outcome.DEPOSIT_DECLINED) {
            return problem(402, "DepositDeclined", "The card company declined the deposit for this stay. Nothing was taken.");
        }
        // P12c: a charge followed by its refund is not "nothing was taken", so it is not P12b's 409
        // Unavailable or 503 NotBooked: two titles of its own, and the old titles keep their meaning.
        if (answer.outcome() == Outcome.ROOM_WITHDRAWN) {
            return problem(409, "RoomWithdrawn", "The room went out of service before the booking could be confirmed. "
                + "Any deposit taken is being refunded.");
        }
        if (answer.outcome() == Outcome.DEPOSIT_UNCONFIRMED) {
            return problem(503, "DepositUnconfirmed", "The card company did not answer, so nothing was booked. "
                + "Any deposit it took will be refunded.");
        }
        if (answer.inProgress()) {
            return ResponseEntity.status(409).header(HttpHeaders.RETRY_AFTER, "1").contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(new Problem("BookingInProgress", 409, "This booking is still being made. Send the same request again in a moment."));
        }
        if (answer.keyReused()) return problem(422, "IdempotencyKeyReused", "This key was used for a different request.");
        if ("Unavailable".equals(answer.refused())) {
            return problem(409, "Unavailable", "The room is booked, or out of service, for at least one night of this stay.");
        }
        return problem(400, "InvalidDates", "checkOut must be after checkIn.");
    }

    @GetMapping(value = "/openapi.yaml", produces = "application/yaml")
    public String contract() throws IOException {
        return Files.readString(Path.of("docs/openapi.yaml"));
    }

    @GetMapping("/stats")
    public ResponseEntity<?> readStats() {
        if (notifications == null) return ResponseEntity.ok(stats.counts());
        return ResponseEntity.ok(stats.counts(notifications.counts()));
    }

    @GetMapping("/rooms/availability")
    public ResponseEntity<?> findFreeRooms(@RequestParam(required = false) String checkIn, @RequestParam(required = false) String checkOut,
                                           @RequestParam(required = false) String limit, @RequestParam(defaultValue = "") String after,
                                           HttpServletRequest request, HttpServletResponse response) {
        LocalDate start = parseDate(checkIn);
        LocalDate end = parseDate(checkOut);
        if (start == null || end == null) return problem(400, "InvalidDates", DATE_DETAIL);
        DateRange stay = new DateRange(start, end);
        if (!stay.isValid()) return problem(400, "InvalidDates", "checkOut must be after checkIn.");
        String size = limit == null ? "20" : limit;
        if (!size.matches("[0-9]{1,3}") || Integer.parseInt(size) < 1 || Integer.parseInt(size) > 100) {
            return problem(400, "InvalidRequest", "limit must be a whole number from 1 to 100.");
        }

        stats.searches.incrementAndGet();
        // Cache-aside (L04): Redis first; only on a miss ask PostgreSQL, then keep a copy.
        String key = cache.key(checkIn, checkOut);
        String cached = cache.get(key);
        if (cached != null) {
            stats.cacheHits.incrementAndGet();
            List<String> numbers = List.of(cached.split(","));
            return toPage(rooms.stream().filter(room -> numbers.contains(room.number())).toList(), checkIn, checkOut, size, after);
        }
        stats.cacheMisses.incrementAndGet();
        // P12: a search may be a moment old, so a cache miss reads the replica - except for a guest
        // who has just written, who reads the primary.
        List<String> freeNumbers = new ArrayList<>();
        ReadAnswer answer = reads.run(ownWrites.choose(request), service -> {
            List<Room> free = service.findFreeRooms(stay);
            free.stream().map(Room::number).sorted().forEach(freeNumbers::add);
            return toPage(free, checkIn, checkOut, size, after);
        });
        // P12 fix: the copy in Redis is shared by everyone for 30 seconds, so it may be a moment old
        // but not more. A replica's answer given within the window of the last booking or cancel
        // may not include it, so it is answered but not kept; the next search after the window,
        // or an answer from the primary, fills the cache.
        if (answer.from() == ReadFrom.PRIMARY || !ownWrites.withinWindow(cache.lastWriteMs())) {
            cache.set(key, String.join(",", freeNumbers));
        }
        return answered(response, answer);
    }

    // Cursor pagination (L04): the free rooms after the last one the client has seen, in text order.
    static ResponseEntity<?> toPage(List<Room> free, String checkIn, String checkOut, String size, String after) {
        List<Room> rest = free.stream().filter(room -> room.number().compareTo(after) > 0)
            .sorted(Comparator.comparing(Room::number)).toList();
        List<Room> page = rest.stream().limit(Integer.parseInt(size)).toList();
        String next = rest.size() > page.size() ? page.get(page.size() - 1).number() : null;
        return ResponseEntity.ok(new Availability(checkIn, checkOut, page.stream().map(room -> new RoomJson(room.number(), room.type())).toList(), next));
    }

    // P11: md5 of guestName|guestEmail|room|checkIn|checkOut. Nothing that changes between attempts
    // (no time, no attempt number), so a genuine retry has the same hash as the first attempt.
    static String requestHash(Map<String, Object> body) {
        String text = FIELDS.stream().map(field -> (String) body.get(field)).collect(Collectors.joining("|"));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Every JDK has MD5.", impossible);
        }
    }

    @PostMapping("/reservations")
    public ResponseEntity<?> reserve(@RequestBody(required = false) Map<String, Object> body,
                                     @RequestHeader(name = "Idempotency-Key", required = false) String key,
                                     HttpServletResponse response) {
        if (body == null || !FIELDS.stream().allMatch(field -> body.get(field) instanceof String text && !text.isEmpty())) {
            return problem(400, "InvalidRequest", BODY_DETAIL);
        }
        LocalDate start = parseDate(body.get("checkIn"));
        LocalDate end = parseDate(body.get("checkOut"));
        if (start == null || end == null) return problem(400, "InvalidDates", DATE_DETAIL);
        Room room = rooms.stream().filter(candidate -> candidate.number().equals(body.get("room"))).findFirst().orElse(null);
        if (room == null) return problem(400, "UnknownRoom", "There is no room " + body.get("room") + ".");

        Guest guest = new Guest((String) body.get("guestName"), (String) body.get("guestEmail"));
        DateRange stay = new DateRange(start, end);
        // P12c Step 3: the saga - hold the room, charge the card, confirm - each step its own commit.
        // P11's key is claimed in the hold's transaction, with the Pending reservation and its run: a retry
        // is told what the first attempt was told, or 409 BookingInProgress while it is still running;
        // a key whose booking was not made is freed, so a later attempt books afresh.
        ResponseEntity<?> answer = toHttp(key == null
            ? saga.book(guest, room, stay)
            : saga.book(guest, room, stay, key, requestHash(body)));
        if (answer.getStatusCode().value() == 201) {
            noteWrite();
            cache.invalidate();             // after the unit of work: the booking is saved in PostgreSQL
            ownWrites.remember(response);   // P12: her next reads go to the primary for a while
        }
        return answer;
    }

    // P12: one reservation - the guest's booking page. It reads the replica, except for a guest who
    // has just written: she reads the primary, which certainly has her booking.
    @GetMapping("/reservations/{id}")
    public ResponseEntity<?> findReservation(@PathVariable String id, HttpServletRequest request, HttpServletResponse response) {
        return answered(response, reads.run(ownWrites.choose(request), service -> {
            Reservation found = service.findReservation(id);
            if (found == null) return problem(404, "NotFound", "There is no reservation " + id + ".");
            return ResponseEntity.ok(new ReservationJson(found.id(), found.room().number(),
                found.stay().checkIn().toString(), found.stay().checkOut().toString(),
                found.status().text(), found.specialRequest(), found.version()));
        }));
    }

    @DeleteMapping("/reservations/{id}")
    public ResponseEntity<?> cancel(@PathVariable String id, HttpServletResponse response) {
        ResponseEntity<?> answer = unitOfWork.run((service, keys) -> service.cancel(id)
            ? ResponseEntity.noContent().build()
            : problem(404, "NotFound", "There is no confirmed reservation " + id + "."));
        if (answer.getStatusCode().value() == 204) {
            noteWrite();
            cache.invalidate();             // after the unit of work: the cancel is saved in PostgreSQL
            ownWrites.remember(response);   // P12: a cancel is a write too
        }
        return answer;
    }

    // P12c Step 5: a 409 EditClash kept both edits in the clashes table, so its transaction must commit.
    public static boolean isClash(ResponseEntity<?> answer) {
        return answer.getBody() instanceof Problem problem && problem.title().equals("EditClash");
    }

    // P12c Step 5: what happened to one special-request edit.
    static ResponseEntity<?> editToHttp(SpecialRequestEdit edit, String reservationId) {
        return switch (edit.outcome()) {
            case APPLIED -> ResponseEntity.ok(new SpecialRequestJson(reservationId, edit.text(), edit.version()));
            case STALE -> problem(409, "VersionStale", "Your copy is older than the reservation's: read it again, then make "
                + "your change.");
            case CLASH -> problem(409, "EditClash", "This change and the reservation's were made without seeing each other. "
                + "Both are kept; the front desk will decide.");
            case AHEAD -> problem(400, "InvalidRequest", "basedOn counts changes on machine A that machine A never made.");
            case NOT_FOUND -> problem(404, "NotFound", "There is no confirmed reservation " + reservationId + ".");
        };
    }

    // The special request and the version it was based on, or null if the body is not that.
    static EditRequest parseEdit(Map<String, Object> body) {
        if (body == null || !body.containsKey("specialRequest") || !body.containsKey("basedOn")) return null;
        Object text = body.get("specialRequest");
        // null is the only way to say "nothing": an empty text is refused, not stored as a second "nothing".
        // The length counts characters as the database does, so a letter outside the basic plane counts once.
        if (text != null && (!(text instanceof String request) || request.isEmpty()
                || request.codePointCount(0, request.length()) > SPECIAL_REQUEST_LIMIT)) {
            return null;
        }
        if (!(body.get("basedOn") instanceof Map<?, ?> basedOn)) return null;
        Map<String, Integer> version = new TreeMap<>();
        for (Map.Entry<?, ?> counter : basedOn.entrySet()) {
            // A counter is a 32-bit whole number (format: int32), never negative. Jackson reads a number past
            // 2147483647 as a Long and one with a point as a Double, so neither is an Integer here.
            if (!(counter.getValue() instanceof Integer count) || count < 0) return null;
            version.put(String.valueOf(counter.getKey()), count);
        }
        return new EditRequest((String) text, version);
    }

    // P12c Step 5: the guest's special request, with the version it was based on.
    @PutMapping("/reservations/{id}/special-request")
    public ResponseEntity<?> updateSpecialRequest(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body,
                                                  HttpServletResponse response) {
        EditRequest edit = parseEdit(body);
        if (edit == null) return problem(400, "InvalidRequest", EDIT_DETAIL);
        ResponseEntity<?> answer = unitOfWork.run((service, keys) ->
            editToHttp(service.editSpecialRequest(id, edit.text(), edit.basedOn()), id));
        if (answer.getStatusCode().value() == 200) {
            noteWrite();
            ownWrites.remember(response); // P12: her next read must show her new version, not the replica's old one
        }
        return answer;
    }

    // A body that is not JSON at all never reaches an endpoint, so the detail is chosen here, by path.
    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class})
    public ResponseEntity<?> notJson(HttpServletRequest request) {
        return problem(400, "InvalidRequest", request.getRequestURI().endsWith("/special-request") ? EDIT_DETAIL : BODY_DETAIL);
    }
}
