package hotelbooking.api;

import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * P08: cache-aside for the free-room search in Redis, with a 30 s TTL and a version in the key.
 * PostgreSQL is the source of truth; booking and cancelling never read the cache.
 */
public class AvailabilityCache {
    public static final int TTL_SECONDS = 30;
    public static final String VERSION_KEY = "availability:version";
    /**
     * P12 fix: time (ms) of the last booking or cancel. A replica answer shortly after it may miss that write
     * and must not be cached for 30 s.
     */
    public static final String WRITTEN_AT_KEY = "availability:written-at";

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

    public AvailabilityCache(KeyValueStore store) {
        this.store = store;
    }

    public String key(String checkIn, String checkOut) {
        /* The version is part of the key, so raising it makes every older copy unreachable. */
        String version = store.get(VERSION_KEY);
        return "availability:v" + (version == null ? "0" : version) + ":" + checkIn + ":" + checkOut;
    }

    public String get(String key) {
        return store.get(key);
    }

    public void set(String key, String roomNumbers) {
        store.set(key, roomNumbers, TTL_SECONDS);
    }

    /**
     * P12 fix: record a booking or cancel time for as long as a replica may lag behind it.
     * Called before invalidate(), so any search that sees the new version also sees the note.
     */
    public void recordWrite(long nowMs, int seconds) {
        store.set(WRITTEN_AT_KEY, String.valueOf(nowMs), seconds);
    }

    /** Time of the last booking or cancel, or null if there was none recently. */
    public Long lastWriteMs() {
        String value = store.get(WRITTEN_AT_KEY);
        if (value == null || !value.matches("[0-9]{1,18}")) return null;
        return Long.parseLong(value);
    }

    /** A booking or cancel changed availability: bumping the version invalidates every cached search. */
    public void invalidate() {
        store.increment(VERSION_KEY);
    }
}
