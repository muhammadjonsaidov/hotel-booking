package hotelbooking.notifications.internal;

import io.lettuce.core.RedisCommandExecutionException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * P12c Step 2: message broker on Redis Streams (broker service in docker-compose.yml); the only Redis-aware
 * class. Published notes stay in the stream, and a delivered but unacknowledged note is redelivered when the
 * same consumer reads from the start, so a killed reader loses nothing.
 */
public class RedisStreamBroker implements OutboxRelay.Publisher {
    public static final String STREAM = "notes";
    public static final String GROUP = "email";    /* one group per reader kind; currently only the email service */
    public static final String CONSUMER = "hotel"; /* fixed, so after a restart it gets its unacknowledged notes back */

    /** A note as delivered. entryId identifies this copy: a note published twice is two entries, one note id. */
    public record Delivery(String entryId, Note note) {}

    private final LettuceConnectionFactory connections;
    private final StringRedisTemplate redis;

    /** connections: this broker's own Redis connection, configured by Main to fail fast. */
    public RedisStreamBroker(LettuceConnectionFactory connections) {
        this.connections = connections;
        this.redis = new StringRedisTemplate(connections);
    }

    /**
     * XGROUP CREATE notes email 0 MKSTREAM: from id 0 so notes published before the first start are read;
     * MKSTREAM (the true) creates the stream if empty. An existing group is the normal case after that.
     */
    public void ensureGroup() {
        try {
            redis.execute((RedisCallback<String>) connection -> connection.streamCommands()
                .xGroupCreate(STREAM.getBytes(StandardCharsets.UTF_8), GROUP, ReadOffset.from("0"), true));
        } catch (RedisSystemException error) {
            /* Redis errors start with their name; BUSYGROUP means the group already exists. */
            Throwable answer = error.getCause();
            if (answer == null || !String.valueOf(answer.getMessage()).startsWith("BUSYGROUP")) throw error;
        }
    }

    /** With appendfsync always, XADD returns only once the note is on the broker's disk. */
    @Override
    public void publish(Note note) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("note", String.valueOf(note.id()));
        fields.put("event", note.event());
        fields.put("reservation", note.reservationId());
        fields.put("payload", note.payload());
        redis.opsForStream().add(MapRecord.create(STREAM, fields));
    }

    /**
     * Own unacknowledged notes first (id 0), then new ones ({@code ">"}). No BLOCK: the email service polls
     * every 200 ms, which works the same in every course language.
     */
    public List<Delivery> read() {
        for (String start : List.of("0", ">")) {
            /* Every read overload takes generic varargs (StreamOffset<K>...); one offset is passed, so the array is safe. */
            @SuppressWarnings("unchecked")
            List<MapRecord<String, Object, Object>> entries = redis.opsForStream().read(Consumer.from(GROUP, CONSUMER),
                StreamReadOptions.empty().count(10), StreamOffset.create(STREAM, ReadOffset.from(start)));
            List<Delivery> deliveries = new ArrayList<>();
            for (MapRecord<String, Object, Object> entry : entries) {
                Map<Object, Object> fields = entry.getValue();
                /* A pending entry deleted from the stream returns no fields: nothing to send. */
                if (fields.isEmpty()) continue;
                deliveries.add(new Delivery(entry.getId().getValue(), new Note(Long.parseLong((String) fields.get("note")),
                    (String) fields.get("event"), (String) fields.get("reservation"), (String) fields.get("payload"))));
            }
            if (!deliveries.isEmpty()) return deliveries;
        }
        return List.of();
    }

    public void acknowledge(Delivery delivery) {
        redis.opsForStream().acknowledge(STREAM, GROUP, delivery.entryId());
    }

    /** Drops the connection after an error so the next command reconnects, e.g. to a restarted broker. */
    @Override
    public void reconnect() {
        connections.resetConnection();
    }

    /**
     * True if the broker was unreachable or timed out, false if it answered with an error (WRONGTYPE, NOGROUP).
     * Lettuce wraps both a dropped-connection refusal and a broker error in RedisSystemException; only the
     * broker error carries RedisCommandExecutionException as its cause.
     */
    public static boolean didNotAnswer(Throwable error) {
        if (error instanceof RedisConnectionFailureException || error instanceof QueryTimeoutException) return true;
        return error instanceof RedisSystemException && !(error.getCause() instanceof RedisCommandExecutionException);
    }
}
