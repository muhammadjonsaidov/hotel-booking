# The booking as a saga

The deposit is taken by a card company now - the payments database, playing another company's system that commits every charge and refund at once and never holds a transaction open for the hotel. So a booking is three commits, each with its progress in `saga_runs`: **hold** (the reservation Pending, which holds the room, and its run `room_reserved` with the request id `c-R<n>` made once), **charge** (the card company takes 120 EUR a night under that id), **confirm** (the run `done`, the reservation Confirmed and the outbox note - one transaction). Each step after the first starts with a compare-and-set on the run's state. Databases recreated first (`docker compose down -v`), so the ids are the sheet's.

## Step 3: hold, charge, confirm

| Booking | What happened | saga_runs | Card company |
|---|---|---|---|
| R101, Maya, R7 12-14 Nov | 201 | done, Booked | c-R101 charge 240.00 |
| R102, Ali, R7 25-27 Nov | 402: 100 on his card | compensated, DepositDeclined | c-R102 declined 0.00 |

- Ali's reservation is Cancelled, written in the same transaction as the decision "not booked" - the room did not wait. Maya has 260.00 and Ali still 100.00. Maya's confirmation went the outbox way: note 9001, `Email for R101 sent (note 9001).`
- The other answers, tried on the same run:

| Tried | Answer | Hotel database | Card company |
|---|---|---|---|
| Omar, R7 13-15 Nov (overlaps R101) | 409 Unavailable, in 5 ms | nothing written | nothing |
| R8 out of service (`UPDATE rooms SET in_service = false`), Nora R8 14-16 Nov | 409 Unavailable, in 3 ms | nothing written | nothing |
| R8 back in service, the card company stopped, Nora R8 14-16 Nov | 503 DepositUnconfirmed, in 4.0 s (the charge and the refund each gave up after 2 s) | R103 Cancelled; run compensating, refund_request r-R103 - waiting for the next start to try the refund again | nothing - the charge never arrived |
| Omar, R8 20-22 Nov, twice with `Idempotency-Key: omar-r8-20` | 201 R104, then 201 R104 again | one reservation, run done, the key pointing at R104 | c-R104 charge 240.00, once; Omar 260.00 |

- The lecture undid a saga newest first (refund, then cancel). Here the cancel comes first, in the very transaction that decides "not booked": the reservation and the run share a database, so letting the room go cannot fail apart from the decision, while the refund goes to another company, may take a while and may be refused.

| Answer | Hotel database | Card company |
|---|---|---|
| 201 | Confirmed; run done; the confirmation note | One charge |
| 402 DepositDeclined | Cancelled; run compensated | A declined record, nothing taken |
| 409 Unavailable, at once | Nothing: the room was booked or out of service before anything was written | Nothing |
| 409 RoomWithdrawn | Cancelled; run compensating, then compensated (or stuck) | A charge, then its refund |
| 503 DepositUnconfirmed | Cancelled; run compensating until the app next starts and the card company answers | Nothing - or a charge that a void or a refund puts right |
| 409 BookingInProgress | A repeat of a booking still being made: send it again in a moment | - |

## Step 4: a later step refused

Databases recreated and Step 3's two bookings made again (Maya R101 201, Ali R102 402), so Nora's booking is R103. Our `docs/requests/nora-r8.json` is R8 14-16 November (the sheet's says 20-22), so the overlap typed by hand below is 15-17 November.

- **The app dies after the charge.** Started with `HOTEL_CRASH_AFTER_CHARGE=1`, Nora's `nora-r8.json` got no answer at all (curl: empty reply, exit 52 - macOS's "Connection was reset"); the app's last line was `HOTEL_CRASH_AFTER_CHARGE: c-R103 is charged and the run still says room_reserved - stopping now.` Left behind: the card company's `c-R103 | charge | 240.00` and Nora at 260.00, the run `R103 | room_reserved | c-R103` with no outcome, and R103 **Pending**.
- **Pending holds the room, with no app running.** An overlapping booking of R8 (15-17 November) typed in psql was refused: `conflicting key value violates exclusion constraint "reservations_no_overlap"`.
- **Two things break.** `UPDATE rooms SET in_service = false WHERE number = 'R8'` (a burst pipe) and `UPDATE accounts SET closed = true WHERE guest_email = 'nora@example.com'` on the card company.
- **The restart carries R103 on.** Started normally, its first line - before Tomcat opened the port - was `Recovery: R103 was room_reserved, now stuck.` The charge was asked again under the same id c-R103 and answered from the card company's record: `charges` still has one c-R103 row and Nora still 260.00. The front desk refused R8, so in one transaction the run went to compensating with outcome RoomWithdrawn and R103 became Cancelled - the room did not wait for the money. The refund r-R103 was refused because the card is closed, so the run is `stuck` with the note `refund r-R103 refused: the card is closed`.
- **The in-tray** (`SELECT reservation_id, state, outcome, note FROM saga_runs WHERE state NOT IN ('done', 'compensated')`) lists R103 alone, with that note.
- **The same crash with an open card.** R8 back in service, Maya booked `maya-r8.json` with the crash switch: c-R104 charged, Maya down to 20.00, no answer. R8 taken out of service, the app started: `Recovery: R104 was room_reserved, now compensated.` The card company holds `c-R104 charge 240.00` and `r-R104 refund 240.00`, Maya is back at 260.00, R104 is Cancelled, and the in-tray is unchanged.

**What Nora is owed, and who has to pay it.** Nora is owed 240.00: the card company took it under c-R103 for a booking the hotel could not make (R103 Cancelled, RoomWithdrawn), and it cannot give it back to a closed card - asking again will not change that, so nothing automatic will ever pay it. A person at the hotel has to, some other way (a bank transfer, a new card), from the in-tray, and then close the run by hand. No second charge happened at any point: the request id was made once, in the first step, and every retry sent the same one.

| Run | Ends as | Who finishes it |
|---|---|---|
| The card is declined (R102) | compensated | The saga, at once: nothing was taken |
| The room goes out of service, card open (R104) | compensated, with a refund | The saga - here the recovery at start: the room let go, then the money given back |
| The room goes out of service, card closed (R103) | stuck | A person, from the in-tray: the 240 is owed and nothing automatic will pay it |

Recovery runs only when the app starts, so a refund the card company could not be reached for waits until then - which is why the in-tray lists every run nobody is driving (any state but done and compensated), not only the stuck ones.
