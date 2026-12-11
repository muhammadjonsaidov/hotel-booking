package hotelbooking.payments;

public enum PaymentStatus {
    PAID,
    DECLINED,
    // P12b: the payments database did not answer, so nothing is known about the money.
    UNAVAILABLE
}
