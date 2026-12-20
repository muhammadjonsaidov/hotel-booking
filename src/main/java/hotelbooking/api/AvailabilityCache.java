package hotelbooking.api;

import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * P08: cache-aside for the free-room search in Redis, with a 30 s TTL and a version in the key.
 * PostgreSQL is the source of truth; booking and cancelling never read the cache.
 * Fix after P13: a cache that does not answer never changes an answer. A failed command counts as a miss or is
 * skipped, and the cache is then left alone for {@link #SKIP_AFTER_FAILURE}, so a stopped cache costs one wait
 * (up to 2 s), not one per call. A version bump skipped meanwhile leaves a copy at most 30 s old, as before.
 */
public class AvailabilityCache {
    public static final int TTL_SECONDS = 30;
    public static final String VERSION_KEY = "availability:version";
    /**
     * P12 fix: time (ms) of the last booking or cancel. A replica answer shortly after it may miss that write
     * and must not be cached for 30 s.
     */
    public static final String WRITTEN_AT_KEY = "availability:written-at";
    /** Fix after P13: how long the cache is skipped after a command fails, before it is tried again. */
    static final Duration SKIP_AFTER_FAILURE = Duration.ofSeconds(5);

    /** The Redis commands the cache uses: GET, SET with a TTL, and INCR. */
    public interface KeyValueStore {
        /** null when Redis has no value for the key. */
        String get(String key);

        void set(String key, String value, int ttlSeconds);

        void increment(String key);
    }

    /** KeyValueStore backed by Redis. */
    public static class RedisKeyValueStore implements KeyValueStore {
        private final StringRedisTemplate redis;

        public RedisKeyValueStore(StringRedisTemplate redis) {
            this.redis = redis;
        }

        @Override
        public String get(String key) {
            return redis.opsForValue().get(key);
        }

        @Override
        public void set(String key, String value, int ttlSeconds) {
            redis.opsForValue().set(key, value, Duration.ofSeconds(ttlSeconds));
        }

        @Override
        public void increment(String key) {
            redis.opsForValue().increment(key);
        }
    }

    /** Cached value: the free room numbers for one stay, e.g. "R7,R8". */
    private final KeyValueStore store;
    /** Fix after P13: whether the last command failed, and when (System.nanoTime). */
    private volatile boolean down;
    private volatile long downSince;

    public AvailabilityCache(KeyValueStore store) {
        this.store = store;
    }

    /** Fix after P13: runs one command; on failure, or while skipping, answers whenDown instead. */
    private <T> T attempt(Supplier<T> command, T whenDown) {
        if (down && System.nanoTime() - downSince < SKIP_AFTER_FAILURE.toNanos()) return whenDown;
        try {
            T result = command.get();
            if (down) {
                down = false;
                System.out.println("Search cache: answering again.");
            }
            return result;
        } catch (DataAccessException failure) {
            if (!down) System.out.println("Search cache: not answering - searches read the database; trying again every "
                + SKIP_AFTER_FAILURE.toSeconds() + " s.");
            downSince = System.nanoTime();
            down = true;
            return whenDown;
        }
    }

    public String key(String checkIn, String checkOut) {
        /* The version is part of the key, so raising it makes every older copy unreachable. */
        String version = attempt(() -> store.get(VERSION_KEY), null);
        return "availability:v" + (version == null ? "0" : version) + ":" + checkIn + ":" + checkOut;
    }

    /** The cached free rooms, or null on a miss - and while the cache is not answering. */
    public String get(String key) {
        return attempt(() -> store.get(key), null);
    }

    public void set(String key, String roomNumbers) {
        attempt(() -> {
            store.set(key, roomNumbers, TTL_SECONDS);
            return null;
        }, null);
    }

    /**
     * P12 fix: record a booking or cancel time for as long as a replica may lag behind it.
     * Called before invalidate(), so any search that sees the new version also sees the note.
     */
    public void recordWrite(long nowMs, int seconds) {
        attempt(() -> {
            store.set(WRITTEN_AT_KEY, String.valueOf(nowMs), seconds);
            return null;
        }, null);
    }

    /** Time of the last booking or cancel, or null if there was none recently. */
    public Long lastWriteMs() {
        String value = attempt(() -> store.get(WRITTEN_AT_KEY), null);
        if (value == null || !value.matches("[0-9]{1,18}")) return null;
        return Long.parseLong(value);
    }

    /** A booking or cancel changed availability: bumping the version invalidates every cached search. */
    public void invalidate() {
        attempt(() -> {
            store.increment(VERSION_KEY);
            return null;
        }, null);
    }
}
