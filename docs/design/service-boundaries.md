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

## One change, three ways

### Marketing rewrites the confirmation email (weekly)

| What happens | Monolith | Modular monolith (today) | Microservices |
| --- | --- | --- | --- |
| Which code changes | The email code, and anything else that touches it - nothing stops other code from calling it | Only the Notifications module; the checks prove nothing else uses its insides | Only the notification service |
| What is released | The whole app | The whole app | The notification service alone |
| What restarts | The API, the saga, the relay, the email loop | The same: they are one process | The notification service; bookings keep running |
| Who must agree on the day | Everybody | The booking team and marketing | Marketing alone |
| What a mistake can stop | Anything | Anything that brings the process down | Emails, which can wait (Step 4) |

In our app the email is sent by `notifications/internal/EmailNotificationSender`, called from `EmailService` - a simulated sender with no wording yet, so a real one would be written there. A new wording touches only those files. A spa link that needs data the note does not carry (today: room, dates, guest email, reservation id) would also change the note's payload, which the saga writes - then the booking team is in the change after all.

### The booking team changes the rule for overlapping stays (monthly)

| What happens | Monolith | Modular monolith (today) | Microservices |
| --- | --- | --- | --- |
| Which code changes | The booking code, and any other code that checks dates on its own - nothing shows where that is | The Reservations module (`BookingService`, `DateRange`, both stores) and the `reservations_no_overlap` constraint in `db/init.sql` and the running database | The reservation service and its own database's constraint |
| What is released | The whole app | The whole app | The reservation service alone |
| What restarts | Everything: the API, the saga, the relay, the email loop | The same: they are one process | The reservation service - which is the part that takes bookings, so bookings stop for the restart anyway; emails and the card company keep running |
| Who must agree on the day | Everybody | The booking team and marketing | The booking team alone |
| What a mistake can stop | Anything | Anything that brings the process down | Bookings - the very thing the change is about, in every way |

Microservices help the email change only: it lives in a part the booking does not need in order to finish, so a separate program spares the bookings a restart every week. The overlap rule lives in the part that takes bookings, so the bookings restart in all three ways, and splitting spares only the email loop - once a month.

## Who owns what

Drawn on the page "Service boundaries" in [diagrams.drawio](../diagrams.drawio). The booking team owns everything a booking needs in order to finish; the marketing team owns what the guest is told and when.

| Capability | Module | Owner | Data it owns | What it needs from others | How it gets it |
|---|---|---|---|---|---|
| Sell each room once | Rooms, Reservations (and the saga in `api/`) | booking team | rooms, reservations, saga_runs, idempotency_keys, clashes | the deposit | a call, in the same process, to Payments |
| Take and refund deposits | Payments (`CardCompany`) | booking team | none of its own: the card company keeps accounts and charges; saga_runs keeps `c-R<n>` and `r-R<n>` | the guest's money | a call to the card company, waiting for its answer |
| Remember that an email is owed | the outbox and its relay (code in `notifications/internal`) | booking team | outbox | - | the saga writes the note in the transaction that confirms the booking |
| Tell the guest | Notifications (`EmailService`) | marketing team | emails | the guest's email, the room and the dates | an event: the note on the broker's `notes` stream |

On the wrong side of the line: `emails`. The email service writes it, but it sits in the booking team's database, next to `reservations`. Nothing in the code stops either side from reading or changing the other's tables: the three architecture tests guard packages, not tables.

The outbox is the booking team's even though its code lives in Notifications: it has to commit with the reservation, or the email owed after a crash is lost again (P12c Step 1).

## What fails with what

Both failures caused on the running app, 20 December 2026. Our request files book 14-16 November, not the sheet's 20-22.

- **Broker stopped (an event):** Nora's booking of R8, R102, was answered `201` Confirmed in 0.018 s. Note 9002 waited unsent in the outbox while the relay and the email service printed "the broker did not answer - trying again every second". About 2 s after `docker compose start broker` the relay published it, marked it sent, and the email service recorded it ("Email for R102 sent (note 9002)"). The broker is **not** in the booking's failure domain: the email's failure stayed on its side of the line.
- **Card company stopped (a call):** her second booking, R7 as R103, was answered `503 DepositUnconfirmed` after 4.0 s - two 2-second waits for a payments connection, one for the charge `c-R103` and one for the refund `r-R103` the saga tries straight after. R103 was Cancelled at once (R7 was free again in the search) and its run left `compensating`. Starting the card company changed nothing; restarting the app printed `Recovery: R103 was compensating, now compensated.`, and the card company now holds `c-R103` as a `void` of 0.00 - Nora's balance is 260.00, the deposit for R102 only. Because the booking waits for its answer, the card company **is** in the booking's failure domain.

| Crossing | Kind | Far side down | The booking | The guest is told |
| --- | --- | --- | --- | --- |
| booking -> email | event | broker stopped | R102 Confirmed; note 9002 unsent in the outbox | `201` in 0.018 s; the email about 2 s after the broker came back |
| booking -> card company | call | card company stopped | R103 Cancelled at once; the refund owed until the next start | `503 DepositUnconfirmed` after 4.0 s |
| booking -> search cache (found in Step 5) | call, after the commit | cache stopped | R105 Confirmed, charged and emailed | `500 Internal Server Error` after 6.1 s - a made booking reported as failed |

A third failure, found while checking the scorecard (Step 5): with the search cache stopped, R105 was Confirmed, charged and emailed, and the guest was told `500` after 6.1 s. The cache was meant to sit outside the booking's failure domain ("the search cache never decides a booking"), but the API's after-commit cache writes are not guarded, so it sits inside it. Fixed after P13: with the cache stopped, R106 was answered `201` in 0.05 s.
