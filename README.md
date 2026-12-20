# Hotel Booking

A small hotel booking system, built step by step to show how a real backend stays correct as it grows: from an in-memory console program to a Spring Boot HTTP API on PostgreSQL, with a Redis cache, confirmation emails kept in an outbox and carried by a message broker, safe retries, a read replica, and a deposit taken by a card company in a saga.

Guests search for free rooms, book a stay (paying a deposit), read their booking and cancel it. Underneath, the app guarantees that a room is never sold twice, even with several app instances running at once, and that a booking whose deposit cannot be taken is undone - the room let go and any money refunded - even if the app crashes halfway.

**Contents:** [Quick start](#quick-start) · [What the app does](#what-the-app-does) · [HTTP API](#http-api) · [Architecture](#architecture) · [Guarantees and how they are kept](#guarantees-and-how-they-are-kept) · [Configuration](#configuration) · [Demos and tools](#demos-and-tools) · [Tests](#tests) · [Documentation](#documentation) · [How the project grew](#how-the-project-grew)

## Quick start

You need **JDK 25** and **Docker**. The Gradle wrapper is included; the first build downloads Gradle and the dependencies.

```sh
./gradlew test                    # 51 checks, no Docker needed
docker compose up -d --wait       # PostgreSQL, its read replica, the card company's database, the Redis cache and the message broker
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
- **A room can be held by only one reservation per night.** A reservation is Pending while its deposit is being taken and Confirmed once it is booked; both hold the room. An overlapping booking is `Unavailable`, and so is a room the front desk has taken out of service.
- **A booking gets an id** such as `R101`, and the guest can read it back.
- **Cancelling keeps the history.** The reservation becomes Cancelled and its nights are free again.
- **A confirmation is part of its booking.** It is written in the same commit (the outbox), so a booking is never confirmed without one; `notificationFailed` is always `false`.
- **Two edits of a special request never silently overwrite each other.** Each edit carries the version it was based on - one counter per machine (the app is A; the front desk's tablet, when offline, is B). An edit that missed a stored change is refused (`VersionStale`); two that never saw each other are both kept in `clashes` for the front desk (`EditClash`), never decided by a clock.
- **A booking can be retried safely.** Send the same `Idempotency-Key` on every attempt and at most one booking is made, and one deposit taken. A repeat that arrives while the first attempt is still running is told `409 BookingInProgress`.
- **Every booking takes a deposit of 120 EUR a night** from the guest's card, through the card company. A guest whose card is declined is refused with `402 DepositDeclined`, and the held room is let go. A room that goes out of service while the deposit is taken is `409 RoomWithdrawn`, and a card company that does not answer is `503 DepositUnconfirmed`; in both cases the deposit is refunded. The deposit is not given back on a guest's own cancel.

The test guests' cards (`db/payments.sql`): Maya, Omar and Nora have 500 EUR, Ali 100 - enough for one two-night stay, or none.

## HTTP API

The full contract is [docs/openapi.yaml](docs/openapi.yaml), which the running app also serves at `/openapi.yaml`. Every error is a problem details object with `title`, `status` and `detail`. Clients should compare the `title`.

| Request | Purpose | Answers |
| --- | --- | --- |
| `GET /rooms/availability?checkIn=&checkOut=[&limit=&after=]` | Free rooms for a stay, in pages | `200`, `400 InvalidDates / InvalidRequest` |
| `PUT /reservations/{id}/special-request` | Change the guest's special request, saying which version it was based on (`{"specialRequest":"late checkout","basedOn":{}}`) | `200` with the new version, `400`, `404`, `409 VersionStale` / `EditClash` |
| `POST /reservations` | Book a stay and take its deposit (hold, charge, confirm). Optional `Idempotency-Key` header | `201`, `400`, `402 DepositDeclined`, `409 Unavailable` / `RoomWithdrawn` / `BookingInProgress`, `422 IdempotencyKeyReused`, `503 DepositUnconfirmed` |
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
| Rooms | `Room`, `RoomCatalog`, `FrontDesk` (is a room in service?) | In-memory and PostgreSQL room catalogs and front desks |
| Reservations | `BookingService` (hold, confirm, release, cancel), booking result and domain types (`Reservation`: Pending, Confirmed, Cancelled), `ReservationStore`, `IdempotencyStore`, `KeyClaim` | In-memory and PostgreSQL stores for reservations and idempotency keys |
| Payments | `CardCompany` (`charge`, `refund`, each with a request id), `ChargeStatus`, `RefundStatus` | `InMemoryCardCompany` (tests, demo, race) and `PostgresCardCompany` (the card company's database) |
| Notifications | `Confirmation`, `NotificationSender`, `CountingNotificationSender`, `NotificationCounts` | `OutboxNotificationSender` (the note, in the booking's transaction), `OutboxRelay`, `RedisStreamBroker`, `EmailService`; simulated email and SMS senders; P10's `QueuedNotificationSender` (tests only) |

```text
src/main/java/hotelbooking/
├── Main.java          wires the modules, databases and cache together
├── CommitCost.java    the --commit-cost measurement
├── api/               HTTP layer: HotelApi, AvailabilityCache, ReadYourWrites, Retry,
│                      BookingSaga (the orchestrator) and its saga_runs log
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
| PostgreSQL primary (`db`) | 5432 | Rooms (with the front desk's `in_service`), reservations, idempotency keys, the saga's `saga_runs`, the special requests' `clashes`, the `outbox` of emails owed and the `emails` already handled: the source of truth for bookings | Bookings are lost. It must survive. |
| PostgreSQL card company (`payments`) | 5434 | The guests' card `accounts` and what was decided for every request id (`charges`); commits every call at once | Charges and refunds are lost, and no booking can be made (503). In real life it is another company's system. |
| PostgreSQL replica (`replica`) | 5433 | A streaming copy of the primary, read-only and a moment behind | Reads fall back to the primary. Bookings never need it. |
| Redis (`cache`) | 6379 | Copies of search answers, for 30 seconds | Searches go to the database. Nothing is lost. |
| Redis (`broker`) | 6380 | The stream `notes`: each outbox note the relay published, and which the email service has acknowledged; written to disk before it answers (`appendfsync always`) | Nothing owed is lost while the outbox has it, but notes not yet emailed would have to be published again. It should survive. |

The console demo and race use in-memory lists that are gone when the process exits. The email and SMS senders are simulated counters.

## Guarantees and how they are kept

| Guarantee | How | Decision |
| --- | --- | --- |
| **A room is never sold twice**, even across app instances | The exclusion constraint `reservations_no_overlap` in `db/init.sql` refuses a second Confirmed reservation for the same room and night, whatever code sends it. The app's own pre-check answers the ordinary case, and the constraint's refusal also becomes `409 Unavailable`. | [ADR-003](docs/adr/adr-003-booking-concurrency.md) |
| **Searches are fast and a moment old at most** | Cache-aside in Redis with a 30 s TTL. Every booking and cancel raises a version that is part of the cache key, so older copies become unreachable. Booking itself never reads the cache. | [ADR-002](docs/adr/adr-002-cache-availability.md) |
| **Every committed booking is emailed, once, and a slow mail server never slows it** | The confirmation is a row in the `outbox`, written in the booking's own transaction: both commit or neither does, so a booking that was undone emails nobody and a crash loses no email. A relay in the app publishes each unsent note to the broker, then marks it sent; killed in between, it publishes the note again. The email service records every note id it has handled (`emails`) and acknowledges the broker only after that commit, so a note handed over twice is emailed once. A broker that is down delays emails, never bookings. | [ADR-008](docs/adr/adr-008-sagas-and-one-database.md) (replacing ADR-004's queue), [outbox trace](docs/measurements/outbox-trace.md) |
| **A retried booking books once** | The `Idempotency-Key` is claimed in the same transaction as the booking. A repeat with the same body answers `201` with the reservation already made; the same key on a different booking answers `422`. Keys are kept 24 hours and cleaned up hourly. `Retry` gives clients backoff, full jitter and a deadline. | [ADR-005](docs/adr/adr-005-idempotent-booking.md) |
| **Reads scale without hiding a guest's own change** | The booking page and cache-missing searches read the replica. For 5 seconds after a client writes, its reads go to the primary. A search the replica answers within 5 seconds of any write is not cached. A replica that refuses connections (1 s) or stops answering (3 s) is skipped for 5 seconds. | [ADR-006](docs/adr/adr-006-read-replica.md) |
| **A booking whose deposit is not taken is undone, and the money given back** | A saga run inside the app: hold the room (a Pending reservation), charge the card company, confirm - three commits, each with its progress in `saga_runs` in the same hotel transaction. Every step after the first starts with a compare-and-set on the run's state, so two drivers never both act. A refused later step is made amends for: the room let go in the transaction that decides "not booked", the deposit refunded under its own request id. The card company answers a request id it has seen from its own record, so a charge or refund sent again is never taken twice. (P12b's two-phase commit was removed: a card company does not speak `PREPARE TRANSACTION`.) | [ADR-008](docs/adr/adr-008-sagas-and-one-database.md), [saga trace](docs/measurements/saga-trace.md) |

## Configuration

Every setting is an environment variable with a sensible default.

| Variable | Default | Effect |
| --- | --- | --- |
| `HOTEL_PORT` | `5080` | The web app's port |
| `HOTEL_DB_PORT` | `5432` | PostgreSQL primary |
| `HOTEL_REPLICA_PORT` | `5433` | PostgreSQL replica |
| `HOTEL_PAYMENTS_PORT` | `5434` | The card company's PostgreSQL database |
| `HOTEL_DB_PASSWORD` | `hotel` | Password of the `hotel` user on all three databases, read by the app and by `docker-compose.yml`. PostgreSQL applies it only when a volume is first created, so change it with `docker compose down -v`. |
| `HOTEL_REDIS_PORT` | `6379` | Redis cache |
| `HOTEL_BROKER_PORT` | `6380` | Redis message broker |
| `HOTEL_READ_YOUR_WRITES_SECONDS` | `5` | How long a client's reads stay on the primary after it writes |
| `HOTEL_EMAIL_SECONDS` | `0` | Simulated time to send one email. `1` behaves like a real mail server. |
| `HOTEL_SLOW_STEP` | `0` | Seconds to pause between checking and saving a booking, to expose races |
| `HOTEL_CRASH_AFTER_CHARGE` | unset | `1` halts the app right after the card company takes a deposit and before the saga writes it down; the next start carries the booking on |
| `HOTEL_CRASH_BEFORE_MARK` | unset | `1` halts the app right after the relay publishes a note and before it marks it sent, so the note goes out twice |

## Demos and tools

### Console demo

```sh
./gradlew run --args="--demo"
```

It prints:

```text
Free rooms 12-14 Nov: R7, R8
Maya books R7 12-14 Nov: Booked R101
Omar books R7 13-15 Nov: Unavailable
Nora books R7 14-16 Nov: Booked R102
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
Maya: Booked R101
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
| `java -jar build/libs/hotel-booking-1.0-SNAPSHOT.jar --commit-cost` | P12b's measurement: the same booking-and-deposit job 200 times one after the other and with two-phase commit, on scratch tables of its own; no app needed |

### How far a booking got

Every booking has a row in `saga_runs` in the hotel database, written with each of its steps: `room_reserved` (held, Pending), `charged`, then `done` - or `compensating` while its deposit is being given back, `compensated` once it has been, and `stuck` when the card company refused the refund and a person has to pay it some other way (the reason is in `note`).

Before it takes a single request, the app carries every unfinished run on from its state - the same code a request runs, so a resumed charge is the same request id and is never taken twice - and prints `Recovery: R<n> was <state>, now <state>.` (try `HOTEL_CRASH_AFTER_CHARGE=1`). Recovery runs only at start, so a person reads the **in-tray** every day: every run nobody is driving.

```sql
SELECT reservation_id, state, outcome, note FROM saga_runs WHERE state NOT IN ('done', 'compensated') ORDER BY reservation_id;  -- the in-tray, on db
SELECT reservation_id, state, charge_request, refund_request, outcome, note FROM saga_runs ORDER BY reservation_id;  -- on db
SELECT request_id, kind, amount FROM charges ORDER BY request_id;                                                   -- on payments
```

[docs/measurements/saga-trace.md](docs/measurements/saga-trace.md) walks through it. (Before P12c the booking was a two-phase commit, finished by hand from `pg_prepared_xacts` when the coordinator died: [docs/measurements/two-databases.md](docs/measurements/two-databases.md).)

## Tests

`./gradlew test` runs 51 checks in seconds, without Docker. The HTML report is in `build/reports/tests/test/index.html`. GitHub Actions runs the same checks on every push and pull request (`.github/workflows/test.yml`) and keeps the report as an artifact.

| Suite | Tests | Covers |
| --- | --- | --- |
| `BookingServiceTests` | 5 | Acceptance, overlap refusal, adjacent stays, invalid dates, cancellation - every booking through the saga |
| `BookingNotificationTests` | 3 | Confirmation ids, a confirmation that cannot be written failing the booking, SMS |
| `ArchitectureTests` | 3 | Module boundaries: Reservations uses no other module's internals; Rooms depends on no module; Payments and Notifications do not depend on Reservations |
| `ApiTests` | 28 | The HTTP API through MockMvc, with in-memory stores (see below) |
| `VersionTests` | 4 | Comparing two version vectors: the same, older, newer (and the version after it), and a clash when neither saw the other |
| `SagaTests` | 5 | The saga on a hotel and card company in memory: a booking that goes well ends done with one charge; a declined deposit lets the room go and frees the key; a room taken out of service is refunded and let go; a refund the card refuses leaves the run stuck for a person; a run resumed after a crash charges the card once |
| `OutboxTests` | 3 | The relay publishes before it marks; a relay killed before marking publishes the note again; a note handed over twice is emailed once |

The `ApiTests`, grouped by concern:

- **API basics (8):** search, cursor paging (`limit` and `after`), booking and conflict, invalid dates, cancelling twice, a cache hit, cache invalidation after a booking and a cancel, and a stopped search cache that changes no answer (tried once, not on every call).
- **Concurrency (2):** two simultaneous bookings leave one reservation, and the store refuses an overlapping save even without the pre-check.
- **Email queue (3):** handing over a slow email is immediate, a burst larger than the queue is refused and counted, and a drained shutdown finishes everything it accepted.
- **Safe retries (4):** the same key twice makes one booking with the same id, the same key on a different request answers 422, two keys make two bookings, and the retry helper stops at its deadline.
- **Read replica (5), with a replica that can be made to fall behind:** a booking can be read back, a guest sees their own booking while the replica is behind, a client that has not written reads the replica, reads return to the replica after the 5-second window, and a search the replica answered just after a booking is not cached.
- **Saga answers (1):** a repeat with the same key while the first attempt is unfinished (the app died after the charge) is told 409 BookingInProgress with `Retry-After: 1`.
- **Special request (3):** an edit based on the stored version is stored and counted (`{"A":1}`), one based on an older version is refused as VersionStale, and two edits that never saw each other are both kept as a clash while the reservation keeps the first.
- **Deposit (2):** a booking takes its deposit (240 for two nights, under charge id `c-R101`), and a declined deposit takes nothing and leaves the held reservation Cancelled.

The architecture rules were proven to bite: making `BookingService` reference the internal email sender failed the expected rule while the behaviour tests still passed.

## Documentation

The [documentation index](docs/README.md) describes every document. In short:

| Folder | What you find |
| --- | --- |
| [`docs/design/`](docs/design) | Requirements, quality scenarios, business contexts and the running design notes |
| [`docs/adr/`](docs/adr) | Eight architecture decision records (ADR-007 superseded by ADR-008), each with its context, consequences and rejected options |
| [`docs/measurements/`](docs/measurements) | Capacity estimate, API check, cache experiment, race interleaving, queue trace, replica lag, two databases traced by hand, the cost of two-phase commit, the outbox trace, the saga trace, the clash report |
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
| 12 | P12c | The confirmation lost to a killed app, then kept in an outbox in the booking's transaction, published to a Redis broker by a relay and emailed once by an email service; the booking made a saga - hold, charge a card company, confirm - with amends for a refused step, replacing two-phase commit; the app killed after a charge and the booking recovered at start, to stuck in the in-tray when the refund is refused; version vectors on the guest's special request, with clashes kept for the front desk | ADR-008 (supersedes ADR-007) |
