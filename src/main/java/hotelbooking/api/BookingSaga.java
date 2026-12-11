package hotelbooking.api;

import hotelbooking.payments.CardCompany;
import hotelbooking.payments.ChargeStatus;
import hotelbooking.payments.RefundStatus;
import hotelbooking.reservations.BookingResult;
import hotelbooking.reservations.BookingService;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Guest;
import hotelbooking.reservations.IdempotencyStore;
import hotelbooking.reservations.KeyClaim;
import hotelbooking.rooms.Room;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * P12c Steps 3 and 4: orchestrated booking saga of three local transactions - hold room, charge deposit, confirm.
 * A refused later step is compensated (room released, deposit refunded). Progress is a saga_runs row written in
 * the step's own transaction; on restart every unfinished run resumes from its recorded state.
 */
public class BookingSaga {
    /**
     * Success path: {@code room_reserved -> charged -> done}. compensating, compensated and stuck track only the deposit:
     * the room is already released in the transaction that decided "not booked".
     */
    public enum State {
        ROOM_RESERVED("room_reserved"),
        CHARGED("charged"),
        DONE("done"),
        COMPENSATING("compensating"),
        COMPENSATED("compensated"),
        STUCK("stuck");

        private final String text;

        State(String text) {
            this.text = text;
        }

        /** Value stored in saga_runs. */
        public String text() {
            return text;
        }

        public static State fromText(String text) {
            for (State state : values()) {
                if (state.text.equals(text)) return state;
            }
            throw new IllegalArgumentException("Unknown saga state: " + text);
        }

        /** A run in this state still needs driving; recovery resumes it at the next start. */
        public boolean unfinished() {
            return this == ROOM_RESERVED || this == CHARGED || this == COMPENSATING;
        }
    }

    /** The guest's answer, stored with the decision so a repeated request gets the same answer. */
    public enum Outcome {
        BOOKED("Booked"),
        DEPOSIT_DECLINED("DepositDeclined"),
        /**
         * A charge plus refund is not P12b's Unavailable/NotBooked ("nothing was taken"): it gets its own titles,
         * so the old titles keep their meaning.
         */
        ROOM_WITHDRAWN("RoomWithdrawn"),
        DEPOSIT_UNCONFIRMED("DepositUnconfirmed");

        private final String text;

        Outcome(String text) {
            this.text = text;
        }

        /** Value stored in saga_runs. */
        public String text() {
            return text;
        }

        public static Outcome fromText(String text) {
            for (Outcome outcome : values()) {
                if (outcome.text.equals(text)) return outcome;
            }
            throw new IllegalArgumentException("Unknown saga outcome: " + text);
        }
    }

    /** One row of saga_runs. */
    public record SagaRun(String reservationId, State state, String guestEmail, BigDecimal amount, String chargeRequest,
                          String refundRequest, Outcome outcome, String note) {
        /** The hold step's run: no outcome yet, no refund owed. */
        public SagaRun(String reservationId, State state, String guestEmail, BigDecimal amount, String chargeRequest) {
            this(reservationId, state, guestEmail, amount, chargeRequest, null, null, null);
        }

        /** Steps produce a modified copy; a run is never changed in place. */
        public SagaRun withState(State newState) {
            return new SagaRun(reservationId, newState, guestEmail, amount, chargeRequest, refundRequest, outcome, note);
        }

        public SagaRun withOutcome(Outcome newOutcome) {
            return new SagaRun(reservationId, state, guestEmail, amount, chargeRequest, refundRequest, newOutcome, note);
        }

        public SagaRun withRefundRequest(String newRefundRequest) {
            return new SagaRun(reservationId, state, guestEmail, amount, chargeRequest, newRefundRequest, outcome, note);
        }

        public SagaRun withNote(String newNote) {
            return new SagaRun(reservationId, state, guestEmail, amount, chargeRequest, refundRequest, outcome, newNote);
        }
    }

    /** saga_runs store, written in the same transaction as the step that changes the run. */
    public interface SagaLog {
        void start(SagaRun run);

        /**
         * Compare-and-set: writes run only if the row is still in fromState.
         * False means another driver moved it first and this one must stop.
         */
        boolean move(SagaRun run, State fromState);

        /** null when there is no run for this reservation. */
        SagaRun find(String reservationId);

        /** Runs still to be driven on, oldest reservation first. */
        List<SagaRun> unfinished();
    }

    /**
     * What one hotel transaction works with: booking service, keys and saga_runs share one database,
     * so a single transaction can change all three.
     */
    public record HotelWork(BookingService service, IdempotencyStore keys, SagaLog runs) {}

    /** Runs work in one hotel transaction; commits when work returns, rolls back on an exception. */
    @FunctionalInterface
    public interface Hotel {
        void run(Consumer<HotelWork> work);
    }

    /** Result of resuming one unfinished run: the state found and the state it ended in. */
    public record Resumed(String reservationId, State found, State ended) {}

    /**
     * Answer to a request or a same-key repeat; exactly one of outcome, inProgress, keyReused and refused
     * is set.
     */
    public record SagaAnswer(String reservationId, Outcome outcome, boolean inProgress, boolean keyReused, String refused) {
        static SagaAnswer decided(String reservationId, Outcome outcome) {
            return new SagaAnswer(reservationId, outcome, false, false, null);
        }

        static SagaAnswer stillInProgress(String reservationId) {
            return new SagaAnswer(reservationId, null, true, false, null);
        }

        static SagaAnswer reusedKey() {
            return new SagaAnswer(null, null, false, true, null);
        }

        /** Refused before anything was written: Unavailable or InvalidDates. */
        static SagaAnswer refusedAs(String refused) {
            return new SagaAnswer(null, null, false, false, refused);
        }

        /** Printed form used by the demo and tests, e.g. "Booked R101", "DepositDeclined R102", "Unavailable". */
        @Override
        public String toString() {
            if (outcome != null) return outcome.text() + " " + reservationId;
            if (inProgress) return "BookingInProgress " + reservationId;
            if (keyReused) return "IdempotencyKeyReused";
            return refused;
        }
    }

    /** Another driver moved the run first: this driver stops and its transaction rolls back. */
    static class LostRace extends RuntimeException {
        LostRace(String message) {
            super(message);
        }
    }

    private final Hotel hotel;
    private final CardCompany card;
    private final Consumer<String> afterCharge;
    private final Runnable roomsChanged;

    public BookingSaga(Hotel hotel, CardCompany card) {
        this(hotel, card, chargeRequest -> { }, () -> { });
    }

    public BookingSaga(Hotel hotel, CardCompany card, Consumer<String> afterCharge) {
        this(hotel, card, afterCharge, () -> { });
    }

    /**
     * afterCharge is the hook for P12c Step 4's crash switch; roomsChanged runs after every committed step that
     * holds or releases a room (search cache invalidation).
     */
    public BookingSaga(Hotel hotel, CardCompany card, Consumer<String> afterCharge, Runnable roomsChanged) {
        this.hotel = hotel;
        this.card = card;
        this.afterCharge = afterCharge;
        this.roomsChanged = roomsChanged;
    }

    public SagaAnswer book(Guest guest, Room room, DateRange stay) {
        return book(guest, room, stay, null, "");
    }

    public SagaAnswer book(Guest guest, Room room, DateRange stay, String key, String requestHash) {
        Object started = inHotel(work -> hold(work, guest, room, stay, key, requestHash));
        if (started instanceof SagaAnswer answer) return answer;
        SagaRun run = (SagaRun) started;
        roomsChanged.run();
        drive(run);
        return inHotel(work -> answer(work.runs().find(run.reservationId()), run.reservationId()));
    }

    /** Called at startup, before requests are served: drives every unfinished run on from its state. */
    public List<Resumed> resumeUnfinished() {
        List<Resumed> resumed = new ArrayList<>();
        for (SagaRun run : inHotel(work -> work.runs().unfinished())) {
            drive(run);
            SagaRun after = inHotel(work -> work.runs().find(run.reservationId()));
            resumed.add(new Resumed(run.reservationId(), run.state(), after.state()));
        }
        return resumed;
    }

    /* ---------------------------------------------------------------- step 1, in the request's transaction */

    /** Returns the run to drive on (SagaRun), or the final answer when there is nothing to drive (SagaAnswer). */
    private static Object hold(HotelWork work, Guest guest, Room room, DateRange stay, String key, String requestHash) {
        if (key != null) {
            KeyClaim claim = work.keys().claim(key, requestHash);
            if (!claim.claimed()) {
                if (!claim.storedHash().equals(requestHash)) return SagaAnswer.reusedKey();
                String stored = claim.storedReservationId();
                return answer(stored == null ? null : work.runs().find(stored), stored);
            }
        }
        BookingResult held = work.service().hold(guest, room, stay);
        if (held.reservationId() == null) {
            if (key != null) work.keys().release(key); /* refused before any write: free the key for a later attempt */
            return SagaAnswer.refusedAs(held.outcome());
        }
        /* Pending reservation, its run and its key commit in one transaction (they share a database). */
        BigDecimal amount = BookingService.DEPOSIT_PER_NIGHT.multiply(BigDecimal.valueOf(stay.nights()));
        SagaRun run = new SagaRun(held.reservationId(), State.ROOM_RESERVED, guest.email(), amount, "c-" + held.reservationId());
        work.runs().start(run);
        if (key != null) work.keys().complete(key, held.reservationId());
        return run;
    }

    /* ---------------------------------------------------------------- steps 2 to 4 */

    private void drive(SagaRun run) {
        /* Each step returns the updated run, so the next step builds on what this one decided. */
        try {
            SagaRun current = run;
            if (current.state() == State.ROOM_RESERVED) current = charge(current);
            if (current.state() == State.CHARGED) current = confirm(current);
            if (current.state() == State.COMPENSATING) refund(current);
        } catch (LostRace lost) {
            /* Another driver owns this run; its decision in saga_runs supplies the answer. */
        }
    }

    private SagaRun charge(SagaRun run) {
        /*
         * The request id is made once in step 1 and reused on every attempt, so the card company answers a
         * repeat from its own record and never charges twice.
         */
        ChargeStatus charged = card.charge(run.chargeRequest(), run.reservationId(), run.guestEmail(), run.amount());
        if (charged == ChargeStatus.CHARGED) {
            afterCharge.accept(run.chargeRequest());
            SagaRun moved = run.withState(State.CHARGED);
            hotel.run(work -> move(work, moved, State.ROOM_RESERVED));
            return moved;
        }
        if (charged == ChargeStatus.DECLINED) {
            /* Nothing taken, nothing owed: straight to compensated. */
            return notBooked(run.withState(State.COMPENSATED).withOutcome(Outcome.DEPOSIT_DECLINED), State.ROOM_RESERVED);
        }
        /*
         * Unavailable: the charge outcome is unknown, so compensate as if it happened; refunding a charge
         * that was never made voids it instead.
         */
        return notBooked(run.withState(State.COMPENSATING).withOutcome(Outcome.DEPOSIT_UNCONFIRMED)
            .withRefundRequest("r-" + run.reservationId()), State.ROOM_RESERVED);
    }

    private SagaRun confirm(SagaRun run) {
        SagaRun decided = inHotel(work -> confirmOrLetGo(work, run));
        roomsChanged.run();
        return decided;
    }

    private static SagaRun confirmOrLetGo(HotelWork work, SagaRun run) {
        if (work.service().canConfirm(run.reservationId())) {
            SagaRun booked = run.withState(State.DONE).withOutcome(Outcome.BOOKED);
            move(work, booked, State.CHARGED);              /* the first write of the step */
            work.service().confirm(run.reservationId());    /* Confirmed, and the outbox row */
            return booked;
        }
        /* Front desk refuses: the room went out of service while the deposit was being taken. */
        SagaRun refused = run.withState(State.COMPENSATING).withOutcome(Outcome.ROOM_WITHDRAWN)
            .withRefundRequest("r-" + run.reservationId());
        decideNotBooked(work, refused, State.CHARGED);
        return refused;
    }

    private void refund(SagaRun run) {
        String refundRequest = run.refundRequest() != null ? run.refundRequest() : "r-" + run.reservationId();
        RefundStatus refunded = card.refund(refundRequest, run.chargeRequest(), run.reservationId(), run.guestEmail(), run.amount());
        if (refunded == RefundStatus.REFUNDED) {
            hotel.run(work -> move(work, run.withState(State.COMPENSATED), State.COMPENSATING));
        } else if (refunded == RefundStatus.REFUSED) {
            /* Permanent failure (card closed): retrying cannot help, so record it as stuck for manual follow-up. */
            String note = "refund " + refundRequest + " refused: the card is closed";
            hotel.run(work -> move(work, run.withState(State.STUCK).withNote(note), State.COMPENSATING));
        }
        /* Unavailable: the run stays compensating and the next start retries the refund. */
    }

    private SagaRun notBooked(SagaRun decided, State fromState) {
        hotel.run(work -> decideNotBooked(work, decided, fromState));
        roomsChanged.run();
        return decided;
    }

    /** Runs work in one hotel transaction and returns its result. */
    private <T> T inHotel(Function<HotelWork, T> work) {
        AtomicReference<T> answer = new AtomicReference<>();
        hotel.run(step -> answer.set(work.apply(step)));
        return answer.get();
    }

    /**
     * Compare-and-set, always a step's first write: if another driver moved first, the whole transaction
     * rolls back and this driver stops.
     */
    static void move(HotelWork work, SagaRun run, State fromState) {
        if (!work.runs().move(run, fromState)) {
            throw new LostRace(run.reservationId() + " is no longer " + fromState.text());
        }
    }

    /**
     * Decides "not booked" in one transaction: new run state, room released, key freed.
     * The room is released before the refund, which depends on the card company and may take a while.
     */
    static void decideNotBooked(HotelWork work, SagaRun decided, State fromState) {
        move(work, decided, fromState);
        work.service().release(decided.reservationId());
        work.keys().releaseFor(decided.reservationId());
    }

    /** Answer for a request or a same-key repeat, derived from one run. */
    static SagaAnswer answer(SagaRun run, String reservationId) {
        if (run == null) return SagaAnswer.decided(reservationId, Outcome.BOOKED); /* key predates the saga: P11's answer */
        if (run.outcome() == null) return SagaAnswer.stillInProgress(reservationId);
        return SagaAnswer.decided(reservationId, run.outcome());
    }
}
