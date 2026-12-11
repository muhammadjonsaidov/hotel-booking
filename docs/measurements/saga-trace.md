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
