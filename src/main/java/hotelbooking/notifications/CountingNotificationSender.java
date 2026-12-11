package hotelbooking.notifications;

/**
 * P10: a NotificationSender that also reports accepted, rejected, completed and queued counts.
 * BookingService still depends only on NotificationSender.
 */
public interface CountingNotificationSender extends NotificationSender {
    NotificationCounts counts();
}
