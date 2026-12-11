package hotelbooking.api;

import hotelbooking.notifications.NotificationCounts;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** GET /stats counters. Requests run on several threads, so each counter is an AtomicLong. */
public class Stats {
    final AtomicLong searches = new AtomicLong();
    final AtomicLong databaseQueries = new AtomicLong();
    final AtomicLong cacheHits = new AtomicLong();
    final AtomicLong cacheMisses = new AtomicLong();

    /** GET /stats body; JSON keeps the record's field order. */
    record Counts(long searches, long databaseQueries, long cacheHits, long cacheMisses) {}

    Counts counts() {
        return new Counts(searches.get(), databaseQueries.get(), cacheHits.get(), cacheMisses.get());
    }

    /**
     * P10: GET /stats body when a notification queue is wired: the four search counters, then the queue's
     * accepted, rejected, completed and queued counts.
     */
    Map<String, Object> counts(NotificationCounts queue) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("searches", searches.get());
        answer.put("databaseQueries", databaseQueries.get());
        answer.put("cacheHits", cacheHits.get());
        answer.put("cacheMisses", cacheMisses.get());
        answer.put("notificationsAccepted", queue.accepted());
        answer.put("notificationsRejected", queue.rejected());
        answer.put("notificationsCompleted", queue.completed());
        answer.put("notificationsQueued", queue.queued());
        return answer;
    }
}
