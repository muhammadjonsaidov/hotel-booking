package hotelbooking.notifications.internal;

import hotelbooking.notifications.Confirmation;
import hotelbooking.notifications.NotificationSender;
import jakarta.persistence.EntityManager;
import java.sql.PreparedStatement;
import org.hibernate.Session;

/**
 * P12c Step 2: fulfils NotificationSender by inserting an outbox row in the booking's own transaction,
 * so note and booking commit together. No try/catch: a note that cannot be written must fail the booking.
 */
public class OutboxNotificationSender implements NotificationSender {
    public static final String CONFIRMED_EVENT = "BookingConfirmed";

    private final EntityManager db;

    public OutboxNotificationSender(EntityManager db) {
        this.db = db;
    }

    @Override
    public void sendConfirmation(Confirmation confirmation) {
        String payload = new Note.Payload(confirmation.reservationId(), confirmation.guestEmail(),
            confirmation.roomNumber(), confirmation.checkIn().toString(), confirmation.checkOut().toString()).toJson();
        /* Plain JDBC on the transaction's own connection, like the Reservations stores. */
        db.unwrap(Session.class).doWork(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO outbox (event, reservation_id, payload) VALUES (?, ?, CAST(? AS jsonb))")) {
                insert.setString(1, CONFIRMED_EVENT);
                insert.setString(2, confirmation.reservationId());
                insert.setString(3, payload);
                insert.executeUpdate();
            }
        });
    }
}
