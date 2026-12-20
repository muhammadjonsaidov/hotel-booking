# Scorecard: what to take out of the hotel app

Plan for next month (an assumption): 4 email changes (marketing, weekly) and 1 booking-rule change (the booking team, monthly).

**+** the choice helps the scenario, **0** it changes nothing, **−** it makes it worse - each against [S1-S7](quality-scenarios.md), with the app as P12c left it as the starting point.

| Scenario | Stay one app | Take Payments out | Take Notifications out |
|---|---|---|---|
| S1 · Performance | 0 The cached search answers as today (p95 2.4 ms in P08); nothing on its path moves. | 0 Search touches neither payments nor emails. | 0 Search touches neither payments nor emails. |
| S2 · Data integrity | 0 `reservations_no_overlap` keeps every booking honest in one database. | 0 The exclusion constraint stays in the hotel database. | 0 The constraint stays in the hotel database; the email service never writes a reservation. |
| S3 · Availability | 0 A stopped broker already leaves bookings untouched (Step 4: R102 `201` in 0.018 s) - but a crash or out-of-memory in the email loop still takes the API down with it, and a stopped search cache turns a made booking into a `500` (below). | − A booking would wait on one more program: the payments service, then the card company (Step 4: the call already costs a `503` after 4.0 s when the far side is down). | + Bookings keep the Step 4 result, and the email service's own crashes, leaks or bad releases can no longer stop them. A booking waits on the same two systems as today. |
| S4 · Security | 0 One program, reached only on port 5080; no new door. | − One more program on the network to protect - and it handles money. | − One more program on the network, holding guests' email addresses; the note on the broker needs protecting as a contract between two programs. |
| S5 · Modifiability | 0 An SMS sender is added next to the email sender; `BookingService` is untouched (already true since P04). | 0 SMS confirmations do not touch payments. | 0 The SMS sender goes into the notification service; still 0 edits to `BookingService` and 2 files - as long as the note already carries what an SMS needs. |
| S6 · Sustainability | 0 One JVM and one hotel database, running all day. | − One more program running all day for one call per booking. | − One more program and one more database running all day for about one note per booking. |
| S7 · Release | − Every email change restarts the booking app: 4 restarts a month the bookings did not need. | − Email changes still restart the booking app: Payments is not what changes weekly. | + An email change restarts only the notification service: 0 restarts of the booking API for 4 email changes. |

| Cost (counted from the plan) | Stay one app | Take Payments out | Take Notifications out |
|---|---|---|---|
| Restarts of the booking app a month | 5: 4 email + 1 booking-rule | 5 | 1: the booking-rule change only |
| Programs to start, update and watch | 1 | 2 | 2 |
| Hotel databases to run and back up | 1 (plus its replica) | 1 or 2 | 2: the hotel database (plus its replica) and the notification service's own, holding `emails` |
| Programs a booking waits on | 2: hotel database, card company - 3 in our app today, with the search cache (below) | 3: + the payments service | 2: unchanged |
| New contracts between the hotel's own programs, each with its own tests | 0 | 1: charge and refund | 1: the note (event, room, dates, guest email, reservation id) |

Checked against our app: the counts match the sheet's except one. The broker is rightly not counted: Step 4 showed the booking does not wait for it. The **search cache is**, and the sheet does not count it. With the cache stopped, a booking for a guest who could pay (R105, R7, 1-3 December) was Confirmed, charged and emailed (note 9003) - and answered `500 Internal Server Error` after 6.1 s: the saga waits up to 2 s on each of its two cache bumps (caught and logged), then the API's own after-commit cache writes time out uncaught (`RedisCommandTimeoutException`). A declined booking (Ali, R104) took 4.1 s for the same reason. So today the search cache is in the booking's failure domain - a bug from P12, not a boundary choice, and none of the three choices fixes it; fixed after P13: the cache now skips itself when it does not answer, and a booking answers 201 with it stopped.

Totals: Stay one app −1, Take Payments out −4, Take Notifications out 0 (+2, −2).

Winner: **take Notifications out** - it wins on S7 (0 instead of 4 booking restarts a month) and S3 (the email service's failures leave bookings alone), and pays for it on S4 and S6 with one more program and one more database. The win rests on the plan: with one email change a month instead of four, S7's gain shrinks to one restart and staying one app would win on cost. Taking Payments out wins nothing: it adds a program to the one path that already fails with its far side.
