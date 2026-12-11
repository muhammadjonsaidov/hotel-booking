# Hotel Booking

A small hotel booking system, built step by step to show how a real backend stays correct as it grows: from an in-memory console program to a Spring Boot HTTP API on PostgreSQL, with a Redis cache, confirmation emails kept in an outbox and carried by a message broker, safe retries, a read replica, and a deposit kept in a second database.

Guests search for free rooms, book a stay (paying a deposit), read their booking and cancel it. Underneath, the app guarantees that a room is never sold twice, even with several app instances running at once, and that a booking and its deposit are saved together or not at all, even if the app crashes halfway.

**Contents:** [Quick start](#quick-start) · [What the app does](#what-the-app-does) · [HTTP API](#http-api) · [Architecture](#architecture) · [Guarantees and how they are kept](#guarantees-and-how-they-are-kept) · [Configuration](#configuration) · [Demos and tools](#demos-and-tools) · [Tests](#tests) · [Documentation](#documentation) · [How the project grew](#how-the-project-grew)

## Quick start

You need **JDK 25** and **Docker**. The Gradle wrapper is included; the first build downloads Gradle and the dependencies.

```sh
./gradlew test                    # 38 checks, no Docker needed
docker compose up -d --wait       # PostgreSQL, its read replica, the payments database, the Redis cache and the message broker
./gradlew bootRun                 # the web app on http://localhost:5080
```

Then try it:

```sh
curl "localhost:5080/rooms/availability?checkIn=2026-11-12&checkOut=2026-11-14"
curl -i -X POST localhost:5080/reservations -H 'Content-Type: application/json' \
     -H 'Idempotency-Key: my-first-booking' --data @docs/requests/maya-r7.json
curl -i localhost:5080/reservations/R101
```

On Windows, use `gradlew.bat` instead of `./gradlew`.

**Stopping and resetting.** `docker compose down` stops the databases and keeps their data. `docker compose down -v` deletes it too, so `db/init.sql` runs again on the next start.

## What the app does

The hotel has two rooms, R7 (Standard) and R8 (Deluxe). These rules hold everywhere:

- **A stay includes check-in and excludes check-out.** 12–14 November occupies the nights of the 12th and 13th, so another guest can arrive on the 14th.
- **Check-out must be after check-in.** Anything else is `InvalidDates`.
- **A room can have only one Confirmed reservation per night.** An overlapping booking is `Unavailable`.
- **A booking gets an id** such as `R101`, and the guest can read it back.
- **Cancelling keeps the history.** The reservation becomes Cancelled and its nights are free again.
- **A failed confirmation never undoes a booking.** The booking stays saved and Accepted, with `notificationFailed: true`.
- **A booking can be retried safely.** Send the same `Idempotency-Key` on every attempt and at most one booking is made, and one deposit taken.
- **Every booking takes a deposit of 120 EUR a night** from the guest's account in the payments database. A guest who cannot pay is refused with `DepositDeclined` and nothing is booked. The deposit is not given back on a cancel.

The test guests' accounts (`db/payments.sql`): Maya, Omar and Nora have 500 EUR, Ali 100 - enough for one two-night stay, or none.

## HTTP API

The full contract is [docs/openapi.yaml](docs/openapi.yaml), which the running app also serves at `/openapi.yaml`. Every error is a problem details object with `title`, `status` and `detail`. Clients should compare the `title`.

| Request | Purpose | Answers |
| --- | --- | --- |
| `GET /rooms/availability?checkIn=&checkOut=[&limit=&after=]` | Free rooms for a stay, in pages | `200`, `400 InvalidDates / InvalidRequest` |
| `POST /reservations` | Book a stay and take its deposit. Optional `Idempotency-Key` header | `201`, `400`, `402 DepositDeclined`, `409 Unavailable`, `422 IdempotencyKeyReused`, `503 NotBooked` |
| `GET /reservations/{id}` | The guest's booking page: Confirmed or Cancelled | `200`, `404 NotFound` |
| `DELETE /reservations/{id}` | Cancel a Confirmed reservation | `204`, `404 NotFound` |
| `GET /stats` | Counters: searches, database queries, cache hits and misses (the four email-queue counters stay 0 since P12c) | `200` |

Two headers explain where an answer came from:

- **`Hotel-Read-From: replica | primary`** says which database answered a read.
- **`Set-Cookie: hotel-wrote-at=…`** is sent after a booking or cancel. While that cookie is younger than 5 seconds, that client's reads go to the primary.

## Architecture

### One program, four modules

The app is a **modular monolith** ([ADR-001](docs/adr/adr-001-modular-monolith.md)): one deployable program whose code is split into business modules. Each module has a public contract, and its implementations live in an `internal` package. ArchUnit tests enforce the boundaries.

| Module | Public contract | Internal implementation |
| --- | --- | --- |
| Rooms | `Room`, `RoomCatalog` | `InMemoryRoomCatalog` |
| Reservations | `BookingService`, booking result and domain types, `ReservationStore`, `IdempotencyStore`, `KeyClaim` | In-memory and PostgreSQL stores for reservations and idempotency keys |
| Payments | `PaymentService` (`takeDeposit`), `PaymentStatus` (`PAID`, `DECLINED`, `UNAVAILABLE`) | `InMemoryPaymentService` (tests, demo, race) and `PostgresPaymentService` (the payments database) |
| Notifications | `Confirmation`, `NotificationSender`, `CountingNotificationSender`, `NotificationCounts` | `OutboxNotificationSender` (the note, in the booking's transaction), `OutboxRelay`, `RedisStreamBroker`, `EmailService`; simulated email and SMS senders; P10's `QueuedNotificationSender` (tests only) |

```text
src/main/java/hotelbooking/
├── Main.java          wires the modules, databases and cache together
├── CommitCost.java    the --commit-cost measurement
├── api/               HTTP layer: HotelApi, AvailabilityCache, ReadYourWrites, Retry,
│                      TwoPhaseCommit (the coordinator)
├── rooms/
│   └── internal/
├── reservations/
│   └── internal/
├── payments/
│   └── internal/
└── notifications/
    └── internal/
```

Reservations uses only the other modules' public contracts. Notifications receives its own five-field `Confirmation` message: reservation id, guest email, room number, check-in and check-out.

### Where the data lives

| Component | Port | Holds | If it is lost |
| --- | --- | --- | --- |
| PostgreSQL primary (`db`) | 5432 | Rooms, reservations, idempotency keys, the coordinator's `decisions`, the `outbox` of emails owed and the `emails` already handled: the source of truth for bookings | Bookings are lost. It must survive. |
| PostgreSQL payments (`payments`) | 5434 | The guests' `accounts` and the deposits taken (`payments`); commits on its own | Deposits are lost, and no booking can be made (503). It must survive. |
| PostgreSQL replica (`replica`) | 5433 | A streaming copy of the primary, read-only and a moment behind | Reads fall back to the primary. Bookings never need it. |
| Redis (`cache`) | 6379 | Copies of search answers, for 30 seconds | Searches go to the database. Nothing is lost. |
| Redis (`broker`) | 6380 | The stream `notes`: each outbox note the relay published, and which the email service has acknowledged; written to disk before it answers (`appendfsync always`) | Nothing owed is lost while the outbox has it, but notes not yet emailed would have to be published again. It should survive. |

The console demo and race use in-memory lists that are gone when the process exits. The email and SMS senders are simulated counters.

## Guarantees and how they are kept

| Guarantee | How | Decision |
| --- | --- | --- |
| **A room is never sold twice**, even across app instances | The exclusion constraint `reservations_no_overlap` in `db/init.sql` refuses a second Confirmed reservation for the same room and night, whatever code sends it. The app's own pre-check answers the ordinary case, and the constraint's refusal also becomes `409 Unavailable`. | [ADR-003](docs/adr/adr-003-booking-concurrency.md) |
| **Searches are fast and a moment old at most** | Cache-aside in Redis with a 30 s TTL. Every booking and cancel raises a version that is part of the cache key, so older copies become unreachable. Booking itself never reads the cache. | [ADR-002](docs/adr/adr-002-cache-availability.md) |
| **Every committed booking is emailed, once, and a slow mail server never slows it** | The confirmation is a row in the `outbox`, written in the booking's own transaction: both commit or neither does, so a booking that was undone emails nobody and a crash loses no email. A relay in the app publishes each unsent note to the broker, then marks it sent; killed in between, it publishes the note again. The email service records every note id it has handled (`emails`) and acknowledges the broker only after that commit, so a note handed over twice is emailed once. A broker that is down delays emails, never bookings. | [ADR-004](docs/adr/adr-004-notification-concurrency.md), [outbox trace](docs/measurements/outbox-trace.md) |
| **A retried booking books once** | The `Idempotency-Key` is claimed in the same transaction as the booking. A repeat with the same body answers `201` with the reservation already made; the same key on a different booking answers `422`. Keys are kept 24 hours and cleaned up hourly. `Retry` gives clients backoff, full jitter and a deadline. | [ADR-005](docs/adr/adr-005-idempotent-booking.md) |
| **Reads scale without hiding a guest's own change** | The booking page and cache-missing searches read the replica. For 5 seconds after a client writes, its reads go to the primary. A search the replica answers within 5 seconds of any write is not cached. A replica that refuses connections (1 s) or stops answering (3 s) is skipped for 5 seconds. | [ADR-006](docs/adr/adr-006-read-replica.md) |
| **A booking and its deposit happen together or not at all**, even through a crash | Two-phase commit, with the app as coordinator: `PREPARE TRANSACTION` on both databases, the decision written to `decisions`, then `COMMIT PREPARED` on both. A no from either side aborts both (503). Nothing is undone after the decision. A coordinator that dies between the phases leaves both prepared and their rows locked until somebody finishes them from `decisions` - watch `pg_prepared_xacts` on both databases. | [ADR-007](docs/adr/adr-007-two-phase-commit.md) |

## Configuration

Every setting is an environment variable with a sensible default.

| Variable | Default | Effect |
| --- | --- | --- |
| `HOTEL_PORT` | `5080` | The web app's port |
| `HOTEL_DB_PORT` | `5432` | PostgreSQL primary |
| `HOTEL_REPLICA_PORT` | `5433` | PostgreSQL replica |
| `HOTEL_PAYMENTS_PORT` | `5434` | PostgreSQL payments database |
| `HOTEL_REDIS_PORT` | `6379` | Redis cache |
| `HOTEL_BROKER_PORT` | `6380` | Redis message broker |
| `HOTEL_READ_YOUR_WRITES_SECONDS` | `5` | How long a client's reads stay on the primary after it writes |
| `HOTEL_EMAIL_SECONDS` | `0` | Simulated time to send one email. `1` behaves like a real mail server. |
| `HOTEL_SLOW_STEP` | `0` | Seconds to pause between checking and saving a booking, to expose races |
| `HOTEL_CRASH_BETWEEN_PHASES` | unset | `1` halts the app right after a booking's commit decision is written, leaving both databases prepared (for practising recovery) |
| `HOTEL_CRASH_BEFORE_MARK` | unset | `1` halts the app right after the relay publishes a note and before it marks it sent, so the note goes out twice |

## Demos and tools

### Console demo

```sh
./gradlew run --args="--demo"
```

It prints:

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

### The booking race

In the console, the race pauses between checking availability and saving, so Maya and Omar both see R7 as free. The in-memory store checks again and saves under one lock, so only one of them gets it:

```sh
./gradlew run --args="--race"
```

```text
Maya and Omar both book R7 for 12-14 Nov at the same moment...
Maya: Accepted R101
Omar: Unavailable
Confirmed reservations for R7 on 12-14 Nov: 1
Only one guest has R7.
```

Over HTTP, the same race with two app instances on one database shows PostgreSQL holding the rule:

```sh
./gradlew bootJar                                                                        # build once
HOTEL_SLOW_STEP=1 java -jar build/libs/hotel-booking-1.0-SNAPSHOT.jar                    # terminal 1
HOTEL_SLOW_STEP=1 HOTEL_PORT=5081 java -jar build/libs/hotel-booking-1.0-SNAPSHOT.jar    # terminal 2
java tools/RaceHttp.java http://localhost:5081                                           # terminal 3: one 201, one 409
```

[docs/measurements/interleaving.md](docs/measurements/interleaving.md) traces it statement by statement.

### Load tools (run while the app is up)

| Command | What it shows |
| --- | --- |
| `java tools/Measure.java [checkIn checkOut]` | 1,000 searches in a row: their timing, and the database queries and cache hits from `/stats` |
| `java tools/Burst.java` | 30 bookings as fast as possible, then the `/stats` counters (the email-queue ones stay 0 since P12c) |
| `java tools/RaceHttp.java [url]` | Two simultaneous bookings for the same room and nights |
| `java -jar build/libs/hotel-booking-1.0-SNAPSHOT.jar --commit-cost` | The same booking-and-deposit job 200 times one after the other and with two-phase commit, on scratch tables; no app needed |

### Finishing a stuck booking by hand

If the app dies between the two phases (try `HOTEL_CRASH_BETWEEN_PHASES=1`), list the prepared transactions on both databases, look each one up in the coordinator's log, and finish it that way:

```sql
SELECT gid FROM pg_prepared_xacts;                         -- on db and on payments: booking-R<n>, payment-R<n>
SELECT decision FROM decisions WHERE reservation_id = 'R<n>';  -- on db
COMMIT PREPARED 'booking-R<n>';    -- decision commit: COMMIT PREPARED on both
ROLLBACK PREPARED 'booking-R<n>';  -- decision abort, or no row: ROLLBACK PREPARED on both
```

[docs/measurements/two-databases.md](docs/measurements/two-databases.md) walks through it.

## Tests

`./gradlew test` runs 38 checks in seconds, without Docker. The HTML report is in `build/reports/tests/test/index.html`.

| Suite | Tests | Covers |
| --- | --- | --- |
| `BookingServiceTests` | 5 | Acceptance, overlap refusal, adjacent stays, invalid dates, cancellation |
| `BookingNotificationTests` | 3 | Confirmation ids, a confirmation that cannot be written failing the booking, SMS |
| `ArchitectureTests` | 3 | Module boundaries: Reservations uses no other module's internals; Rooms depends on no module; Payments and Notifications do not depend on Reservations |
| `ApiTests` | 22 | The HTTP API through MockMvc, with in-memory stores (see below) |
| `TwoPhaseCommitTests` | 2 | The coordinator's protocol, with recording databases: the decision is written before anybody is told to commit, and a no from payments undoes the booking's promise |
| `OutboxTests` | 3 | The relay publishes before it marks; a relay killed before marking publishes the note again; a note handed over twice is emailed once |

The `ApiTests`, grouped by concern:

- **API basics (6):** search, booking and conflict, invalid dates, cancelling twice, a cache hit, and cache invalidation after a booking and a cancel.
- **Concurrency (2):** two simultaneous bookings leave one reservation, and the store refuses an overlapping save even without the pre-check.
- **Email queue (3):** handing over a slow email is immediate, a burst larger than the queue is refused and counted, and a drained shutdown finishes everything it accepted.
- **Safe retries (4):** the same key twice makes one booking with the same id, the same key on a different request answers 422, two keys make two bookings, and the retry helper stops at its deadline.
- **Read replica (5), with a replica that can be made to fall behind:** a booking can be read back, a guest sees their own booking while the replica is behind, a client that has not written reads the replica, reads return to the replica after the 5-second window, and a search the replica answered just after a booking is not cached.
- **Deposit (2):** a booking takes its deposit (240 for two nights), and a declined deposit books nothing and takes nothing.

The architecture rules were proven to bite: making `BookingService` reference the internal email sender failed the expected rule while the behaviour tests still passed.

## Documentation

The [documentation index](docs/README.md) describes every document. In short:

| Folder | What you find |
| --- | --- |
| [`docs/design/`](docs/design) | Requirements, quality scenarios, business contexts and the running design notes |
| [`docs/adr/`](docs/adr) | Seven architecture decision records, each with its context, consequences and rejected options |
| [`docs/measurements/`](docs/measurements) | Capacity estimate, API check, cache experiment, race interleaving, queue trace, replica lag, two databases traced by hand, the cost of two-phase commit, the outbox trace |
| [`docs/notes/`](docs/notes) | Lecture notes behind the decisions |
| [`docs/activitysheets/`](docs/activitysheets) | The original session tasks, P03 to P12c |

Plus the [API contract](docs/openapi.yaml), [diagrams](docs/diagrams.drawio) (open in draw.io) and sample [request bodies](docs/requests).

## How the project grew

| Step | Session | What was added | Decision |
| --- | --- | --- | --- |
| 1 | P03 | In-memory booking model and requirements; the check-then-save race demonstrated | — |
| 2 | P04 | Behaviour tests, storage and notification interfaces, failure reporting, SMS | — |
| 3 | P05 | Four business contexts, a shared vocabulary, quality scenarios, rule ownership, boundary contracts | — |
| 4 | P06 | Code moved into four modules, room catalog, `Confirmation` message, simulated payments, architecture tests | ADR-001 |
| 5 | P07 | Spring Boot HTTP API with an OpenAPI contract and API tests; rooms and reservations in PostgreSQL | — |
| 6 | P08 | The search measured, then cached in Redis with a 30 s TTL and version-based invalidation | ADR-002 |
| 7 | P09 | The double booking reproduced across two instances, four repairs compared, exclusion constraint added | ADR-003 |
| 8 | P10 | Confirmation email moved onto a bounded queue with a background worker, counters and a draining shutdown | ADR-004 |
| 9 | P11 | Safe retries: `Idempotency-Key` in the booking's transaction, 422 for a reused key, a retry helper | ADR-005 |
| 10 | P12 | A streaming read replica, its lag measured, read-your-writes for 5 s, the replica stopped with and without synchronous commit | ADR-006 |
| — | After P12 | Stale replica answers kept out of the cache, hourly key cleanup, replica read timeout and rest period | ADR-005, ADR-006 |
| 11 | P12b | A payments database and a deposit with every booking, committed with the hotel database by two-phase commit; the coordinator killed between the phases and finished by hand; its cost measured; confirmations sent only after the commit | ADR-007 |
| 12 | P12c | The confirmation lost to a killed app, then kept in an outbox in the booking's transaction, published to a Redis broker by a relay and emailed once by an email service | — |
