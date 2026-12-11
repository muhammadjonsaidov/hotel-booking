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

// ./gradlew bootRun             -> the API on http://localhost:5080, with PostgreSQL (first: docker compose up -d for PostgreSQL and Redis)
//                                  HOTEL_PORT=5081 starts a second instance; HOTEL_SLOW_STEP=1 pauses each booking 1 s between check and save
//                                  HOTEL_EMAIL_SECONDS=1 makes each confirmation email take 1 s, like a real mail server
//                                  HOTEL_BROKER_PORT moves the message broker off 6380 (P12c)
//                                  HOTEL_CRASH_AFTER_CHARGE=1 stops the app after the card company takes a deposit, before the saga writes it down (P12c Step 4)
//                                  HOTEL_CRASH_BEFORE_MARK=1 stops the app after the relay publishes a note, before it marks it sent (P12c Step 2)
//                                  HOTEL_REPLICA_PORT moves the replica off 5433 (P12)
//                                  HOTEL_PAYMENTS_PORT moves the card company's database off 5434 (P12b, P12c)
// ./gradlew run --args="--demo" -> the P06 demo, with the data in lists
// ./gradlew run --args="--race" -> two guests book the same room at the same moment
// java -jar build/libs/hotel-booking-1.0-SNAPSHOT.jar --commit-cost -> P12b Step 4: what two-phase commit costs

// Spring Boot starts the web server and connects to PostgreSQL (application.properties);
// hotelApi below is the wiring that hands it the endpoints.
@SpringBootConfiguration
@EnableAutoConfiguration
public class Main {
    // How long reads skip a replica that has just failed to answer (fix after P12).
    private static final Duration REPLICA_REST = Duration.ofSeconds(5);

    private static final Room R7 = new Room("R7", "Standard");
    private static final Room R8 = new Room("R8", "Deluxe");
    private static final Guest MAYA = new Guest("Maya", "maya@example.com");
    private static final Guest OMAR = new Guest("Omar", "omar@example.com");
    private static final Guest NORA = new Guest("Nora", "nora@example.com");

    // The wiring chooses the internal implementations and connects their public contracts.
    private static final RoomCatalog CATALOG = new InMemoryRoomCatalog(List.of(R7, R8));

    // P12c: a read books nothing, so it never asks the front desk whether a room can be held; one that
    // tried would be a bug.
    private static final FrontDesk NO_FRONT_DESK = room -> {
        throw new IllegalStateException("A read asked the front desk about " + room.number() + ".");
    };

    // P12c Step 2: the queue in memory is gone, so GET /stats has no queue to count: its four
    // notification counters stay 0. And a read books nothing, so it never owes an email; one that
    // tried would be a bug.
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

    // The wiring for the web app: rooms and reservations live in PostgreSQL.
    @Bean
    HotelApi hotelApi(EntityManager db, TransactionTemplate transactions, StringRedisTemplate redis,
                      DataSource primary, EntityManagerFactory tables) {
        List<Room> rooms = new PostgresRoomCatalog(db).all();
        // P10: the mail server is slow, and the booking does not wait for it. HOTEL_EMAIL_SECONDS
        // makes the sender as slow as a real one. P12c Step 2: the email service below calls it, long
        // after the booking's commit; P10's queue in memory - and its drain on shutdown, which helped
        // only a polite stop - are gone (docs/measurements/outbox-trace.md, Step 1).
        EmailNotificationSender email = new EmailNotificationSender(
                Double.parseDouble(System.getenv().getOrDefault("HOTEL_EMAIL_SECONDS", "0")));
        Stats stats = new Stats();
        try (RedisConnection connection = redis.getRequiredConnectionFactory().getConnection()) {
            connection.ping(); // stop here if Redis is not running
        }
        AvailabilityCache cache = new AvailabilityCache(new AvailabilityCache.RedisKeyValueStore(redis));
        // P09 Step 1 widens the gap between the check and the save, so the race happens on every run.
        int slowStepMs = (int) (Double.parseDouble(System.getenv().getOrDefault("HOTEL_SLOW_STEP", "0")) * 1000);
        String hotelUrl = "jdbc:postgresql://localhost:" + System.getenv().getOrDefault("HOTEL_DB_PORT", "5432") + "/hotel";
        // P12c Step 3: the card company's database. A stopped one must answer at once, so a booking is
        // refused in two seconds rather than hanging. The pool tests a connection that has sat unused for
        // more than half a second before handing it out, so a card company that was stopped and started
        // again is simply connected to afresh. P12b's two-phase commit coordinator, its decisions table and
        // its own pools are gone: the card company does not speak PREPARE TRANSACTION.
        HikariDataSource payments = pool("payments", "jdbc:postgresql://localhost:"
            + System.getenv().getOrDefault("HOTEL_PAYMENTS_PORT", "5434") + "/payments");
        payments.setConnectionTimeout(2000);
        PostgresCardCompany card = new PostgresCardCompany(payments);

        // P12c Step 2: the relay and the email service, each on its own connections - one to the hotel
        // database, one to the broker - so neither ever waits for a connection a request is holding.
        int brokerPort = Integer.parseInt(System.getenv().getOrDefault("HOTEL_BROKER_PORT", "6380"));
        OutboxRelay relay = new OutboxRelay(loopPool("relay", hotelUrl),
            new RedisStreamBroker(brokerConnection(brokerPort)), Main::crashBeforeMark);
        EmailService emailService = new EmailService(loopPool("email-service", hotelUrl),
            new RedisStreamBroker(brokerConnection(brokerPort)), email);
        relay.start();
        emailService.start();
        // A polite stop ends both loops between passes. A crash needs nothing: whatever was owed is
        // still in the outbox, or pending with the broker.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            relay.stop();
            emailService.stop();
        }, "outbox-stop"));

        // P12c: one step of the saga is one hotel transaction - the reservations, the keys and saga_runs on
        // one EntityManager. It commits when work returns; an exception rolls everything back. The
        // confirmation is a row in the outbox, written on the same session in the confirm step (Step 2).
        BookingSaga.Hotel hotel = work -> transactions.executeWithoutResult(transaction -> {
            PostgresReservationStore store = new PostgresReservationStore(db, rooms);
            BookingService service = new BookingService(rooms, new CountingReservationStore(store, stats),
                new PostgresFrontDesk(db), new OutboxNotificationSender(db), slowStepMs);
            work.accept(new HotelWork(service, new PostgresIdempotencyStore(db), new PostgresSagaLog(db)));
            store.saveChanges();
        });
        // P12c: the search cache must not decide a booking. A cache that cannot be reached is said once per
        // step and skipped: the answer it could not clear expires by itself within 30 seconds. Only the
        // cache client's own failures are caught - Spring Data Redis reports them as these three.
        Runnable roomsChanged = () -> {
            try {
                cache.invalidate();
            } catch (RedisConnectionFailureException | QueryTimeoutException | RedisSystemException cacheFailure) {
                System.out.println("Search cache: not cleared - a search can be up to 30 seconds old.");
            }
        };
        BookingSaga saga = new BookingSaga(hotel, card, Main::crashAfterCharge, roomsChanged);
        // P12c Step 4: before the app takes a single request, every booking a crash left halfway is carried
        // on from what saga_runs says - the same code a request runs, so a resumed charge is the same
        // charge. Spring Boot opens the port only once every bean is made, this one included.
        for (BookingSaga.Resumed run : saga.resumeUnfinished()) {
            System.out.println("Recovery: " + run.reservationId() + " was " + run.found().text() + ", now " + run.ended().text() + ".");
        }

        // A cancel or a special-request edit: one request, a fresh store in its own transaction, counted for
        // GET /stats; save what changed at the end, and commit a 2xx answer. P12c Step 5: and a 409 EditClash,
        // whose clashes row is the whole point of the answer - every other refusal wrote nothing to keep.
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

        // P12: the same tables on the replica (HOTEL_REPLICA_PORT only if 5433 is taken). A pool made
        // here rather than a second DataSource @Bean, because Spring Boot sets up the primary's only
        // while no other DataSource bean exists. It connects on the first read, not now, so the app
        // starts even while the replica is down.
        HikariDataSource replica = new HikariDataSource();
        replica.setPoolName("replica");
        replica.setJdbcUrl("jdbc:postgresql://localhost:" + System.getenv().getOrDefault("HOTEL_REPLICA_PORT", "5433") + "/hotel");
        replica.setUsername("hotel");
        replica.setPassword("hotel");
        // A stopped replica must cost a reader one second before the primary answers, not the
        // thirty a pool waits by default. And the pool keeps no spare connections: one that must
        // keep a minimum goes on reconnecting in the background while the replica is down, waiting
        // longer after each failure, and can still be waiting when the replica is back.
        replica.setConnectionTimeout(1000);
        replica.setMinimumIdle(0);
        // Fix after P12: a replica that takes the connection and then never answers (frozen, or behind
        // a network that drops packets silently) must not hold a reader - and the request thread the
        // bookings also need - for ever. After 3 s without a byte the read fails and is asked again
        // on the primary. The searches and booking pages it runs take milliseconds.
        replica.addDataSourceProperty("socketTimeout", "3");

        // P12: how long a guest's own reads stay on the primary after she writes. It must be far longer
        // than the lag measured in Step 2; HOTEL_READ_YOUR_WRITES_SECONDS changes it.
        ReadYourWrites ownWrites = new ReadYourWrites(Clock.systemUTC(),
                Duration.ofSeconds(Integer.parseInt(System.getenv().getOrDefault("HOTEL_READ_YOUR_WRITES_SECONDS", "5"))));

        // P12: one read, on one database: a connection from its pool, and a Hibernate session on that
        // connection that knows the same tables. No transaction and nothing to save: a read changes
        // nothing.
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
        // The database the API asked for. If the replica fails to answer - stopped, restarting,
        // refusing connections - the read is asked again on the primary, which always has the answer,
        // and Hotel-Read-From says so.
        // Fix after P12: once the replica has failed, the next reads go straight to the primary for
        // REPLICA_REST rather than each waiting for the replica to fail again (a second each while
        // it is stopped, three while it is frozen). Then one read tries the replica again.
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

        // Fix after P11: ADR-005 keeps idempotency keys 24 hours, so something must delete them, or
        // the table only grows. Once at start-up, then every hour, on a daemon thread.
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
                // Never let one failed run end the schedule: try again in an hour.
                System.out.println("Idempotency key cleanup failed: " + failure.getMessage());
            }
        }, 0, 1, TimeUnit.HOURS);

        return new HotelApi(rooms, saga, unitOfWork, reads, ownWrites, stats, cache, NO_QUEUE);
    }

    // P12b: a pool on one PostgreSQL database that connects on first use, not at start-up.
    private static HikariDataSource pool(String name, String url) {
        HikariDataSource pool = new HikariDataSource();
        pool.setPoolName(name);
        pool.setJdbcUrl(url);
        pool.setUsername("hotel");
        pool.setPassword("hotel");
        pool.setMinimumIdle(0);
        return pool;
    }

    // P12c: the relay's or the email service's own pool - one hotel connection that nothing else uses.
    // While the database is down the pool gives up after two seconds, so the loop hears of it. A
    // connection that broke when the database restarted is thrown away when it fails, and one that sat
    // unused for more than half a second is tested before it is handed out.
    static HikariDataSource loopPool(String name, String url) {
        HikariDataSource pool = pool(name, url);
        pool.setMaximumPoolSize(1);
        pool.setConnectionTimeout(2000);
        return pool;
    }

    // P12c: how the broker's connections fail fast. No retries inside the Redis client, and two-second
    // limits to connect and to answer a command. Left to itself Lettuce reconnects on its own and keeps
    // commands in a queue while it is disconnected; with autoReconnect off and REJECT_COMMANDS, a
    // command sent then fails at once instead - and RedisStreamBroker.reconnect opens a new connection.
    static final Duration REDIS_COMMAND_TIMEOUT = Duration.ofSeconds(2);

    static ClientOptions failFastOptions() {
        return ClientOptions.builder()
            .autoReconnect(false)
            .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
            .socketOptions(SocketOptions.builder().connectTimeout(Duration.ofSeconds(2)).build())
            .build();
    }

    // P12c: the search cache's connection - the one Spring Boot makes from application.properties -
    // answers within the same two seconds, so a booking never waits long for the search cache. Unlike
    // the broker it keeps Lettuce's own reconnecting: nothing resets the cache's shared connection, so
    // with autoReconnect off a cache restarted once would stay unreachable until the app restarted.
    @Bean
    LettuceClientConfigurationBuilderCustomizer failFastCache() {
        return client -> client.commandTimeout(REDIS_COMMAND_TIMEOUT).clientOptions(ClientOptions.builder()
            .socketOptions(SocketOptions.builder().connectTimeout(Duration.ofSeconds(2)).build())
            .build());
    }

    // P12c Step 2: a connection to the broker of its own, which fails fast: a broker that is down shows
    // up in the relay's and the email service's own loops, which say so once and try every second.
    static LettuceConnectionFactory brokerConnection(int port) {
        LettuceClientConfiguration failFast = LettuceClientConfiguration.builder()
            .commandTimeout(REDIS_COMMAND_TIMEOUT)
            .clientOptions(failFastOptions())
            .build();
        LettuceConnectionFactory connections = new LettuceConnectionFactory(
            new RedisStandaloneConfiguration("localhost", port), failFast);
        // Made by hand rather than by Spring, so it is started by hand. It connects on the first
        // command, not now, so the app starts even while the broker is down.
        connections.afterPropertiesSet();
        connections.start();
        return connections;
    }

    // P12c Step 2: the relay dies after the broker has the note and before the outbox says so.
    // Runtime.halt stops the JVM at once, the way a crash does: no shutdown hook runs, nothing unwinds,
    // nothing is sent.
    static void crashBeforeMark(long noteId) {
        if ("1".equals(System.getenv("HOTEL_CRASH_BEFORE_MARK"))) {
            System.out.println("HOTEL_CRASH_BEFORE_MARK: note " + noteId + " is published and not marked sent - stopping now.");
            System.out.flush();
            Runtime.getRuntime().halt(1);
        }
    }

    // P12c Step 4: the card company has taken the money, and the saga has not written it down yet.
    // Runtime.halt stops the JVM at once, the way a crash does: no shutdown hook runs, nothing unwinds.
    static void crashAfterCharge(String chargeRequest) {
        if ("1".equals(System.getenv("HOTEL_CRASH_AFTER_CHARGE"))) {
            System.out.println("HOTEL_CRASH_AFTER_CHARGE: " + chargeRequest
                + " is charged and the run still says room_reserved - stopping now.");
            System.out.flush();
            Runtime.getRuntime().halt(1);
        }
    }

    // True when a failure was the database's (a refused or broken connection, an error it answered),
    // rather than a bug in this program: only those are worth asking the primary about instead.
    private static boolean cameFromPostgres(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException) return true;
        }
        return false;
    }

    // P12c: the saga on a hotel kept in memory - store, keys, saga_runs, front desk and card company - for
    // the demo and the race. A list has no transaction: each step simply runs.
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
        // Each request now spends half a second between checking and saving.
        BookingSaga saga = inMemoryBooking(store, new EmailNotificationSender(), 500).saga();
        DateRange stay = nov(12, 14);
        SagaAnswer[] results = new SagaAnswer[2];

        System.out.println("Maya and Omar both book R7 for 12-14 Nov at the same moment...");
        Thread mayaRequest = new Thread(() -> results[0] = saga.book(MAYA, R7, stay));
        Thread omarRequest = new Thread(() -> results[1] = saga.book(OMAR, R7, stay));
        mayaRequest.start();
        Thread.sleep(100); // Omar clicks a moment after Maya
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
