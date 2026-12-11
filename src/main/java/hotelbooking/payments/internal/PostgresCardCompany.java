package hotelbooking.payments.internal;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;

import hotelbooking.payments.CardCompany;
import hotelbooking.payments.ChargeStatus;
import hotelbooking.payments.RefundStatus;

/**
 * P12c: the card company, supplied complete since in practice it is third-party code. Each call records its
 * decision under the request id in the same transaction as the money; a repeated id is answered from that record.
 * Uses the payments service in docker-compose.yml; one transaction per call, committed before it answers.
 */
public class PostgresCardCompany implements CardCompany {
    private final DataSource payments;

    public PostgresCardCompany(DataSource payments) {
        this.payments = payments;
    }

    @Override
    public ChargeStatus charge(String requestId, String reservationId, String guestEmail, BigDecimal amount) {
        try (Connection connection = payments.getConnection()) {
            connection.setAutoCommit(false);
            ChargeStatus charged = decideCharge(connection, requestId, reservationId, guestEmail, amount);
            connection.commit();
            return charged;
        } catch (SQLException failure) {
            if (!unreachable(failure)) throw new IllegalStateException("The charge " + requestId + " failed.", failure);
            return ChargeStatus.UNAVAILABLE;
        }
    }

    private static ChargeStatus decideCharge(Connection connection, String requestId, String reservationId, String guestEmail,
                                             BigDecimal amount) throws SQLException {
        /* 1. Claim the request id; if already seen, return the earlier decision. */
        if (!claim(connection, requestId, reservationId, guestEmail, "charge", amount)) {
            return kindOf(connection, requestId).equals("charge") ? ChargeStatus.CHARGED : ChargeStatus.DECLINED;
        }
        /* 2. Debit only an open card with sufficient balance. */
        try (PreparedStatement take = connection.prepareStatement(
                "UPDATE accounts SET balance = balance - ? WHERE guest_email = ? AND NOT closed AND balance >= ?")) {
            take.setBigDecimal(1, amount);
            take.setString(2, guestEmail);
            take.setBigDecimal(3, amount);
            if (take.executeUpdate() > 0) return ChargeStatus.CHARGED;
        }
        /* A decline is recorded under the same id, so a repeat stays Declined. */
        try (PreparedStatement decline = connection.prepareStatement(
                "UPDATE charges SET kind = 'declined', amount = 0 WHERE request_id = ?")) {
            decline.setString(1, requestId);
            decline.executeUpdate();
        }
        return ChargeStatus.DECLINED;
    }

    @Override
    public RefundStatus refund(String requestId, String chargeRequest, String reservationId, String guestEmail,
                               BigDecimal amount) {
        try (Connection connection = payments.getConnection()) {
            connection.setAutoCommit(false);
            RefundStatus refunded = decideRefund(connection, requestId, chargeRequest, reservationId, guestEmail, amount);
            if (refunded == RefundStatus.REFUSED) {
                connection.rollback(); /* no refund row: the money is still owed */
            } else {
                connection.commit();
            }
            return refunded;
        } catch (SQLException failure) {
            if (!unreachable(failure)) throw new IllegalStateException("The refund " + requestId + " failed.", failure);
            return RefundStatus.UNAVAILABLE;
        }
    }

    private static RefundStatus decideRefund(Connection connection, String requestId, String chargeRequest, String reservationId,
                                             String guestEmail, BigDecimal amount) throws SQLException {
        /*
         * 1. Void the charge id first. If claimed, it was never charged and now never will be: a late
         * charge finds this row and answers Declined.
         */
        if (claim(connection, chargeRequest, reservationId, guestEmail, "void", BigDecimal.ZERO)) return RefundStatus.REFUNDED;
        if (!kindOf(connection, chargeRequest).equals("charge")) {
            return RefundStatus.REFUNDED; /* declined or already voided: nothing was taken */
        }
        /* 2. Claim the refund's own id; if already seen, it was already refunded. */
        if (!claim(connection, requestId, reservationId, guestEmail, "refund", amount)) return RefundStatus.REFUNDED;
        /* 3. Credit the card; a closed card cannot receive it. */
        try (PreparedStatement give = connection.prepareStatement(
                "UPDATE accounts SET balance = balance + ? WHERE guest_email = ? AND NOT closed")) {
            give.setBigDecimal(1, amount);
            give.setString(2, guestEmail);
            return give.executeUpdate() > 0 ? RefundStatus.REFUNDED : RefundStatus.REFUSED;
        }
    }

    /** Records the decision for an unseen request id; false if already seen, the existing row being the answer. */
    private static boolean claim(Connection connection, String requestId, String reservationId, String guestEmail, String kind,
                                 BigDecimal amount) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO charges (request_id, reservation_id, guest_email, kind, amount) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (request_id) DO NOTHING RETURNING request_id""")) {
            insert.setString(1, requestId);
            insert.setString(2, reservationId);
            insert.setString(3, guestEmail);
            insert.setString(4, kind);
            insert.setBigDecimal(5, amount);
            try (ResultSet row = insert.executeQuery()) {
                return row.next();
            }
        }
    }

    /** The decision recorded for a seen request id. */
    private static String kindOf(Connection connection, String requestId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement("SELECT kind FROM charges WHERE request_id = ?")) {
            select.setString(1, requestId);
            try (ResultSet row = select.executeQuery()) {
                /* Rows are never deleted, so a missing row after a conflict is a real fault. */
                if (!row.next()) throw new IllegalStateException("The charges row for " + requestId + " is gone.");
                return row.getString("kind");
            }
        }
    }

    /**
     * Unreachable: no SQLSTATE (no answer), 08 connection exception, or 57 operator intervention (shutting
     * down, starting up). Anything else, e.g. a deadlock, is a real fault and the request answers 500.
     */
    static boolean unreachable(SQLException failure) {
        String state = failure.getSQLState();
        return state == null || state.startsWith("08") || state.startsWith("57");
    }
}
