# Service boundaries

## What runs today

Found by booking once on empty databases (Maya, R7, 12-14 November, no Idempotency-Key: `201`, R101, Confirmed) and then asking each store what it holds. Read on 20 December 2026.

| Store | Runs where | Tables or keys | Written by |
|---|---|---|---|
| Hotel app | one process, port 5080 (`java -jar build/libs/hotel-booking-1.0-SNAPSHOT.jar`) | nothing of its own: it keeps no data between restarts | - |
| db: hotel database | Docker, port 5432 | `reservations` | the saga (holds R101 as Pending, then confirms it; cancels it when a later step fails) and the API (cancel, special-request edit) |
| | | `saga_runs` | the saga, one row per booking: `done Booked c-R101 240.00` |
| | | `idempotency_keys` | the saga's hold step claims the key; compensation frees it; an hourly cleanup thread in the app deletes keys older than 24 h. Empty for R101, which was sent without a key |
| | | `outbox` | the saga writes note 9001 in its confirming transaction (through Notifications' `OutboxNotificationSender`); the relay marks it `sent` |
| | | `emails` | the email service: note 9001 for R101, 0.15 s after the note was written |
| | | `clashes` | the API, when two edits of a special request clash (0 rows today) |
| | | `rooms` | `db/init.sql`; the front desk sets `in_service` by hand (R7, R8) |
| replica | Docker, port 5433 | a copy of db: R101 Confirmed was already there | PostgreSQL itself, by streaming replication |
| payments: the card company | Docker, port 5434 | `accounts`, `charges` | the card company, when the saga asks: `c-R101 charge 240.00`, Maya's balance 500 to 260.00 |
| cache | Docker, port 6379 | copies of search answers (30 s); `availability:version` (3 after R101); `availability:written-at` | the API: an answer on a miss; the version and the written-at time on every booking and cancel |
| broker | Docker, port 6380 | the stream `notes`: one entry, note 9001, `BookingConfirmed`, R101 | the relay |

Four parts of one program write to the hotel database: the API, the saga, the relay and the email service - five with the key-cleanup thread. Only `emails` belongs to none of the booking's parts: the email service is the one writer whose work does not have to happen for a booking to be made.
