package hotelbooking;

import hotelbooking.api.AvailabilityCache;
import hotelbooking.api.CountingReservationStore;
import hotelbooking.api.HotelApi;
import hotelbooking.api.ReadYourWrites;
import hotelbooking.api.ReadYourWrites.ReadAnswer;
import hotelbooking.api.ReadYourWrites.ReadFrom;
import hotelbooking.api.ReadYourWrites.ReadWork;
import hotelbooking.api.Stats;
import hotelbooking.api.BookingSaga;
import hotelbooking.api.BookingSaga.HotelWork;
import hotelbooking.api.BookingSaga.SagaAnswer;
import hotelbooking.api.InMemorySagaLog;
import hotelbooking.api.PostgresSagaLog;

import hotelbooking.payments.internal.InMemoryCardCompany;
import hotelbooking.payments.internal.PostgresCardCompany;
import hotelbooking.reservations.BookingService;
import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Guest;
import hotelbooking.reservations.internal.InMemoryIdempotencyStore;
import hotelbooking.reservations.internal.InMemoryReservationStore;
import hotelbooking.reservations.internal.PostgresIdempotencyStore;
import hotelbooking.reservations.internal.PostgresReservationStore;

import hotelbooking.notifications.CountingNotificationSender;
import hotelbooking.notifications.NotificationCounts;
import hotelbooking.notifications.internal.EmailNotificationSender;
import hotelbooking.notifications.internal.EmailService;
import hotelbooking.notifications.internal.OutboxNotificationSender;
import hotelbooking.notifications.internal.OutboxRelay;
import hotelbooking.notifications.internal.RedisStreamBroker;

import hotelbooking.rooms.FrontDesk;
import hotelbooking.rooms.Room;
import hotelbooking.rooms.RoomCatalog;
import hotelbooking.rooms.internal.InMemoryRoomCatalog;
import hotelbooking.rooms.internal.InMemoryFrontDesk;
import hotelbooking.rooms.internal.PostgresFrontDesk;
import hotelbooking.rooms.internal.PostgresRoomCatalog;

import com.zaxxer.hikari.HikariDataSource;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceException;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import org.hibernate.Session;
import org.hibernate.SessionFactory;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Spring Boot app: web server and PostgreSQL from application.properties; hotelApi wires the endpoints.
 *
 * <p>Modes:
 * <pre>
 * ./gradlew bootRun               API on :5080 with PostgreSQL and Redis (docker compose up -d first)
 * ./gradlew run --args="--demo"   P06 demo on in-memory lists
 * ./gradlew run --args="--race"   two concurrent bookings of the same room
 * java -jar build/libs/hotel-booking-1.0-SNAPSHOT.jar --commit-cost   P12b Step 4: two-phase commit cost
 * </pre>
 * <p>Environment:
 * <pre>
 * HOTEL_PORT                  e.g. 5081 for a second instance
 * HOTEL_SLOW_STEP (0)         seconds each booking pauses between check and save
 * HOTEL_EMAIL_SECONDS (0)     seconds each confirmation email takes, to mimic a real mail server
 * HOTEL_BROKER_PORT (6380)    message broker port (P12c)
 * HOTEL_CRASH_AFTER_CHARGE    1: halt after the deposit is charged, before the saga records it (P12c Step 4)
 * HOTEL_CRASH_BEFORE_MARK     1: halt after the relay publishes a note, before marking it sent (P12c Step 2)
 * HOTEL_REPLICA_PORT (5433)   read replica port (P12)
 * HOTEL_PAYMENTS_PORT (5434)  card company database port (P12b, P12c)
 * HOTEL_DB_PASSWORD (hotel)   password of the hotel user on db, replica and payments
 * </pre>
 */
@SpringBootConfiguration
@EnableAutoConfiguration
public class Main {
    /** Fix after P12: how long reads bypass a replica that has just failed to answer. */
    private static final Duration REPLICA_REST = Duration.ofSeconds(5);

    private static final Room R7 = new Room("R7", "Standard");
    private static final Room R8 = new Room("R8", "Deluxe");
    private static final Guest MAYA = new Guest("Maya", "maya@example.com");
    private static final Guest OMAR = new Guest("Omar", "omar@example.com");
    private static final Guest NORA = new Guest("Nora", "nora@example.com");

    /** The wiring selects internal implementations and connects them through their public contracts. */
    private static final RoomCatalog CATALOG = new InMemoryRoomCatalog(List.of(R7, R8));

    /** P12c: reads never hold rooms, so any call to this front desk is a bug. */
    private static final FrontDesk NO_FRONT_DESK = room -> {
        throw new IllegalStateException("A read asked the front desk about " + room.number() + ".");
    };

    /**
     * P12c Step 2: no in-memory queue remains, so the four /stats notification counters stay 0.
     * Reads never send confirmations; any call is a bug.
     */
    private static final CountingNotificationSender NO_QUEUE = new CountingNotificationSender() {
        @Override
        public void sendConfirmation(hotelbooking.notifications.Confirmation confirmation) {
            throw new IllegalStateException("A read confirmed " + confirmation.reservationId() + ".");
        }

        @Override
        public NotificationCounts counts() {
            return new NotificationCounts(0, 0, 0, 0);
        }
    };

    public static void main(String[] args) throws InterruptedException, SQLException {
        if (List.of(args).contains("--commit-cost")) CommitCost.run();
        else if (List.of(args).contains("--race")) runRace();
        else if (List.of(args).contains("--demo")) runDemo();
        else SpringApplication.run(Main.class, args);
    }

    /** Web app wiring: rooms and reservations in PostgreSQL. */
    @Bean
    HotelApi hotelApi(EntityManager db, TransactionTemplate transactions, StringRedisTemplate redis,
                      DataSource primary, EntityManagerFactory tables) {
        List<Room> rooms = new PostgresRoomCatalog(db).all();
        /*
         * P10: bookings never wait for the mail server; HOTEL_EMAIL_SECONDS simulates a slow one.
         * P12c Step 2: the email service sends after the booking commits; P10's in-memory queue and its
         * shutdown drain are removed (docs/measurements/outbox-trace.md, P12c Step 1).
         */
        EmailNotificationSender email = new EmailNotificationSender(
                Double.parseDouble(System.getenv().getOrDefault("HOTEL_EMAIL_SECONDS", "0")));
        Stats stats = new Stats();
        try (RedisConnection connection = redis.getRequiredConnectionFactory().getConnection()) {
            connection.ping(); /* fail start-up if Redis is not running */
        }
        AvailabilityCache cache = new AvailabilityCache(new AvailabilityCache.RedisKeyValueStore(redis));
        /* P09 Step 1: widens the check-to-save gap so the race reproduces on every run. */
        int slowStepMs = (int) (Double.parseDouble(System.getenv().getOrDefault("HOTEL_SLOW_STEP", "0")) * 1000);
        String hotelUrl = "jdbc:postgresql://localhost:" + System.getenv().getOrDefault("HOTEL_DB_PORT", "5432") + "/hotel";
        /*
         * P12c Step 3: card company database. When it is down a booking is refused within 2 s, not left hanging;
         * connections idle over 0.5 s are validated before use, so a restarted database is reconnected.
         * P12b's two-phase commit coordinator is removed: the card company does not support PREPARE TRANSACTION.
         */
        HikariDataSource payments = pool("payments", "jdbc:postgresql://localhost:"
            + System.getenv().getOrDefault("HOTEL_PAYMENTS_PORT", "5434") + "/payments");
        payments.setConnectionTimeout(2000);
        PostgresCardCompany card = new PostgresCardCompany(payments);

        /*
         * P12c Step 2: relay and email service each own a hotel and a broker connection, so neither waits
         * for a connection held by a request.
         */
        int brokerPort = Integer.parseInt(System.getenv().getOrDefault("HOTEL_BROKER_PORT", "6380"));
        OutboxRelay relay = new OutboxRelay(loopPool("relay", hotelUrl),
            new RedisStreamBroker(brokerConnection(brokerPort)), Main::crashBeforeMark);
        EmailService emailService = new EmailService(loopPool("email-service", hotelUrl),
            new RedisStreamBroker(brokerConnection(brokerPort)), email);
        relay.start();
        emailService.start();
        /*
         * A graceful stop ends both loops between passes; after a crash, unsent work stays in the outbox
         * or pending with the broker.
         */
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            relay.stop();
            emailService.stop();
        }, "outbox-stop"));

        /*
         * P12c: one saga step is one hotel transaction (reservations, keys, saga_runs on one EntityManager):
         * commits when work returns, rolls back on exception. P12c Step 2: the confirm step writes the outbox row
         * in the same transaction.
         */
        BookingSaga.Hotel hotel = work -> transactions.executeWithoutResult(transaction -> {
            PostgresReservationStore store = new PostgresReservationStore(db, rooms);
            BookingService service = new BookingService(rooms, new CountingReservationStore(store, stats),
                new PostgresFrontDesk(db), new OutboxNotificationSender(db), slowStepMs);
            work.accept(new HotelWork(service, new PostgresIdempotencyStore(db), new PostgresSagaLog(db)));
            store.saveChanges();
        });
        /*
         * P12c: the search cache never decides a booking. An unreachable cache is logged and skipped; the stale
         * entry expires within 30 s. Only cache-client failures (these three Spring Data Redis types) are caught.
         */
        Runnable roomsChanged = () -> {
            try {
                cache.invalidate();
            } catch (RedisConnectionFailureException | QueryTimeoutException | RedisSystemException cacheFailure) {
                System.out.println("Search cache: not cleared - a search can be up to 30 seconds old.");
            }
        };
        BookingSaga saga = new BookingSaga(hotel, card, Main::crashAfterCharge, roomsChanged);
        /*
         * P12c Step 4: before any request, resume every saga a crash left halfway, from saga_runs, via the request
         * code path so a resumed charge reuses the same charge. The port opens only after all beans are built.
         */
        for (BookingSaga.Resumed run : saga.resumeUnfinished()) {
            System.out.println("Recovery: " + run.reservationId() + " was " + run.found().text() + ", now " + run.ended().text() + ".");
        }

        /*
         * Cancel or special-request edit: a fresh store in its own transaction, counted for /stats; commits on 2xx.
         * P12c Step 5: a 409 EditClash also commits, to keep its clashes row; every other refusal rolls back.
         */
        HotelApi.UnitOfWork unitOfWork = work ->
            transactions.execute(transaction -> {
                PostgresReservationStore store = new PostgresReservationStore(db, rooms);
                PostgresIdempotencyStore keys = new PostgresIdempotencyStore(db);
                var result = work.apply(new BookingService(rooms, new CountingReservationStore(store, stats),
                    new PostgresFrontDesk(db), new OutboxNotificationSender(db), slowStepMs), keys);
                if (store.wasRefused() || !(result.getStatusCode().is2xxSuccessful() || HotelApi.isClash(result))) {
                    transaction.setRollbackOnly();
                    return result;
                }
                store.saveChanges();
                return result;
            });

        /*
         * P12: replica pool, built here rather than as a DataSource @Bean, which would disable Spring Boot's
         * primary auto-configuration. Connects on first read, so the app starts while the replica is down.
         */
        HikariDataSource replica = new HikariDataSource();
        replica.setPoolName("replica");
        replica.setJdbcUrl("jdbc:postgresql://localhost:" + System.getenv().getOrDefault("HOTEL_REPLICA_PORT", "5433") + "/hotel");
        replica.setUsername("hotel");
        replica.setPassword(DB_PASSWORD);
        /*
         * A stopped replica costs a reader 1 s before falling back, not the default 30 s. No idle minimum: a pool
         * keeping one retries in the background with growing backoff and may still be waiting once the replica returns.
         */
        replica.setConnectionTimeout(1000);
        replica.setMinimumIdle(0);
        /*
         * Fix after P12: a replica that accepts but never answers (frozen, or packets silently dropped) must not
         * hold a request thread; after 3 s of silence the read fails over to the primary. Replica reads take ms.
         */
        replica.addDataSourceProperty("socketTimeout", "3");

        /*
         * P12: how long a guest's reads stay on the primary after a write; must far exceed the replication lag
         * measured in P12 Step 2. Override with HOTEL_READ_YOUR_WRITES_SECONDS.
         */
        ReadYourWrites ownWrites = new ReadYourWrites(Clock.systemUTC(),
                Duration.ofSeconds(Integer.parseInt(System.getenv().getOrDefault("HOTEL_READ_YOUR_WRITES_SECONDS", "5"))));

        /*
         * P12: one read on one database: a pooled connection with a Hibernate session on it; no transaction, no save.
         */
        SessionFactory sessions = tables.unwrap(SessionFactory.class);
        BiFunction<DataSource, Function<BookingService, ResponseEntity<?>>, ResponseEntity<?>> readOn = (database, work) -> {
            Connection connection = DataSourceUtils.getConnection(database);
            try (Session session = sessions.withOptions().connection(connection).openSession()) {
                PostgresReservationStore store = new PostgresReservationStore(session, rooms);
                return work.apply(new BookingService(rooms, new CountingReservationStore(store, stats), NO_FRONT_DESK, NO_QUEUE));
            } finally {
                DataSourceUtils.releaseConnection(connection, database);
            }
        };
        /*
         * Reads from the requested database; a replica failure retries on the primary, reported in Hotel-Read-From.
         * Fix after P12: after a failure, reads skip the replica for REPLICA_REST instead of each waiting 1-3 s
         * for it to fail again; then one read probes it.
         */
        AtomicLong replicaRestsUntilMs = new AtomicLong();
        ReadWork reads = (wanted, work) -> {
            if (wanted == ReadFrom.REPLICA && System.currentTimeMillis() >= replicaRestsUntilMs.get()) {
                try {
                    return new ReadAnswer(readOn.apply(replica, work), ReadFrom.REPLICA);
                } catch (DataAccessException | PersistenceException error) {
                    if (!cameFromPostgres(error)) throw error;
                    replicaRestsUntilMs.set(System.currentTimeMillis() + REPLICA_REST.toMillis());
                    System.out.println("The replica did not answer ("
                        + NestedExceptionUtils.getMostSpecificCause(error).getMessage()
                        + "); reading from the primary for the next " + REPLICA_REST.toSeconds() + " s.");
                }
            }
            return new ReadAnswer(readOn.apply(primary, work), ReadFrom.PRIMARY);
        };

        /* Fix after P11: ADR-005 keeps idempotency keys 24 h; purge expired ones at start-up, then hourly (daemon). */
        ScheduledExecutorService cleanup = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "idempotency-key-cleanup");
            thread.setDaemon(true);
            return thread;
        });
        cleanup.scheduleAtFixedRate(() -> {
            try {
                Integer deleted = transactions.execute(status ->
                        PostgresIdempotencyStore.deleteExpired(db, PostgresIdempotencyStore.KEEP_KEYS));
                if (deleted != null && deleted > 0) {
                    System.out.println("Deleted " + deleted + " idempotency keys older than "
                            + PostgresIdempotencyStore.KEEP_KEYS.toHours() + " hours.");
                }
            } catch (RuntimeException failure) {
                /* Catch so one failed run does not cancel the schedule; retried in an hour. */
                System.out.println("Idempotency key cleanup failed: " + failure.getMessage());
            }
        }, 0, 1, TimeUnit.HOURS);

        return new HotelApi(rooms, saga, unitOfWork, reads, ownWrites, stats, cache, NO_QUEUE);
    }

    /** Password of the {@code hotel} user on all three databases; HOTEL_DB_PASSWORD, or {@code hotel} on a laptop. */
    static final String DB_PASSWORD = System.getenv().getOrDefault("HOTEL_DB_PASSWORD", "hotel");

    /** P12b: a PostgreSQL pool that connects on first use, not at start-up. */
    private static HikariDataSource pool(String name, String url) {
        HikariDataSource pool = new HikariDataSource();
        pool.setPoolName(name);
        pool.setJdbcUrl(url);
        pool.setUsername("hotel");
        pool.setPassword(DB_PASSWORD);
        pool.setMinimumIdle(0);
        return pool;
    }

    /**
     * P12c: single-connection pool owned by the relay or email service. Fails after 2 s while the database is
     * down so the loop sees it; broken connections are discarded, and ones idle over 0.5 s are validated first.
     */
    static HikariDataSource loopPool(String name, String url) {
        HikariDataSource pool = pool(name, url);
        pool.setMaximumPoolSize(1);
        pool.setConnectionTimeout(2000);
        return pool;
    }

    /**
     * P12c: broker connections fail fast: no client retries, 2 s connect and command limits. With autoReconnect
     * off and REJECT_COMMANDS, a command fails at once while disconnected instead of being queued by Lettuce;
     * RedisStreamBroker.reconnect opens a new connection.
     */
    static final Duration REDIS_COMMAND_TIMEOUT = Duration.ofSeconds(2);

    static ClientOptions failFastOptions() {
        return ClientOptions.builder()
            .autoReconnect(false)
            .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
            .socketOptions(SocketOptions.builder().connectTimeout(Duration.ofSeconds(2)).build())
            .build();
    }

    /**
     * P12c: the search cache connection (from application.properties) gets the same 2 s limits so bookings never
     * wait long on it. It keeps Lettuce's auto-reconnect: nothing resets this shared connection, so without it a
     * restarted cache would stay unreachable until the app restarts.
     */
    @Bean
    LettuceClientConfigurationBuilderCustomizer failFastCache() {
        return client -> client.commandTimeout(REDIS_COMMAND_TIMEOUT).clientOptions(ClientOptions.builder()
            .socketOptions(SocketOptions.builder().connectTimeout(Duration.ofSeconds(2)).build())
            .build());
    }

    /**
     * P12c Step 2: a dedicated fail-fast broker connection; an outage surfaces in the relay and email service
     * loops, which log it once and retry every second.
     */
    static LettuceConnectionFactory brokerConnection(int port) {
        LettuceClientConfiguration failFast = LettuceClientConfiguration.builder()
            .commandTimeout(REDIS_COMMAND_TIMEOUT)
            .clientOptions(failFastOptions())
            .build();
        LettuceConnectionFactory connections = new LettuceConnectionFactory(
            new RedisStandaloneConfiguration("localhost", port), failFast);
        /* Built outside Spring, so started manually; connects lazily, so the app starts while the broker is down. */
        connections.afterPropertiesSet();
        connections.start();
        return connections;
    }

    /**
     * P12c Step 2: simulated crash after the broker has the note, before the outbox marks it sent.
     * Runtime.halt stops the JVM like a real crash: no shutdown hooks, no unwinding.
     */
    static void crashBeforeMark(long noteId) {
        if ("1".equals(System.getenv("HOTEL_CRASH_BEFORE_MARK"))) {
            System.out.println("HOTEL_CRASH_BEFORE_MARK: note " + noteId + " is published and not marked sent - stopping now.");
            System.out.flush();
            Runtime.getRuntime().halt(1);
        }
    }

    /**
     * P12c Step 4: simulated crash after the card company charges, before the saga records it.
     * Runtime.halt stops the JVM like a real crash: no shutdown hooks, no unwinding.
     */
    static void crashAfterCharge(String chargeRequest) {
        if ("1".equals(System.getenv("HOTEL_CRASH_AFTER_CHARGE"))) {
            System.out.println("HOTEL_CRASH_AFTER_CHARGE: " + chargeRequest
                + " is charged and the run still says room_reserved - stopping now.");
            System.out.flush();
            Runtime.getRuntime().halt(1);
        }
    }

    /**
     * True for database failures (refused or broken connection, SQL error) rather than program bugs;
     * only those fall back to the primary.
     */
    private static boolean cameFromPostgres(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException) return true;
        }
        return false;
    }

    /**
     * P12c: the saga over in-memory store, keys, saga_runs, front desk and card company, for --demo and --race.
     * No transactions: each step runs directly.
     */
    private record InMemoryBooking(BookingSaga saga, BookingService service) {}

    private static InMemoryBooking inMemoryBooking(InMemoryReservationStore store, EmailNotificationSender email, int slowStepMs) {
        BookingService service = new BookingService(CATALOG.all(), store, new InMemoryFrontDesk(), email, slowStepMs);
        InMemoryIdempotencyStore keys = new InMemoryIdempotencyStore();
        InMemorySagaLog runs = new InMemorySagaLog();
        BookingSaga saga = new BookingSaga(work -> work.accept(new HotelWork(service, keys, runs)),
            new InMemoryCardCompany(InMemoryCardCompany.STARTING_BALANCES));
        return new InMemoryBooking(saga, service);
    }

    private static void runDemo() {
        InMemoryReservationStore store = new InMemoryReservationStore();
        EmailNotificationSender email = new EmailNotificationSender();
        InMemoryBooking booking = inMemoryBooking(store, email, 0);
        BookingSaga saga = booking.saga();
        BookingService service = booking.service();

        System.out.println("Free rooms 12-14 Nov: " + names(service.findFreeRooms(nov(12, 14))));
        System.out.println("Maya books R7 12-14 Nov: " + saga.book(MAYA, R7, nov(12, 14)));
        System.out.println("Omar books R7 13-15 Nov: " + saga.book(OMAR, R7, nov(13, 15)));
        System.out.println("Nora books R7 14-16 Nov: " + saga.book(NORA, R7, nov(14, 16)));
        System.out.println("Omar books R8 15-15 Nov: " + saga.book(OMAR, R8, nov(15, 15)));
        System.out.println("Free rooms 12-14 Nov: " + names(service.findFreeRooms(nov(12, 14))));
        System.out.println("Maya cancels R101: " + boolText(service.cancel("R101")));
        System.out.println("Free rooms 12-14 Nov: " + names(service.findFreeRooms(nov(12, 14))));
        System.out.println("Confirmation emails sent: " + email.sent());
    }

    private static void runRace() throws InterruptedException {
        InMemoryReservationStore store = new InMemoryReservationStore();
        /* 500 ms between check and save, so the race reproduces. */
        BookingSaga saga = inMemoryBooking(store, new EmailNotificationSender(), 500).saga();
        DateRange stay = nov(12, 14);
        SagaAnswer[] results = new SagaAnswer[2];

        System.out.println("Maya and Omar both book R7 for 12-14 Nov at the same moment...");
        Thread mayaRequest = new Thread(() -> results[0] = saga.book(MAYA, R7, stay));
        Thread omarRequest = new Thread(() -> results[1] = saga.book(OMAR, R7, stay));
        mayaRequest.start();
        Thread.sleep(100); /* second request starts slightly later, fixing the order */
        omarRequest.start();
        mayaRequest.join();
        omarRequest.join();

        System.out.println("Maya: " + results[0]);
        System.out.println("Omar: " + results[1]);
        int confirmed = store.countConfirmed(R7, stay);
        System.out.println("Confirmed reservations for R7 on 12-14 Nov: " + confirmed);
        System.out.println(confirmed > 1
                ? "Double booking! Both requests checked before either one saved."
                : "Only one guest has R7.");
    }

    private static DateRange nov(int checkIn, int checkOut) {
        return new DateRange(LocalDate.of(2026, 11, checkIn), LocalDate.of(2026, 11, checkOut));
    }

    private static String names(List<Room> rooms) {
        return rooms.stream().map(Room::number).collect(Collectors.joining(", "));
    }

    private static String boolText(boolean value) {
        return value ? "True" : "False";
    }
}
