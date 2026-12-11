package hotelbooking.payments.internal;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import hotelbooking.payments.CardCompany;
import hotelbooking.payments.ChargeStatus;
import hotelbooking.payments.RefundStatus;

/**
 * P12c: in-memory card company for the demo, the race and the tests. Same answers as PostgresCardCompany:
 * one decision per request id; refunding a charge never received voids its id.
 */
public class InMemoryCardCompany implements CardCompany {
    /** Guest accounts, matching db/payments.sql. */
    public static final Map<String, BigDecimal> STARTING_BALANCES = Map.of(
        "maya@example.com", BigDecimal.valueOf(500),
        "omar@example.com", BigDecimal.valueOf(500),
        "nora@example.com", BigDecimal.valueOf(500),
        "ali@example.com", BigDecimal.valueOf(100));

    /** One charges-table row: the decision for a request id; kind is charge, declined, refund or void. */
    public record Decision(String kind, BigDecimal amount) {}

    private final Map<String, BigDecimal> balances;
    private final Set<String> closed = new HashSet<>();
    private final Map<String, Decision> charges = new LinkedHashMap<>(); /* request id -> decision */
    private final List<String> calls = new ArrayList<>();                /* every call, in order, for tests */

    public InMemoryCardCompany(Map<String, BigDecimal> balances) {
        this.balances = new HashMap<>(balances);
    }

    /** synchronized: concurrent requests share these maps; deciding and recording happen under one lock. */
    @Override
    public synchronized ChargeStatus charge(String requestId, String reservationId, String guestEmail, BigDecimal amount) {
        calls.add("charge " + requestId);
        Decision decided = charges.get(requestId);
        if (decided != null) {
            return decided.kind().equals("charge") ? ChargeStatus.CHARGED : ChargeStatus.DECLINED;
        }
        BigDecimal balance = balances.get(guestEmail);
        if (balance == null || balance.compareTo(amount) < 0 || closed.contains(guestEmail)) {
            charges.put(requestId, new Decision("declined", BigDecimal.ZERO));
            return ChargeStatus.DECLINED;
        }
        balances.put(guestEmail, balance.subtract(amount));
        charges.put(requestId, new Decision("charge", amount));
        return ChargeStatus.CHARGED;
    }

    @Override
    public synchronized RefundStatus refund(String requestId, String chargeRequest, String reservationId, String guestEmail,
                                            BigDecimal amount) {
        calls.add("refund " + requestId);
        Decision charged = charges.get(chargeRequest);
        if (charged == null) {
            charges.put(chargeRequest, new Decision("void", BigDecimal.ZERO));
            return RefundStatus.REFUNDED;
        }
        if (!charged.kind().equals("charge") || charges.containsKey(requestId)) {
            return RefundStatus.REFUNDED;
        }
        if (closed.contains(guestEmail)) {
            return RefundStatus.REFUSED;
        }
        balances.merge(guestEmail, amount, BigDecimal::add);
        charges.put(requestId, new Decision("refund", amount));
        return RefundStatus.REFUNDED;
    }

    /** P12c Step 4: closes the guest's card; afterwards it is neither charged nor refunded. */
    public synchronized void close(String guestEmail) {
        closed.add(guestEmail);
    }

    /** Current balance per guest. */
    public synchronized Map<String, BigDecimal> balances() {
        return Map.copyOf(balances);
    }

    /** Decisions by request id. */
    public synchronized Map<String, Decision> charges() {
        return Map.copyOf(charges);
    }

    /** Every call, in arrival order. */
    public synchronized List<String> calls() {
        return List.copyOf(calls);
    }
}
