package hotelbooking.notifications;

/**
 * Accepted, rejected, completed and queued counts of a queued sender.
 * Invariant when nothing is in flight: accepted == completed + queued; any gap means lost work.
 */
public record NotificationCounts(long accepted, long rejected, long completed, int queued) {}
