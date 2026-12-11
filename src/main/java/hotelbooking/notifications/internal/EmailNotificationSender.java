package hotelbooking.notifications.internal;

import hotelbooking.notifications.Confirmation;
import hotelbooking.notifications.NotificationSender;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Simulated email sender: counts sends, no network.
 * P10 Step 1: sendSeconds simulates mail-server latency, which the booking request otherwise waits on.
 */
public class EmailNotificationSender implements NotificationSender {
    private final double sendSeconds;
    private final AtomicInteger sent = new AtomicInteger();

    public EmailNotificationSender() {
        this(0);
    }

    public EmailNotificationSender(double sendSeconds) {
        this.sendSeconds = sendSeconds;
    }

    public int sent() {
        return sent.get();
    }

    @Override
    public void sendConfirmation(Confirmation confirmation) {
        if (sendSeconds > 0) {
            try {
                Thread.sleep((long) (sendSeconds * 1000));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        sent.incrementAndGet();
    }
}
