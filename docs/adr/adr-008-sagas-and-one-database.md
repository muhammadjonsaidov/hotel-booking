# ADR-008: Which of the hotel's jobs are sagas, and which stay inside one database

## Status

Accepted (P12c), 11 December 2026. Supersedes [ADR-007](adr-007-two-phase-commit.md).

Keeps ADR-003 (the booking rule in the hotel database), ADR-005 (the idempotency key in the booking's transaction) and ADR-006 (reads on the replica). Replaces ADR-004's queue in memory with the outbox below.

## Context

Two things changed in P12c.

**The money moved out of reach.** From P12c the deposit is taken by a card company (`payments`, port 5434), not by a second database of our own. It is another company's system: it commits every charge and refund the moment it is asked, and it offers exactly two calls - charge and refund - each carrying a request id the hotel makes. It will never hold a transaction open for us or join one, so ADR-007's two-phase commit cannot include it. P12b proved two-phase commit works; it does not work with a system that is not ours.

**An email was lost for good.** In Step 1 ([outbox-trace.md](../measurements/outbox-trace.md)) Maya's booking R101 committed, the app was killed with `kill -9` while her confirmation sat in the queue in memory, and after the restart nothing anywhere knew an email was owed. The booking was durable; the promise to tell her about it was not.

## Decision

| Job | Decided | How |
|---|---|---|
| A room is never sold twice | Inside one database | The exclusion constraint `reservations_no_overlap`, over Pending and Confirmed rows: a booking still being made holds its room too. |
| A booking and its deposit | A saga | Hold (Pending, run `room_reserved`), charge `c-R<n>` at the card company, confirm (`done`, Confirmed); its progress in `saga_runs`. |
| The confirmation email | The outbox | A row in `outbox`, written in the confirming transaction; a relay publishes it to the broker's `notes` stream; the email service records each note id in `emails`. |
| A cancel | Inside one database | One status change in one transaction; the deposit is not given back (ADR-007's rule, kept). |
| The guest's special request | Version vectors | One counter per machine (the app is A, the front desk's offline tablet B); an edit that missed a change is refused, two that never saw each other are both kept in `clashes`. Never decided by a clock. |

How the saga is run:

- **The app orchestrates it.** `BookingSaga` owns the question "is this booking finished?". Each step commits on its own system at once, and the step's new state is written in the same hotel transaction as the step's own change, with a compare-and-set on the old state as the first write - two drivers of one run cannot both move it.
- **A request id is made once and sent unchanged on every retry.** `c-R<n>` is chosen in the first step and stored in the run; the card company answers an id it has seen from its own record, so a retry never charges twice (R103 below: asked again at restart, still one `c-R103` row).
- **When a later step is refused, the room does not wait for the money.** The transaction that decides "not booked" also cancels the reservation, frees the room and frees the Idempotency-Key. Only the refund `r-R<n>` follows; the run ends `compensated`, or `stuck` when the card company refuses it.
- **Before the app takes a request, it drives every unfinished run on** from its state (`room_reserved`, `charged`, `compensating`) and prints `Recovery: R<n> was …, now ….`
- **A run nobody is driving is in the in-tray**, which a person reads every day:
  `SELECT reservation_id, state, outcome, note FROM saga_runs WHERE state NOT IN ('done', 'compensated');`
- **The relay publishes a note before it marks it sent; the email service skips a note id it has already recorded.** A note can be delivered twice, but it is recorded once. The email itself goes out twice only if its record fails to commit after the send - the service stopping, or the database failing, in between.

What we saw ([saga-trace.md](../measurements/saga-trace.md), [outbox-trace.md](../measurements/outbox-trace.md)):

| Run | Ends as | Who finishes it |
|---|---|---|
| Maya, R101 | done, charged 240 | The saga, in one request (201) |
| Ali, R102, card declined | compensated, nothing taken | The saga, at once (402) |
| Card company down, R103 in Step 3 | compensating, then on at the next start | Recovery (503 DepositUnconfirmed after 4.0 s) |
| Maya, R104, app killed after the charge, room withdrawn | compensated: charged and refunded 240 | Recovery at start |
| Nora, R103, app killed after the charge, room withdrawn, card closed | stuck, 240 owed | A person, from the in-tray |
| Email 9002, app killed before the relay marked it | delivered twice, sent once | The email service's record |

## Consequences

- **A booking is visibly half-made while its saga runs:** Pending in the database, and holding the room even when no app is running (Step 4: a hand-typed overlap on R8 was refused while R103 was Pending). Every question "is this room free?" has to count Pending as taken - the database enforces it, but it does not know what Pending means.
- **A guest's statement can show a charge and a refund** for a booking that was never confirmed (Maya: c-R104 240, r-R104 240). Cancelled now also means "never confirmed".
- **A stuck run needs a person.** Nora is owed 240 that cannot go back to a closed card; nothing automatic will pay it, and someone has to read the in-tray.
- **Recovery happens only when the app starts**, however long it was down; a refund the card company could not be reached for waits until then. A real orchestrator would also retry on a timer - not built here.
- **`outbox` and `emails` grow with every booking**, and nothing deletes from them. An `emails` row must outlive every possible repeat of its note: delete it too early and duplicate emails come back.
- **The broker is a second Redis (port 6380) that writes every note to disk** (`appendfsync always`). The email waits for it; the booking does not - with the broker stopped, Maya still got 201 and her note waited unsent.
- **The queue in memory is gone**, and with it its settings; the four notification counters on `GET /stats` stay 0.
- **Contract 1.6.0 changes what clients see:** a repeat sent while its booking is still being made answers 409 BookingInProgress with `Retry-After: 1`, where P11 waited and answered 201; 402, 409 RoomWithdrawn and 503 DepositUnconfirmed leave a Cancelled reservation, and 409 and 503 can leave a charge and a refund; `notificationFailed` is always false. A special-request edit can answer 409 VersionStale or 409 EditClash.

## Rejected

- **Two-phase commit with the card company.** Not because it is worse - P12b showed it keeps both sides together - but because the card company is not ours: it does not speak `PREPARE TRANSACTION`, and would not let the hotel hold its locks for us if it did.
- **A choreographed saga**, each module reacting to the last one's event. Nobody would own the question "is this booking finished?", and the hotel's booking is a process with a name, a state per run and an in-tray. Orchestration keeps all of that in one class and one table.
- **Keeping the confirmation in a queue in memory** (ADR-004). An email is owed only as long as the process lives - Step 1 lost Maya's.
- **Sending the email from the booking's transaction directly**, or after its commit. The first holds the transaction open on a mail server; the second is Step 1 again, with a smaller gap.
- **Last write wins on the special request.** A clock - the tablet's 200 ms fast - would have kept "extra bed" and dropped "late checkout" without an error or a log line ([clash-report.md](../measurements/clash-report.md)).
