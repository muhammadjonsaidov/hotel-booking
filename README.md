# Hotel Booking

A Java command-line hotel booking app organised as a modular monolith. It searches available rooms, accepts reservations, rejects overlapping stays, and cancels bookings while keeping their history.

## Run locally

Use JDK 25, the Java version used to verify this project. The Gradle wrapper is included; the first build needs internet access to download Gradle and test dependencies.

```sh
./gradlew test
docker compose up -d --wait     # PostgreSQL 18 (rooms and reservations), its read replica on 5433, and Redis 8 (search cache)
./gradlew bootRun               # the web app on http://localhost:5080 (contract: /openapi.yaml)
./gradlew run --args="--demo"   # the console demo
```

On Windows, use `gradlew.bat` instead of `./gradlew`.

The demo prints:

```text
Free rooms 12-14 Nov: R7, R8
Maya books R7 12-14 Nov: Accepted R101
Omar books R7 13-15 Nov: Unavailable
Nora books R7 14-16 Nov: Accepted R102
Omar books R8 15-15 Nov: InvalidDates
Free rooms 12-14 Nov: R8
Maya cancels R101: True
Free rooms 12-14 Nov: R7, R8
Confirmation emails sent: 2
```

## Booking behavior

- Stays include the check-in date and exclude the check-out date: 12–14 November occupies the nights of the 12th and 13th, so another guest can arrive on the 14th.
- Check-out must be after check-in; invalid dates return `InvalidDates`.
- An overlapping Confirmed reservation for the same room returns `Unavailable` when requests run sequentially.
- Accepted bookings return a reservation id, such as `Accepted R101`, and can be looked up by id in the store.
- Cancellation keeps the reservation as Cancelled and frees its nights.
- Notification failure keeps the booking saved and Accepted, with `notificationFailed` set to `true`.
- A booking can be retried safely over HTTP. The client sends an `Idempotency-Key` header, made once per booking and sent unchanged on every attempt. A repeat with the same key and body answers `201` with the reservation already made and books nothing; the same key with a different booking answers `422 IdempotencyKeyReused`. Without the header, POST /reservations behaves as before.
- `GET /reservations/{id}` is the guest's booking page: the reservation, Confirmed or Cancelled, or 404. It and a search that misses the cache read the replica, which may be a moment behind; for 5 seconds after a client books or cancels (the `hotel-wrote-at` cookie) its reads go to the primary, so a guest always sees her own change. Every read that reached a database says which one answered in `Hotel-Read-From`.

The web app keeps rooms and reservations in PostgreSQL, so bookings survive a restart. A second PostgreSQL, the replica on port 5433 (`HOTEL_REPLICA_PORT`), copies every change a moment later and answers the reads that may be a moment old; if it is stopped or stops answering (3 s), those reads fall back to the primary, and skip it for the next 5 seconds; bookings never need it. A search the replica answered within 5 seconds of a booking or cancel is not kept in the cache. Idempotency keys are deleted after 24 hours, at start-up and then every hour. `HOTEL_READ_YOUR_WRITES_SECONDS` changes the 5-second window. The data on both survives `docker compose down`; `docker compose down -v` deletes it and runs `db/init.sql` again on the next start; the console demo and race still use in-memory lists that are lost when the process exits. Email and SMS senders are simulated counters. In the web app the confirmation email goes onto a bounded in-memory queue (10 jobs, one background worker), so a booking answers in milliseconds even when the sender is slow; when the queue is full the email is refused and counted, and the booking still succeeds. `HOTEL_EMAIL_SECONDS=1` makes the sender as slow as a real mail server; `HOTEL_QUEUE_CAPACITY` and `HOTEL_WORKERS` size the queue. `GET /stats` publishes `notificationsAccepted`, `notificationsRejected`, `notificationsCompleted` and `notificationsQueued`, and stopping the app (Ctrl+C or SIGTERM) drains the queue first. `java tools/Burst.java` sends thirty bookings to watch it. The payment simulation returns `PAID` for positive amounts and `DECLINED` for zero or negative amounts; booking does not call it yet.

## Demonstrate the booking race

```sh
./gradlew run --args="--race"
```

The console race pauses between checking availability and saving, so Maya and Omar both see R7 as free. The in-memory store checks again and saves under one lock, so only one of them gets it:

```text
Maya and Omar both book R7 for 12-14 Nov at the same moment...
Maya: Accepted R101
Omar: Unavailable
Confirmed reservations for R7 on 12-14 Nov: 1
Only one guest has R7.
```

The web app is protected by PostgreSQL itself, so the rule also holds across several instances. The exclusion constraint `reservations_no_overlap` in `db/init.sql` refuses a second Confirmed reservation for the same room and night, whatever code sends it. Reproduce the race over HTTP with two instances:

```sh
./gradlew bootJar                                                                  # build once
HOTEL_SLOW_STEP=1 java -jar build/libs/hotel-booking-1.0-SNAPSHOT.jar                   # terminal 1: pauses 1 s between check and save
HOTEL_SLOW_STEP=1 HOTEL_PORT=5081 java -jar build/libs/hotel-booking-1.0-SNAPSHOT.jar   # terminal 2: a second instance, same database
java tools/RaceHttp.java http://localhost:5081                                     # terminal 3: one 201 Created and one 409 Conflict
```

The pre-check still answers the ordinary case; the constraint's refusal is mapped to the same `409 Unavailable`. [docs/interleaving.md](docs/interleaving.md) has the statement-by-statement trace and the four repairs that were compared.

## Module structure

The app is one program with four business modules. Each has a public contract and an `internal` package for implementations.

| Module | Public contract | Internal implementation |
| --- | --- | --- |
| Rooms | `Room`, `RoomCatalog` | `InMemoryRoomCatalog` |
| Reservations | Booking service, result, domain types, `ReservationStore`, `IdempotencyStore` and `KeyClaim` | In-memory and PostgreSQL reservation and idempotency-key stores |
| Payments | `PaymentService`, `PaymentStatus` | `SimulatedPaymentService` |
| Notifications | `Confirmation`, `NotificationSender`, `CountingNotificationSender`, `NotificationCounts` | Email and SMS senders, the bounded `QueuedNotificationSender` |

`Main` creates the concrete implementations and connects them. Reservations uses the other modules’ public contracts. Notifications receives its own five-field `Confirmation` message: reservation id, guest email, room number, check-in and check-out.

```text
src/main/java/hotelbooking/
├── Main.java
├── rooms/
│   └── internal/
├── reservations/
│   └── internal/
├── payments/
│   └── internal/
└── notifications/
    └── internal/
```

## Verification

`./gradlew test` runs 31 checks:

- `BookingServiceTests`: five tests for acceptance, overlap refusal, adjacent stays, invalid dates and cancellation.
- `BookingNotificationTests`: three tests for confirmation ids, failure handling and SMS.
- `ArchitectureTests`: three ArchUnit rules enforcing module dependencies.
- `ApiTests`: twenty tests. Six go through MockMvc with the in-memory store and a map-backed cache: search, booking and conflict, invalid dates, cancel twice, a cache hit, and invalidation after a booking and a cancel. Two cover concurrency: two bookings at the same moment leave one reservation, and the store refuses an overlapping save even without the pre-check. Three cover the notification queue: handing over a slow email is immediate, a burst larger than the bound is refused and counted, and a drained shutdown finishes everything it accepted. Four cover safe retries: the same key twice makes one booking and returns the same id, the same key on a different request answers 422, two different keys make two bookings, and the retry helper stops at its deadline. Four cover the read replica, with a test app whose replica can be made to fall behind: a booking can be read back, a guest sees her own booking while the replica is behind, someone who has not written reads the replica, her reads go back to the replica when the 5-second window ends, and a search the replica answered just after a booking is not kept in the cache.

The architecture rules prevent Reservations from depending on other modules’ internals, prevent Rooms from depending on other modules, and prevent Payments and Notifications from depending on Reservations. Test code is excluded from those dependency checks.

The boundary checker was verified by temporarily making `BookingService` reference the internal email sender: the expected architecture rule failed while the eight behavior tests passed. The forbidden reference was removed, restoring all 11 passing checks.

The HTML test report is available at `build/reports/tests/test/index.html` after a test run.

## Design documents

- [Requirements](docs/requirements.md): booking rules and verification examples.
- [Design notes](docs/design-notes.md): method responsibilities, booking traces, refactoring results and module verification.
- [Quality scenarios](docs/quality-scenarios.md): stakeholders and measurable quality targets; planned targets are distinguished from existing checks.
- [Business contexts](docs/contexts.md): hotel vocabulary, rule ownership and boundary contracts.
- [Architecture decision](docs/adr-001-modular-monolith.md): why the app uses a modular monolith and when to reconsider that choice.
- [Cache decision](docs/adr-002-cache-availability.md): why only the free-room search is cached in Redis, and why booking never reads the cache.
- [Concurrency decision](docs/adr-003-booking-concurrency.md) and [interleaving](docs/interleaving.md): why the booking rule is enforced by a PostgreSQL exclusion constraint, and what the rejected repairs cost.
- [Notification decision](docs/adr-004-notification-concurrency.md) and [queue trace](docs/queue-trace.md): why confirmation emails go through a bounded queue, the measurements before and after, and what a killed process still loses.
- [Idempotency decision](docs/adr-005-idempotent-booking.md): why a booking carries an `Idempotency-Key` claimed in the booking's own transaction, what a repeat and a reused key are answered, what the keys cost (24 hours, a cleanup job), and how clients retry (`Retry`: backoff, full jitter, a deadline).
- [Read replica decision](docs/adr-006-read-replica.md) and [replica lag](docs/replica-lag.md): which reads go to the replica and which to the primary, the 5-second read-your-writes window and the lag behind it, the stale search the cache can keep for 30 seconds, and what stopping the replica did with and without synchronous commit.
- [API contract](docs/openapi.yaml), [capacity estimate](docs/capacity.md), [API check](docs/api-check.md) and [cache experiment](docs/cache-experiment.md): the HTTP API, its expected load, its verified answers against PostgreSQL, and the search measured with and without the cache (`java tools/Measure.java` while the app runs).
- [Diagrams](docs/diagrams.drawio): open in draw.io; the Context map and Modules pages show business ownership and module dependencies.

## Development progression

1. Built the in-memory booking model, documented requirements and demonstrated the check-then-save race.
2. Added behavior tests, extracted storage and notification interfaces, and introduced failure reporting and SMS support.
3. Defined four business contexts, a shared vocabulary, quality scenarios, rule ownership and boundary contracts.
4. Moved the code into four modules, introduced the room catalog and Confirmation message, added simulated payments, and enforced dependencies with architecture tests.
5. Put the app behind a Spring Boot HTTP API with an OpenAPI contract and API tests, and moved rooms and reservations into PostgreSQL.
6. Measured the search, cached it in Redis with a 30-second TTL and version-based invalidation, and recorded the cache decision in ADR-002.
7. Reproduced the double booking across two instances, compared four repairs with measurements, enforced the booking rule with a PostgreSQL exclusion constraint, and recorded the decision in ADR-003.
8. Took the confirmation email out of the booking request onto a bounded queue with a background worker, counted what it accepts, refuses and completes, drained it on shutdown, and recorded the decision and its accepted losses in ADR-004.
9. Made a booking safe to retry: an `Idempotency-Key` claimed in the same transaction as the booking, the first answer returned to a repeat, 422 for a key reused on a different request, a retry helper with backoff, full jitter and a deadline, and the decision recorded in ADR-005.
10. Added a streaming read replica, measured how far behind it runs, sent the booking page and cache-missing searches to it with a cookie that keeps a guest's own reads on the primary for 5 seconds, stopped it with and without synchronous commit, and recorded the decision in ADR-006.
