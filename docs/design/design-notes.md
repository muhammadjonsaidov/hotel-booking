# P03 design notes

## Why design before code

Low-level design decides which classes the app needs, what each class stores and does, and which class calls which before we write the code.

## Where the methods live

Cancel() lives in Reservation because cancelling changes the reservation’s own status from Confirmed to Cancelled.

HasOverlap() lives in ReservationStore because only the store can see all reservations and check whether any blocks the requested room and dates.

## Activity traces

Omar asks for R7 on 13–15 November, while Maya has 12–14. First diamond: is check-out after check-in? Yes. Second diamond: does a Confirmed booking share a night? Yes, the 13th. The request ends at “Unavailable · save nothing”.

Nora asks for R7 on 14–16 November, while Maya has 12–14. First diamond: is check-out after check-in? Yes. Second diamond: does a Confirmed booking share a night? No, Maya checks out on the 14th, so there is no shared night. The reservation is saved as Confirmed, the confirmation email is sent, and the request ends at “Accepted + reservation id”.

Omar asks for R8 on 15–15 November. First diamond: is check-out after check-in? No, the dates are equal. The second diamond is not reached. The request ends at “InvalidDates · save nothing”.

## Prediction

Nora’s request for R7 on 14–16 November should return Accepted R102 because Maya checks out on the 14th and the stays share no night.

Observed: Nora books R7 14-16 Nov: Accepted R102. The result matches the prediction.

## The race

Prediction: R7 will have two Confirmed reservations for 12–14 November because Maya and Omar both check availability before either request saves.

Observed output:

```text
Maya and Omar both book R7 for 12-14 Nov at the same moment...
Maya: Accepted R101
Omar: Accepted R102
Confirmed reservations for R7 on 12-14 Nov: 2
Double booking! Both requests checked before either one saved.
```

Comparison: the output matches the prediction and the expected result of two Confirmed reservations.

Maya and Omar both received Accepted for R7 on 12–14 November, leaving two Confirmed reservations for the same nights and breaking requirement R3.
The race occurs between store.hasOverlap(room, stay) and store.save(reservation) inside reserve(): both checks see an empty store before either request saves, so both requests proceed using their earlier answers.

# P04 design notes

## Refactoring

Refactoring changes how code is organised while preserving its existing behavior.

Must stay the same:

- All six characterization tests must pass after every refactoring move once they are written.
- The demo must print the same nine lines.
- The race demo must still show double booking.

## What our code breaks

Before refactoring:

- BookingService asks for the concrete ReservationStore class (D: dependency inversion). Switching from the in-memory list to a database store would require changing BookingService’s dependency even though the booking rules stay the same.
- BookingService asks for the concrete EmailSender class (D: dependency inversion, and O: open/closed). Supporting SMS would require editing BookingService instead of supplying another implementation of a shared notification interface.

## Proof

Tests: the initial 6 characterization tests passed throughout refactoring; the final suite now passes all 8 tests (5 booking tests and 3 notification tests), with 0 failures, errors or skipped tests.
Demo: the same nine output lines as before the refactoring, matched line by line.
Race: still double-booked R7 for 12–14 November, with Maya accepted as R101 and Omar as R102; 2 Confirmed reservations, matching the previous output.

# P06 design notes

## Before

Tests: all 8 tests passed, with 0 failures, errors or skipped tests.
Demo: all nine lines match the expected output exactly, including Accepted R101 for Maya, Unavailable for Omar’s overlapping stay, Accepted R102 for Nora and 2 confirmation emails.
Race: still double-books R7 for 12–14 November; Maya receives Accepted R101, Omar receives Accepted R102, and the store contains 2 Confirmed reservations.

## Modules

| Module | Public contract (other modules may use) | Internal code (only the module, wiring and tests may use) |
| --- | --- | --- |
| Rooms | Room, RoomCatalog | InMemoryRoomCatalog |
| Reservations | BookingService, BookingResult, Reservation, DateRange, Guest, ReservationStatus, ReservationStore | InMemoryReservationStore |
| Payments | PaymentStatus, PaymentService | SimulatedPaymentService |
| Notifications | Confirmation, NotificationSender | EmailNotificationSender, SmsNotificationSender |

## Architecture rules

- Reservations uses only the public contracts of other modules; it must not depend on their internal implementations.
- Rooms does not depend on Reservations, Payments or Notifications.
- Payments and Notifications do not depend on Reservations, keeping dependencies in one direction.

## Broken on purpose

The reservationsUsesOnlyPublicContracts rule failed when BookingService directly referenced EmailNotificationSender; the message named hotelbooking.reservations.BookingService, its shortcut field and constructor call, and hotelbooking.notifications.internal.EmailNotificationSender, while all 8 behavior tests still passed; removing the reference restored all 11 passing checks.

## After

Tests: all 11 checks pass (the same 8 behavior tests plus 3 architecture rules), with 0 failures, errors or skipped tests.
Demo: all nine lines match the Before baseline exactly, including Accepted R101 for Maya, Unavailable for Omar’s overlapping stay, Accepted R102 for Nora and 2 confirmation emails.
Race: matches the Before baseline exactly; R7 still has 2 Confirmed reservations for 12–14 November, with Maya accepted as R101 and Omar as R102.

# P07 design notes

## API decisions

- Order of free rooms: the search lists rooms sorted by room number as text, so R10 comes before R7, and the "after" cursor compares text the same way; every client therefore knows where the next page starts.
- What clients compare: an error is identified by its title, such as Unavailable or NotFound; detail is a sentence for people and may be reworded without breaking clients.
- Room type: not a fixed list in the contract but catalog data from the rooms table, such as Standard or Deluxe, so the hotel can add a new type without changing the API.

## API tests

- Search: GET /rooms/availability?checkIn=2026-11-12&checkOut=2026-11-14 → 200 with R7 Standard and R8 Deluxe and "next":null.
- Book, then book again: POST Maya for R7 12–14 Nov → 201 {"id":"R101","status":"Confirmed","notificationFailed":false}; then POST Omar for R7 13–15 Nov → 409 Unavailable.
- Wrong dates: POST Maya with checkOut equal to checkIn (2026-11-12) → 400 InvalidDates as application/problem+json.
- Cancel twice: POST Maya, then DELETE /reservations/R101 → 204; DELETE it again → 404 NotFound.

Result: 15 checks pass (8 behaviour, 3 architecture, 4 API). Changing the expected 409 to 201 in the second test made bookingAnswers201Then409ForASharedNight fail; changing it back restored all 15.

## After

Checks: all 15 pass (8 behaviour tests, 3 architecture rules and 4 API tests), with 0 failures, errors or skipped tests; --demo prints the same nine lines and --race still double-books R7.
Seven answers: against an empty PostgreSQL database every request in docs/measurements/api-check.md matched exactly: search 200 with R7 and R8, Maya 201 R101, Omar 409 Unavailable, same-day stay 400 InvalidDates, search 200 with only R8, cancel 204, cancel again 404 NotFound.
Restart check: Maya booked R7 again as R102, the app was stopped and started, and the search still showed only R8 free; the reservations table holds R101 Cancelled and R102 Confirmed.

# P08 design notes

## Cache rule

Booking never reads the cache: POST /reservations and DELETE /reservations/{id} always ask PostgreSQL, so a stale search copy can mislead a guest for up to 30 seconds but can never cause a double booking.

## After

Checks: all 17 pass (8 behaviour tests, 3 architecture rules and 6 API tests); --demo prints the same nine lines and --race still double-books R7.
Measurements: 1,000 searches for 12–14 Nov cost 2,000 database queries without the cache (average 2.0 ms, p95 3.4 ms) and 2 with it (999 hits, 1 miss; average 1.4 ms, p95 2.4 ms); the final run gave the same counts.
Stale result and its fix: without invalidation a search right after Maya's booking still listed R7 while Omar got 409; raising availability:version on every 201 and 204 made the same search answer R8 only.

# P09 design notes

## After

Checks: all 19 pass (8 behaviour tests, 3 architecture rules and 8 API tests); --race now prints "Only one guest has R7." instead of "Double booking!".
Race: with the exclusion constraint, the race tool gives one 201 and one 409 against one instance and against two instances on ports 5080 and 5081, and R7 ends with exactly one Confirmed reservation; a direct INSERT in psql is refused by reservations_no_overlap.
Decision: the rule lives in PostgreSQL with the pre-check kept in front of it (docs/adr/adr-003-booking-concurrency.md); the costs of the other three repairs are measured in docs/measurements/interleaving.md.

# P10 design notes

## Concurrency model

The four questions, answered for the confirmation email: the request does not own it (the room is the guest's once
the reservation commits, and the guest is not waiting for the email); it is one stage (send one email); it needs a
limit (a burst of 30 left 29 emails in memory with nothing refusing them); and it shares no mutable state except the
queue itself.

- Rejected, actor: the work is one email per booking with no per-room state to guard, and an actor per room would also serialise bookings and pull the booking rule out of the database, which ADR-003 just put there.
- Rejected, reactive pipeline: there is only one stage, so there is nothing to chain and no stage-to-stage backpressure to carry.
- Rejected, fork–join: the email is not a part of the booking that must be joined back, and nobody waits for it to finish.
- Rejected, structured concurrency: the email must outlive the request that caused it, which is exactly what a scope bound to the request forbids.
- Rejected, software transactional memory: there is no shared in-memory state to compose; the only shared thing is the queue, and it is already safe.
- Kept, a bounded in-memory queue with one worker and counted rejections: one fire-and-forget stage that needs a limit is exactly what it does, and it took a one-second email out of a 1.11 s booking (now 6–8 ms) while refusing countably instead of piling up.
- Its limit: the queue lives in process memory, so a killed process loses every queued email without a trace (7 in the kill -9 run); only a transactional outbox (P17) fixes that.

The decision, these five rejections and the two losses it accepts are recorded in docs/adr/adr-004-notification-concurrency.md.

## After

Checks: all 22 pass (8 behaviour tests, 3 architecture rules and 11 API tests); with HOTEL_EMAIL_SECONDS=1 a booking answers in about 6 ms instead of 1.11 s.
Queue: a burst of 30 gave 30 bookings, 11 emails accepted and 19 refused and counted, with queued never above 10; once the worker caught up, accepted = completed and queued = 0.
Shutdown: a polite stop (SIGTERM; Ctrl+C runs the same hook) drained the 7 queued emails before exiting ("Nobody was owed an email" - queue-trace.md); kill -9 still loses queued emails without a trace, which ADR-004 accepts until the transactional outbox (P17).

# P11 design notes

## Step 1: the bug, made real

The test `the_same_key_twice_makes_one_booking_and_returns_the_same_id` sends Maya's booking for R7, 12–14 November, twice with `Idempotency-Key: k-7f3a` and asserts both answers are 201 with the same body and one reservation; today the retry gets `409 Unavailable` (Status expected:<201> but was:<409>) — P09's rule refuses Maya's own room, while the store holds exactly one booking in her name.

## Step 2: a table for the keys

`db/init.sql` gains `idempotency_keys`: `key` is the primary key, so a repeated key collides in the database instead of booking again; `request_hash` lets Step 5 tell a retry from a reused key; `reservation_id` holds the booking made under the key; `created_at` lets keys be deleted after 24 hours. After `docker compose down -v` and `up -d`, `\d idempotency_keys` shows the table with `idempotency_keys_pkey`; nothing uses it yet, so 22 checks pass and the Step 1 test still gets 409.

## Step 3: the key and the booking in one transaction

POST /reservations reads `Idempotency-Key`; with no header it books exactly as P10 did. With one, the unit of work's one transaction claims the key (INSERT with md5 of `guestName|guestEmail|room|checkIn|checkOut`), books, writes the reservation id next to the key, and commits only a 2xx answer, so the key and the booking are kept or lost together. The key store (`IdempotencyStore`, in Reservations) talks to the request's connection in plain JDBC, and the reservation INSERT now runs in a savepoint, so a refusal by the booking rule no longer aborts the transaction (a deadlock between two simultaneous overlapping INSERTs is retried once).
Checked against PostgreSQL: the key row held R102 and the hash `99c8ae70…`; a refused booking (409) left no key behind; the P09 race still gave one 201 and one 409. The retry with the same key now fails with 23505 duplicate key (500), and the Step 1 test fails on the reused key instead of on a 409; Step 4 answers it.

## Step 4: answering the retry

In `PostgresIdempotencyStore.claim`, SQLSTATE 23505 (duplicate key) on the key INSERT - and nothing broader - now means "this request was seen before": roll back to the savepoint, read the reservation stored under the key, and answer 201 with it without booking. The Step 1 test passes (23 green). Against PostgreSQL, two attempts with `k-7f3a` both got `201 {"id":"R101","status":"Confirmed","notificationFailed":false}` byte for byte, with one reservation and one email; with `HOTEL_SLOW_STEP=1`, a second attempt sent 0.2 s after the first waited about 0.9 s on the claimed key, then got the same R102.

## Step 5: the same key, a different request

On a duplicate key the endpoint now compares the stored `request_hash` with this request's hash: the same hash is a retry and gets the stored booking (201); a different hash means the key was reused, and the answer is `422 IdempotencyKeyReused` ("This key was used for a different request."), booking nothing - never the R7 booking for an R8 request, and never a second booking under a key that already means something. The test `the_same_key_on_a_different_request_answers_422` proves it (24 green), and against PostgreSQL R7 then R8 with `k-7f3a` gave 201 R101, then 422, with one reservation. `docs/openapi.yaml` 1.3.0 documents the optional `Idempotency-Key` header, the 422, and `IdempotencyKeyReused` among the problem titles.

## Step 6: retrying without a storm

`hotelbooking.api.Retry.withBackoff` retries an operation with exponential backoff (a ceiling of 100 ms, doubling to a cap of 3200 ms), full jitter (each wait a random value from 0 to the ceiling, so clients that failed together do not come back together) and a deadline on a monotonic clock started before the first attempt, so the attempts count as well as the waits; it stops when the next wait would end past the deadline and rethrows the last failure. Retry only what might succeed next time (a timeout, a connection failure, a 503), never a 400 or a 422, and always with the same Idempotency-Key. The test `the_retry_helper_stops_at_its_deadline` uses a fake clock: with a 1000 ms deadline it makes 4 attempts and sleeps 700 ms; when each attempt takes 300 ms to fail, 3 attempts and 300 ms (25 green). One real run with a 2000 ms deadline waited 59, 88, 308 and 660 ms, then gave up at 1136 ms rather than wait 1093 ms more.

## Step 7: the decision recorded

`docs/adr/adr-005-idempotent-booking.md` records the decision: an optional Idempotency-Key, the key claimed and the booking made in one transaction, the hash comparison (201 for a retry, 422 for a reused key), and clients retrying with backoff, full jitter and a deadline. It also records the cost (a table, a row per keyed attempt, a cleanup job deleting keys after 24 hours, which is not scheduled yet), the limit (one database only; it does not replace P09's exclusion constraint) and what was rejected (checking whether the booking exists, asking before retrying, writing the key first in its own transaction, retrying without jitter).

## After

Checks: all 26 pass (8 behaviour tests, 3 architecture rules and 15 API tests); `--demo` and `--race` print exactly what they did in P10.
Against PostgreSQL: the same key twice gave 201 R101 twice and one booking; the same key for R8 gave 422 IdempotencyKeyReused; two different keys made R102 and R103; a booking with no key still got 201, and repeating it without a key still got 409, as in P10.
A client can now retry a booking and get the answer the first attempt got, never a 409 for its own room, without having to find out what happened to the first attempt. The cleanup of keys older than 24 hours is described in ADR-005 but not scheduled yet.

# P12 design notes

## Step 1: the replica

`docker-compose.yml` gains a `replica` service on port 5433: on its first start it copies the whole database from `db` with `pg_basebackup`, then follows it as a standby. `db` reads its access rules from the new `db/pg_hba.conf`, whose third line lets `hotel` ask for the replication stream, and keeps at most 1 GB of changes for a stopped replica; `db/init.sql` ends by creating the physical replication slot `replica`. After `docker compose down -v` and `up -d --wait`: `pg_stat_replication` shows `streaming | async`, `pg_is_in_recovery()` on the replica is `t`, an INSERT on the replica fails with "cannot execute INSERT in a read-only transaction", and its log says "started streaming WAL from primary". A booking made through the app (R101) was on the replica straight away; the app still reads and writes only the primary, and 26 checks pass.

## Step 2: how far behind

`docs/measurements/replica-lag.md` holds the measurements. When nothing is happening the replica is 0 bytes behind. Straight after 200 000 rows it was 25 262 584 bytes behind while `replay_lag` still read 18 ms. Three such bursts reached the replica 54, 62 and 59 ms after their commit, and a single-row write, the size of a booking, about 1.5 ms after. `replay_lag` is the lag of the last change the replica confirmed, so right after a write it describes the past; `bytes_behind` is the number to trust at that moment. A read sent to the replica within that window can miss a write that has already committed.

## Step 3: reading from the replica, and the empty refresh

`GET /reservations/{id}` is the guest's booking page; it and a search that misses the cache now read through a second connection pool to the replica (`HOTEL_REPLICA_PORT`, default 5433), with no transaction, and say which database answered in `Hotel-Read-From`; if the replica cannot be reached the read is asked again on the primary. Writes still go through P11's unit of work on the primary. `a_booking_can_be_read_back` passes; `a_guest_sees_her_own_booking_while_the_replica_is_behind` fails with 404 (28 checks, 27 green).
Live, with the replica's replay paused: Maya booked `docs/requests/maya-r7.json` and got 201 R101, then her booking page answered `404 NotFound` with `Hotel-Read-From: replica`, while the primary showed the replica 8 040 bytes behind. **The refresh said 404 because the booking was committed on the primary but the replica had not replayed it yet: the replica answered truthfully about the rows it had, which did not include R101 - behind, not broken.** After `pg_wal_replay_resume()` the same read answered 200.
Seen as well: during the pause the search, a cache miss, also read the replica and answered R7 as free, and the cache then kept that stale answer under the version the booking had just raised, so the search still said R7 was free after the replica caught up, until the 30-second TTL ran out. The booking itself is still safe (it is checked on the primary), but a search filled from a lagging replica can be wrong for up to 30 seconds, not just for the lag.

## Step 4: her own reads go to the primary

`ReadYourWrites` is the router. A 201 from a booking and a 204 from a cancel set the cookie `hotel-wrote-at` (the time, in milliseconds) for `HOTEL_READ_YOUR_WRITES_SECONDS`, default 5. While a request carries a cookie younger than that, the booking page and the search read the primary; everyone else, and every request without the cookie, reads the replica. The note is a cookie rather than a list in the app's memory because there can be two instances, and it ends with the device: Maya on her laptop has no cookie. 30 checks pass, the Step 3 test among them, and `docs/openapi.yaml` 1.4.0 documents `GET /reservations/{id}`, `Hotel-Read-From` and the cookie.
Live, with the replica's replay paused: booking `docs/requests/maya-r8.json` answered 201 R102 with `Set-Cookie: hotel-wrote-at=...; Max-Age=5`. Her refresh with the cookie got 200 from the primary; the same read without it got 404 from the replica; six seconds later, with the cookie expired, 404 from the replica. A cancel set the cookie too, and her next refresh showed R102 Cancelled from the primary while everyone else still got 404 from the replica.

## Step 5: when a machine stops

Stopping the asynchronous replica cost the bookings nothing: reads fell back to the primary, about 1 s slower each while the pool timed out. Making every commit wait for it (`remote_apply`) turned the same stop into an outage for writes: Ali's booking hung in `SyncRep`, his client gave up after 10 s, and the booking appeared when the replica came back, a lost reply exactly as in P11. His request carried no `Idempotency-Key`, so a retry would have been told 409 for his own room; with a key it would have been told R105. The primary is back to asynchronous replication. Both results are in `docs/measurements/replica-lag.md`.

## Step 6: the decision recorded

`docs/adr/adr-006-read-replica.md` records:
- Which reads go where: searches on a cache miss and the booking page to the replica; writes, and every read inside them, to the primary.
- The exception: 5 seconds on the primary after the same client's write, about eighty times the worst lag measured.
- The fallback to the primary when the replica does not answer.
- The consequences: the 30-second stale search in the cache, the promise belonging to the device, a frozen replica not being detected, and bookings the replica had not received being lost with the primary.
- What was rejected: every read on the primary, `remote_apply` with what Step 5 showed it costs, remembering the guest's log position, and a list of writers in memory.

## After

Checks: all 30 pass (8 behaviour tests, 3 architecture rules and 19 API tests); `--demo` prints the same nine lines as the README and `--race` still leaves R7 with one guest.
Against the real app:
- `pg_stat_replication` shows `streaming | async`.
- With replay paused, Maya's read with the booking's cookie answered 200 from the primary, and the same read without it 404 from the replica.
- 5.5 s later her cookie no longer sent her to the primary.
- With the replica stopped, reads answered from the primary and a booking still got 201.
- The primary is back to `async` and `synchronous_commit = on`.

The hotel now reads from two servers and writes to one. For every read I can say which server answers it and how old its answer may be: a guest always sees her own change, and everybody else may see the hotel a few milliseconds behind (1.5 ms for one booking, about 60 ms after a large burst, measured in `docs/measurements/replica-lag.md`). A search kept in Redis can be up to 30 seconds behind.

# Fixes after P12

The gaps P11 and P12 left open, fixed and checked against the real app:
- **The stale search in the cache.** A search the replica answered within the read-your-writes window of the last booking or cancel is answered but not kept in Redis. Every write records its time in Redis (`availability:written-at`) before it raises the cache version, so this works across app instances. With replay paused, Omar's search saw R7 free once and it was not kept; Maya's primary answer, only R8, was kept and served to Omar next. New test, which fails without the fix: 31 checks.
- **Idempotency keys were never deleted.** `PostgresIdempotencyStore.deleteExpired` deletes keys older than 24 hours, at start-up and every hour, on a daemon thread. At start-up it deleted a 25-hour-old key and kept a 23-hour-old one.
- **A frozen replica could hold a read for ever.** The replica pool has a 3 s `socketTimeout`. With `docker compose pause replica` the read answered from the primary after 3.0 s.
- **Every read paid the timeout while the replica was down.** After one failure, reads skip the replica for 5 s. With the replica stopped, the reads after the first took 2–3 ms instead of about 1 s; after the rest one read tries the replica again, and once it is back the replica answers again.

Left as the sheets decided: a retry answers `notificationFailed: false` and `Confirmed` from what is stored under the key rather than replaying the first answer byte for byte (ADR-005).

# P12b design notes

## Step 1: the payments database

- A third PostgreSQL, `payments` on port 5434, holds the guests' money: `accounts` (Maya, Omar and Nora 500 EUR, Ali 100, and 30 accounts for `tools/Burst.java`'s guests) and `payments` (one deposit per reservation). It is not a copy of the hotel database; it commits on its own.
- `max_prepared_transactions=10` on db, the replica and payments. The default 0 refuses every `PREPARE TRANSACTION`, and a replica allowing fewer than its primary stops replaying.
- `decisions` in the hotel database is the coordinator's log: one row per booking that changed both databases, written before either is told to finish. Empty for now.
- Recreated with `docker compose down -v` so both scripts ran. Checked: 10 on all three servers, the four accounts, 0 decisions, the replica streaming again, and 31 checks still green.

## Step 2: both or neither, by hand

- Played the app in two psql sessions held open at the same time, one per database ([two-databases.md](../measurements/two-databases.md)).
- One after the other: the hotel database committed R901, the session on payments ended without COMMIT and was rolled back. R901 was booked, nobody paid, Omar still had 500.00, and nothing recorded that the two belonged together. Repaired by hand with a DELETE.
- Promises first: `PREPARE TRANSACTION 'booking-R902'` and `'payment-R902'`, then both sessions ended. Both promises were still listed in `pg_prepared_xacts`, R902 invisible and Omar's balance untouched. The decision `R902 commit` was written first, then `COMMIT PREPARED` on both: R902 Confirmed, Omar 380.00, nothing left prepared.
- The lesson for Step 3: two commits always have a gap between them. Promises cannot close the gap, but they make sure nothing in it is lost, as long as the decision is written down before either side is told.
- R902, its payment and its decision are left in place: Step 3's check expects three decisions and three payments.

## Step 3: the coordinator

- Tests first, in the sheet's order: the two deposit tests failed (nothing taken; Ali got 201), then passed with the deposit (33). The two coordinator tests failed (no `TwoPhaseCommit`), then passed with it: **35 checks** (the sheet's 34, plus our cache test from after P12).
- **The deposit.** `BookingService` takes 120 EUR a night through the Payments contract (`takeDeposit` now gets the guest's email), after the id and before the save. `DateRange.nights()` counts the nights. A guest who cannot pay gets `402 DepositDeclined`; a payments database that does not answer gives `503 NotBooked`. `SimulatedPaymentService` is gone: `InMemoryPaymentService` (the demo, the race, the tests) and `PostgresPaymentService` (a conditional UPDATE, then the payment row, in the request's own payments transaction, begun only by the first deposit) replace it.
- **The coordinator** (`api/TwoPhaseCommit`): PREPARE on each participant, the decision in `decisions` on its own connection, then COMMIT PREPARED on each. A no in phase one writes `abort` and rolls back every promise it asked for; nothing after the decision undoes it. Its own pools (`hotel-commits`, `payments-commits`, two connections each) keep COMMIT PREPARED out of any transaction block and away from connections a request holds.
- **The unit of work** in `Main`: non-2xx rolls back both; 2xx without a deposit (a cancel, a retry answered from its key) commits the hotel database alone; 2xx with a deposit goes to the coordinator.
- **Different from the sheet:** the booking's participant gets its connection from Hibernate (`Session.doReturningWork`), which is by definition the connection holding the request's transaction, instead of `DataSourceUtils`. The statement log proved it: `INSERT INTO reservations` and `PREPARE TRANSACTION 'booking-R106'` ran in one session (pid 211), the decision and `COMMIT PREPARED` in the coordinator's (pid 222). Reads get a payment service that refuses, because a read never books.
- **Live, as the sheet:** Nora 201 R101; Ali 402; payments stopped, Maya 503 (at once: the pooled connection had been cut, `57P01`); payments started, Maya 201 R104. Then three reservations, three `commit` decisions, three payments, Maya and Nora 260, Omar 380, Ali 100, and nothing prepared on either database.
- **Beyond the sheet, checked live:** the same `Idempotency-Key` twice made one booking and took **one** deposit; two bookings racing past the pre-check (`HOTEL_SLOW_STEP=1`) both took 240, the exclusion constraint refused one with 409, and its deposit was rolled back with it (Omar still 500); a cancel keeps the deposit. The extra test data was removed afterwards, so Step 5 starts from the sheet's state.
- **Gap found, then fixed:** the confirmation email was queued inside `reserve()`, before the two-phase commit, so a booking the coordinator aborted (503) had already queued an email for a reservation that does not exist. Fixed with `api/AfterCommitNotifications`: in the web app each request's booking service gets a sender that only holds its confirmations, and the unit of work releases them to the real queue once the commit (or the two-phase commit) returned a 2xx. `BookingService` is unchanged, so the console demo and the P04 notification tests behave as before. New test `a_confirmation_is_sent_only_once_the_booking_is_committed`, which fails when emails pass straight through: **36 checks**. Live: with all ten prepared-transaction slots on payments taken, Nora's booking got 503 (`payment-R112 did not promise: maximum number of prepared transactions reached`, decision abort, the booking's promise rolled back) and `notificationsAccepted` stayed 0; with the slots freed, the same booking got 201 and exactly one email. A booking left prepared by a crash (Step 5) and finished by hand gets no email: the process that held it is gone.

## Step 4: what a promise costs

- `CommitCost` is the sheet's measuring program, run as a mode of the app (`--commit-cost`) because a lone `.java` file has no PostgreSQL driver; `./gradlew bootJar` builds the jar instead of `mvn -q package`.
- Three runs: one after the other 0.6-0.7 ms, two-phase commit 1.2 ms, every time - two-phase adds 0.5 ms, about 1.8 times ([two-phase-cost.md](../measurements/two-phase-cost.md)).
- The course laptop measured 5.2 against 12.8 ms (2.5 times). The difference is the disk: `fsync` and `synchronous_commit` are on, but one `fdatasync` costs 59 µs here, so the extra round trips count about as much as the extra flushes.
- The cost that matters is not the milliseconds but the locks: both the room and the money stay locked for the whole exchange, and across a network that is hundreds of milliseconds per booking.

## Step 5: kill the coordinator between the phases

- `HOTEL_CRASH_BETWEEN_PHASES=1` gives the coordinator a `betweenPhases` that prints both promise names and halts the JVM (`Runtime.halt`: no shutdown hook, nothing unwinds).
- Maya's R7 booking left `booking-R114` and `payment-R114` prepared and `R114 commit` in `decisions`; her curl got an empty reply. Restarted normally, Omar's R7 13-15 booking waited on a lock held by `{0}` - six pid-less locks on the hotel database, four on payments. Reading the decision and running `COMMIT PREPARED` on the hotel database answered Omar 409 after 17.3 s; then on payments. Maya 20.00, Omar 380.00, nothing prepared ([two-databases.md](../measurements/two-databases.md)).
- The app has no statement timeout on the primary (pgjdbc's default is none), so Omar's request waits as long as the promise does. A timeout would only have answered him 500 while Maya's promise went on holding R7.
- With the email fix, the hand-finished booking sent no confirmation: the process that held it is gone. A recovery job would have to send it.

## Step 6: ADR-007

- [ADR-007](../adr/adr-007-two-phase-commit.md): Context from R901 (Step 2); the Decision as the coordinator's order - the work, both PREPAREs, the decision row, both COMMIT PREPAREDs, then the email - and the rules around it (402/503 aborts, nothing undone after the decision, no-deposit requests commit alone, 10 prepared slots, how to finish a stuck promise); Consequences with our own 0.5 ms median and R114's 17.3 s stuck promise, and who watches `pg_prepared_xacts`; Rejected: one after the other, one database, a saga, and a JTA transaction manager.
- Different from the sheet's example: the email consequence is the one left after our fix (a hand-finished booking gets no email), not "queued before the commit".

## After P12b

- All seven checks passed: `max_prepared_transactions` 10 on db, the replica and payments; Nora's booking 201 R116 left the reservation, the payment and `commit`; Ali 402 with 100.00 left; with payments stopped a valid booking got 503 in 1.1 s and neither database changed; nothing prepared on either database; 36 checks green (`--rerun-tasks`); the three documents exist. The demo still matches the README and the race still gives R7 to one guest. All four services up.
- The folder matches the sheet's tree, with our differences: documents in `docs/adr/`, `docs/design/`, `docs/measurements/`; `build.gradle.kts` instead of `pom.xml`; and `api/AfterCommitNotifications.java` from the email fix, with its test (36 checks rather than 34 + our 1 earlier).
- P12c starts from this folder, with both databases.

# P12c design notes

## Step 1: the confirmation that is never sent

- Data reset first so the sheet's ids and balances hold: bookings, keys and decisions emptied, the id sequence back to R101, the payments deleted and the starting balances restored.
- No code changed. With `HOTEL_EMAIL_SECONDS=10`, Maya's booking got 201 R101 and `/stats` showed the email accepted but not completed; `kill -9` on the app ran no shutdown hook. After a restart `/stats` was 0 everywhere, R101 Confirmed and Maya at 260.00 - and nothing anywhere knew an email was owed ([outbox-trace.md](../measurements/outbox-trace.md)).
- P12b's email-after-commit fix does not cover this: it stops an email for a booking that was undone, not the loss of an email for a booking that was kept. Step 2's outbox keeps the fact in the booking's own transaction.

## Step 2: the outbox and the relay

- `outbox` and `emails` added to the end of `db/init.sql`; databases recreated with `docker compose down -v`.
- Tests first: `OutboxTests` (3) failed to compile, then passed. 38 green - the sheet's 37 is its 34 plus 3; ours is 36 plus 3, minus the email-after-commit test (below).
- New in `notifications/internal`: `Note` (the row as the relay and email service see it, its JSON payload read with Jackson), `OutboxNotificationSender` (an INSERT on the request's own session), `OutboxRelay` (publish, then mark; `FOR UPDATE SKIP LOCKED`; a 200 ms loop that says a failure once and retries every second), `RedisStreamBroker` (the sheet's given file: XADD, XREADGROUP from 0 then `>`, XACK), `EmailService` (`INSERT ... ON CONFLICT DO NOTHING RETURNING`, acknowledge after the commit).
- `BookingService` lost the try block around the confirmation: the note is part of the booking, so a note that cannot be written fails the booking. `BookingNotificationTests.a_failed_confirmation_keeps_the_booking` (P10's rule) became `a_confirmation_that_cannot_be_written_fails_the_booking`.
- Main: each request's `BookingService` gets `new OutboxNotificationSender(db)`; the relay and the email service each get their own one-connection hotel pool and their own fail-fast broker connection (`HOTEL_BROKER_PORT`, default 6380); `HOTEL_CRASH_BEFORE_MARK` halts between publish and mark. P10's queue, its drain on shutdown, `HOTEL_QUEUE_CAPACITY` and `HOTEL_WORKERS` are gone; `/stats`'s four notification counters stay 0.
- The fix after P12b Step 3 (`AfterCommitNotifications`, holding emails until the commit) is removed with its API test: the outbox gives the same guarantee by construction - a booking that aborts or rolls back takes its note with it.
- One change from the sheet: the search cache's connection gets the two-second command and connect timeouts but keeps Lettuce's own reconnecting. With `autoReconnect(false)` as in the sheet, nothing resets the cache's shared connection, so a cache restarted once would stay unreachable until the app restarted. Checked: searches answer 200 straight after `docker compose restart cache`.
- Both runs matched the sheet line for line ([outbox-trace.md](../measurements/outbox-trace.md), Step 2).

## Step 3: the booking as a saga

- `db/init.sql`: `rooms.in_service` (the front desk), `Pending` in the reservations status check and in the overlap constraint's `WHERE`, and `saga_runs`; the two-phase commit's `decisions` table removed. `db/payments.sql`: `accounts.closed` and `charges` (one decision per request id) in place of `payments`. Databases recreated.
- Tests first: the five `SagaTests` failed to compile, then passed. 41 green - the sheet's 40 is its 37 + 5 - 2; ours is 38 + 5 - 2.
- Payments: the card company copied in whole (`CardCompany`, `ChargeStatus`, `RefundStatus`, `InMemoryCardCompany`, `PostgresCardCompany`); `PaymentService` and both its implementations deleted.
- Rooms: `FrontDesk`, asked live, with an in-memory and a PostgreSQL implementation (a native query, never the cached entity).
- Reservations: `ReservationStatus` gains `PENDING` (and the table's words); a reservation is born Pending; `confirm` and `release` act only on Pending, the guest's `cancel` only on Confirmed; every overlap check counts Pending. `BookingService` lost the deposit and `reserve`, and gained `hold`, `canConfirm`, `confirm` (which writes the outbox note) and `release`. `IdempotencyStore.releaseFor` frees the key of a booking that was not made. `BookingResult` lost `notificationFailed`.
- `api/BookingSaga`: the orchestrator, with its states, outcomes, runs and the compare-and-set as each step's first write; `InMemorySagaLog` and `PostgresSagaLog`. `HotelApi`'s POST runs the saga and maps its answer (402, 409 RoomWithdrawn, 409 BookingInProgress with `Retry-After: 1`, 503 DepositUnconfirmed); the contract is 1.6.0.
- Main: one saga step = one hotel transaction (store, keys and saga_runs on one EntityManager); the card company on its own pool with a 2 s timeout; the search cache cleared after every step that held or let go of a room, a cache failure said and skipped. `TwoPhaseCommit`, its tests, its pools and `HOTEL_CRASH_BETWEEN_PHASES` deleted. The cancel keeps its own unit of work. The demo and the race book through the saga on an in-memory hotel (they now print `Booked R101`).
- Kept: `CommitCost` (`--commit-cost`) still measures P12b's two-phase commit on scratch tables of its own, so `max_prepared_transactions` stays in `docker-compose.yml`.
- Live: Maya 201 R101 (done, c-R101 charge 240.00, 260.00 left), Ali 402 R102 (compensated, c-R102 declined, 100.00) - the sheet's rows exactly. Also 409 Unavailable for an overlap and for a room out of service, 503 DepositUnconfirmed with the card company stopped (R103 left compensating for Step 4's recovery), and one booking and one charge for a key sent twice ([saga-trace.md](../measurements/saga-trace.md)).

## Step 4: when a later step is refused

- Test first: `ApiTests.a_repeat_while_the_booking_is_unfinished_is_told_to_wait` (a crash after the charge, then the same key: 409 BookingInProgress, `Retry-After: 1`), with a `newApp` overload that takes the after-charge hook. 42 green - the sheet's 41 plus one.
- Main: `HOTEL_CRASH_AFTER_CHARGE` halts right after the card company says Charged, before the run moves; and before the app takes a request, `saga.resumeUnfinished()` drives every run in room_reserved, charged or compensating on, printing `Recovery: R<n> was <found>, now <ended>.` It runs inside the bean method, so Spring Boot opens the port only afterwards (seen in the log: the Recovery line comes before "Tomcat started"). `Resumed`'s fields are now `found` and `ended`.
- Live: R103 (Nora, card closed, R8 out of service) recovered to stuck with the note, still one charge, Nora 260.00, R103 Cancelled; R104 (Maya, open card) recovered to compensated with a refund, Maya back at 260.00. The in-tray lists R103 alone ([saga-trace.md](../measurements/saga-trace.md), Step 4).
- Not done, as the sheet says: a timer that retries unfinished runs while the app is up - ADR-008 (Step 6) records it.

## Step 5: one counter per machine

- `db/init.sql`: `special_request` (1 to 200 characters, or NULL) and `version jsonb DEFAULT '{}'` on reservations, and the `clashes` table (one row per clash, `UNIQUE NULLS NOT DISTINCT`). Databases recreated. The three edits the sheet sends added to `docs/requests/` (`maya-late-checkout.json`, `maya-early-check-in.json`, `front-desk-extra-bed.json`).
- Tests first: four `VersionTests` and three special-request `ApiTests` failed to compile, then passed. The P12 read-back test now expects `"specialRequest":null,"version":{}` on the booking page. 49 green - the sheet's 48 plus one.
- Reservations: `Versions` (`compare`: same, older, newer, clash - a machine missing counts as 0; `advance`: every counter either side saw, then A + 1), `SpecialRequestState`, `SpecialRequestEdit`, `BookingService.editSpecialRequest` (FOR UPDATE, then compare: same or newer stored and counted, older refused unless it is the stored text again, a clash kept; a basedOn ahead on A refused). The store's three methods in both stores, and counted by `CountingReservationStore`. `Reservation` carries the request and its version.
- `ReservationRow` reads `special_request` and `version` but never writes them (`insertable = false, updatable = false`): only the edit writes them, in SQL on the row it locked, so a row loaded by a saga step cannot write an old copy back.
- API: `PUT /reservations/{id}/special-request` (body: `specialRequest`, `basedOn`), with 200, 400, 404, 409 VersionStale and 409 EditClash; the booking page shows `specialRequest` and `version`; contract 1.6.0 gains the PUT. The edit runs in the cancel's unit of work, which now also commits a 409 EditClash - its clashes row is the answer; every other refusal wrote nothing.
- Live: 200 `{"A":1}`, 409 VersionStale, 409 EditClash; R101 still "late checkout", the clashes table one row ([clash-report.md](../measurements/clash-report.md)). The tablet's edit sent twice is still one clash; the late checkout sent again answers 200; a basedOn of `{"A":5}` answers 400.

## Step 6: ADR-008

- If the hotel could keep its own money, I would move **the booking and its deposit** back inside one database: the reservation, the charge and the idempotency key in one transaction - no Pending, no `saga_runs`, no refund and no in-tray, and the exclusion constraint and the charge commit or roll back together.
- [ADR-008](../adr/adr-008-sagas-and-one-database.md) written with Status, Context, Decision, Consequences and Rejected, from our own runs (R101-R104, note 9002, the R101 clash); [ADR-007](../adr/adr-007-two-phase-commit.md) marked superseded. Our additions to the sheet's Rejected: sending the email in or right after the booking's transaction.

## After P12c

- `tools/Burst.java` (the sheet's "no queue to measure"): only its description changed. A burst now measures the saga, not a queue: 30 accepted, 0 rejected, slowest 142 ms, 0.4 s in all; the four notification counters on `GET /stats` are 0.
- The sheet's checks before leaving, on the stack from Step 5 plus that burst: 49 green (the sheet's 48 plus one); `SELECT count(*) FROM outbox WHERE NOT sent` 0, 31 notes and 31 emails rows, each note once; the in-tray empty (Step 4's stuck R103 lived in the databases Step 5 recreated, and is recorded in [saga-trace.md](../measurements/saga-trace.md)); every account adds up - 500 (Ali 100) minus charges plus refunds - none off; outbox-trace, saga-trace, clash-report and ADR-008 present.
- The folder matches the sheet's Java tree, with our usual differences: documents in `docs/adr/`, `docs/design/`, `docs/measurements/`; `build.gradle.kts` instead of `pom.xml`; and the extra test files `BookingNotificationTests`, `BookingServiceTestSupport` and `FakeNotificationSender`.
- P13 starts from this folder.

# P13 design notes

## Step 1: what runs, and who writes what

- Booked Maya's R7 on empty databases (`201`, R101) and read every store: 7 tables in the hotel database, 2 at the card company, one note in the broker, three kinds of key in the cache. The inventory is in [service-boundaries.md](service-boundaries.md).
- Our additions to the sheet's table: the cache's `availability:written-at` key (the P12 fix), and a fifth writer to the hotel database - the hourly thread that deletes idempotency keys older than 24 h (the fix after P11).
- In the code, `saga_runs` is written from `api/` and the outbox row from the Notifications module, both inside the booking's transaction; `emails` is written only by the email service.

## Step 2: one change, three ways

- Followed two changes through a monolith, our modular monolith and microservices, in [service-boundaries.md](service-boundaries.md): the weekly email rewrite and the monthly overlap rule.
- Only the email change gains from a separate program; the overlap rule restarts the bookings in all three ways, because it lives in the part that takes them.
- Found in our code: an email change that needs new data also changes the note's payload, which the saga writes - the note is the contract between the two teams.

## Step 3: who owns what

- Added the page "Service boundaries" to `docs/diagrams.drawio`: the booking team's three capabilities and the marketing team's one, the card company reached by a call, the broker by events, and `emails` marked red in the booking team's database with a line to where it belongs.
- Owners table in [service-boundaries.md](service-boundaries.md). Our additions: the saga lives in `api/`, outside the four modules; `CardCompany`'s Postgres implementation is our stand-in for the other company; and the architecture tests guard packages, not tables, so nothing yet stops another module from writing `emails`.

## Step 4: call or event

- Broker stopped: R102 `201` in 0.018 s, note 9002 unsent until about 2 s after the broker came back, then emailed. Card company stopped: R103 `503 DepositUnconfirmed` in 4.0 s, Cancelled at once, `compensating` until the app restarted and voided `c-R103`. Recorded in [service-boundaries.md](service-boundaries.md).
- Ours took 4.0 s, not the sheet's 6: the payments pool waits 2 s for a connection (`Main`), once for the charge and once for the refund the saga tries straight after.
- The in-tray is empty after the restart; Nora's balance 260.00, one charge (R102) and one void (R103).

## Step 5: the scorecard

- S7 (release independence: 0 restarts of the booking API for an email change) added to [quality-scenarios.md](quality-scenarios.md); today it fails.
- [scorecard.md](scorecard.md): all three columns scored S1-S7 with a reason in every cell, from a stated plan of 4 email changes and 1 booking-rule change a month. Totals: stay −1, Payments out −4, Notifications out 0. Notifications out wins on S7 and S3 and loses S4 and S6.
- S3 used the Step 4 evidence: the broker is already outside the booking's failure domain, so the split's gain on S3 is only the process (a crash in the email loop), not the broker.
- Found while checking the cost table: with the search cache stopped, a booking that succeeded (R105: Confirmed, charged, note 9003 emailed) answered `500` after 6.1 s. `HotelApi` calls `noteWrite()` and `cache.invalidate()` after a 201 without the guard the saga's `roomsChanged` has, and the Lettuce `RedisCommandTimeoutException` is not one of the three types that guard catches anyway. Recorded in the scorecard and in [service-boundaries.md](service-boundaries.md); not fixed - P13 changes no code. To fix after P13: guard every cache call on the booking path, and keep a down cache from adding 2 s per call.

## Step 6: ADR-009

- Before the notification service could be released alone, the two teams would first have to agree on **the note as a contract**: its fields (reservation id, guest email, room, check-in, check-out), which team may add one, and that none is renamed or removed without both - checked by a contract test on each side.
- [ADR-009](../adr/adr-009-notifications-service.md) follows the scorecard: Notifications out, everything else in one app; worse on S4 and S6 and on the note contract; reversed if email changes fall to 1 a month or fewer. [ADR-001](../adr/adr-001-modular-monolith.md) now points to it.

# Fixes after P13

- **A stopped search cache no longer turns a made booking into a `500`** (found in P13 Step 5, R105). `AvailabilityCache` now guards every command itself: a failed read is a miss, a failed write is skipped, and after one failure the cache is left alone for 5 s, so a stopped cache costs one wait (up to 2 s), not one per call. The saga's own guard in `Main` is gone - it was the only one, and it caught three exception types; the cache now catches `DataAccessException`, which they all extend. The search was broken the same way and is fixed with it.
- Test first: `ApiTests.a_stopped_search_cache_changes_no_answer` failed on its first search (`QueryTimeoutException`), then passed - search, book, search, cancel, search all answer as with the cache up, and the cache is tried once. 51 checks green, 0 compiler or doclint warnings.
- Live, with `docker compose stop cache`: search `200` in 0.004 s, Guest2's R106 `201` in 0.05 s (R105 had been `500` after 6.1 s), cancel `204`, note 9004 emailed; "Search cache: not answering" once, and "answering again" after `docker compose start cache`. The cache restarted with its saved entries, so for up to 30 s a search can still read a copy from before the outage - ADR-002's limit, unchanged.
