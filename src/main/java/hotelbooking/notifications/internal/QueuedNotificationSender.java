package hotelbooking.notifications.internal;

import hotelbooking.notifications.Confirmation;
import hotelbooking.notifications.CountingNotificationSender;
import hotelbooking.notifications.NotificationCounts;
import hotelbooking.notifications.NotificationSender;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * P10: moves confirmations off the request thread to background workers, behind the NotificationSender interface.
 * Bounded queue with offer(), never put(): a full queue rejects instead of blocking the booking. A rejected
 * confirmation does not fail the booking but is counted, so the loss stays visible.
 * Not wired since P12c Step 2: the transactional outbox replaced it (ADR-008).
 */
public class QueuedNotificationSender implements CountingNotificationSender, AutoCloseable {
    private final NotificationSender sender;
    private final BlockingQueue<Confirmation> queue;
    private final List<Thread> workers = new ArrayList<>();
    private final AtomicLong accepted = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicLong completed = new AtomicLong();
    private volatile boolean stopping;

    public QueuedNotificationSender(NotificationSender sender) {
        this(sender, 10, 1);
    }

    public QueuedNotificationSender(NotificationSender sender, int capacity, int workerCount) {
        this.sender = sender;
        this.queue = new ArrayBlockingQueue<>(capacity);
        for (int number = 0; number < workerCount; number++) {
            Thread worker = new Thread(this::drain, "notifications-" + number);
            worker.setDaemon(true);
            worker.start();
            workers.add(worker);
        }
    }

    /** Never blocks or throws, so the booking is never held up. */
    @Override
    public void sendConfirmation(Confirmation confirmation) {
        if (queue.offer(confirmation)) {
            accepted.incrementAndGet();
        } else {
            rejected.incrementAndGet();
        }
    }

    @Override
    public NotificationCounts counts() {
        return new NotificationCounts(accepted.get(), rejected.get(), completed.get(), queue.size());
    }

    /** Drains the queue before stopping the workers, so a graceful shutdown leaves no email unsent. */
    @Override
    public void close() {
        close(true);
    }

    /**
     * drain empties the queue first; otherwise queued work is lost. A killed process loses the queue
     * either way: see docs/measurements/queue-trace.md.
     */
    public void close(boolean drain) {
        try {
            if (drain) {
                while (!queue.isEmpty()) {
                    Thread.sleep(10);
                }
            }
            stopping = true;
            for (Thread worker : workers) {
                worker.join(5000);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void drain() {
        while (!stopping) {
            Confirmation confirmation;
            try {
                confirmation = queue.poll(50, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            if (confirmation == null) {
                continue;
            }
            try {
                sender.sendConfirmation(confirmation);
                completed.incrementAndGet();
            } catch (RuntimeException failure) {
                /*
                 * A failed send is lost but stays accepted and never completed, so
                 * accepted != completed + queued exposes the loss.
                 */
            }
        }
    }
}
