# ADR-009: Notifications becomes its own service; everything else stays in one app

## Status

Accepted (P13), 20 December 2026. Builds on [ADR-008](adr-008-sagas-and-one-database.md) and answers the "Revisit when" of [ADR-001](adr-001-modular-monolith.md) for one module: Rooms, Reservations and Payments stay a modular monolith. Decided from [the scorecard](../design/scorecard.md) and the evidence in [service-boundaries.md](../design/service-boundaries.md); built in P17, after P14 makes Notifications a clean module.

## Context

- **Two speeds.** The marketing team plans to change the confirmation email every week; the booking rules change about once a month. Both numbers are the hotel's plan (4 email changes and 1 booking-rule change a month), not measurements.
- **Every release is the whole app.** The API, the saga, the relay and the email service are one process. Counted from the plan: 5 restarts of the booking API a month, 4 of them for emails. S7 (0 booking-API restarts for an email change) fails today.
- **The email service already stands apart.** It gets everything it needs from one event, the note on the broker: reservation id, guest email, room, check-in and check-out. It reads nothing else of the booking's. It writes one table, `emails`, which sits in the booking team's database - the only table on the wrong side of the line (Step 3).
- **An event already keeps it out of the booking's failure domain.** With the broker stopped, Nora's R102 was answered `201` in 0.018 s, and note 9002 was emailed about 2 s after the broker came back (Step 4). What still couples the two is the process: a crash, a memory leak or a bad release of the email code stops the bookings with it.
- **Payments is a call.** With the card company stopped, R103 was answered `503 DepositUnconfirmed` after 4.0 s and Cancelled; its refund waited for the next start (Step 4). Its rules change rarely.
- **Scored against S1-S7:** stay one app −1, take Payments out −4, take Notifications out 0 (+S3, +S7, −S4, −S6).

## Decision

Take Notifications out of the app as its own program, the **notification service**, with its own database holding `emails`. It keeps reading the note from the broker's `notes` stream and recording each note id before it sends, as since P12c.

The outbox and the relay **stay with the booking**: the note must commit in the same transaction as the reservation, or the email owed after a crash is lost again (P12c Step 1).

Rooms, Reservations and Payments stay in one app, as ADR-001 decided.

## Consequences

- An email change is released without restarting the booking API: 1 booking-app restart a month instead of 5 (counted from the plan). S7 passes.
- A crash, leak or bad release of the email code no longer stops bookings (S3). A booking still waits on the same two systems: the hotel database and the card company.
- **Worse:** one more program and one more database to run, update, back up and watch, running all day for about one note per booking (S6), and one more program on the network holding guests' email addresses (S4).
- **Worse:** the note's fields - reservation id, guest email, room, check-in, check-out - become a contract between two teams. Renaming or removing one needs both teams; a contract test on each side checks the note on every release.
- The notification service can no longer join `emails` with `reservations`: anything an email needs about a booking must travel in the note. An SMS, for example, needs a phone number the note does not carry today - adding it is a change to the contract, not only to the notification service.
- Not changed by this decision: with the search cache stopped, a made booking is answered `500` (R105, Step 5). That is a bug in the booking app's after-commit cache writes, and it is fixed there, whichever way the boundary is drawn.

## Rejected

- **Taking Payments out:** one more program on the one path the booking waits for (S3 worse - the call already fails the booking when its far side is down), one more program handling money (S4), and no release benefit, because Payments is not what changes weekly. Scored −4.
- **Every module its own service:** four programs and four databases to buy independent releases nobody has asked for. The booking rule would cross the network: the in-service check of the room (Rooms) and the reservation (Reservations) are decided together today, and would become a call.
- **Staying one app:** 4 of every 5 booking-app releases would be for emails, and each needs both teams to agree on the day. Scored −1; it is the right answer only if the plan changes (below).

## What would change our mind

- **Email changes fall from 4 a month to 1 or fewer.** S7's gain shrinks from 4 avoided restarts to at most 1, while the cost stays one program and one database: stay one app.
- **One developer runs everything.** A second program and its contract cost more than the restarts they save.
- **Payments starts changing weekly** - a new card company, new deposit rules - or the booking needs to scale apart from the money: score Payments again.
