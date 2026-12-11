# ADR-007: A booking and its deposit commit together, with two-phase commit

## Status

Superseded by [ADR-008](adr-008-sagas-and-one-database.md) (P12c): the deposit is now taken by a card company that cannot join a two-phase commit, so a booking and its deposit are a saga.

Was: Accepted (P12b), 11 December 2026

Keeps ADR-003 (the booking rule in the hotel database), ADR-005 (the idempotency key in the booking's transaction) and ADR-006 (reads on the replica) unchanged; supersedes nothing.

## Context

From P12b a booking takes a deposit of 120 EUR a night from the guest's account. The accounts are in a second PostgreSQL - the payments database (`payments`, port 5434) - which stands for a separate system and commits on its own. One booking now changes two databases, and no single COMMIT covers both.

Committing them one after the other leaves a moment in which half the job is done. P12b Step 2 played the app by hand in two psql sessions (`docs/measurements/two-databases.md`): the hotel database committed Omar's booking **R901**, the session on payments ended before its COMMIT, and payments rolled the deposit back. R901 was Confirmed, nobody had paid, Omar still had 500.00 - and nothing anywhere recorded that the two belonged together, so nothing would ever finish or undo it. The only repair was a person noticing and deleting R901. No ordering of the two COMMITs removes that moment.

## Decision

The app is the coordinator. A booking that took a deposit is committed with two-phase commit (`api/TwoPhaseCommit`), in this order:

1. **The work.** `BookingService` takes the deposit first - a conditional `UPDATE accounts ... WHERE balance >= amount` and the payment row, in the request's own payments transaction - then saves the booking in the request's hotel transaction, as since P09. Neither is committed.
2. **Phase one: everybody promises.** `PREPARE TRANSACTION 'booking-R<n>'` on the hotel database, then `PREPARE TRANSACTION 'payment-R<n>'` on payments, each on the connection that holds the request's transaction.
3. **The decision.** `INSERT INTO decisions (reservation_id, decision) VALUES ('R<n>', 'commit')` in the hotel database, in a transaction of its own on the coordinator's own pool, committed before anybody is told. From this line on the booking will happen.
4. **Phase two: everybody is told.** `COMMIT PREPARED 'booking-R<n>'`, then `COMMIT PREPARED 'payment-R<n>'`, on the coordinator's own small pools (`hotel-commits`, `payments-commits`, two connections each): `COMMIT PREPARED` may not run inside a transaction block, and it must never wait for a connection a request is holding.
5. **Then the email.** The confirmation is handed to the queue only after the commit went through (`api/AfterCommitNotifications`).

And these rules around it:

- **A no means abort, and nothing is booked.** A guest who cannot pay is refused before anybody promises: `402 DepositDeclined`. A payments database that does not answer (2 s connection timeout) gives `503 NotBooked` before anybody promises. A PREPARE that fails - an error, a database gone, all ten prepared-transaction slots taken - makes the coordinator write `abort` and `ROLLBACK PREPARED` everything it asked, then answer `503 NotBooked`. A participant that PostgreSQL answered "no" out loud is not rolled back by name, because that name may belong to somebody else's job.
- **Nothing is undone after the decision.** A `COMMIT PREPARED` that fails is printed as "Not finished" and finished later, by hand - never rolled back - and the guest is still told 201. A decision that cannot be written leaves both prepared and answers 500: nobody knows the answer, so a person decides.
- **A request that took no deposit commits on the hotel database alone:** a cancel, a retry answered from its `Idempotency-Key`. A retry never takes a second deposit.
- **`max_prepared_transactions` is 10** on the hotel database, its replica (a replica must allow as many as its primary or it stops replaying) and payments. The default 0 refuses every PREPARE.
- **The deposit is not given back when a guest cancels.** That is the hotel's rule, not a technical one.
- **Finishing a stuck promise follows the decisions table, never a guess:** `commit` → `COMMIT PREPARED` on both; `abort`, or no row at all → `ROLLBACK PREPARED` on both (the decision is always written first, so with no row nobody can have been told to commit).

## Consequences

- **No booking without its payment, and no payment without its booking - through a crash.** Step 5 halted the app between the decision and phase two: both promises survived, and finishing both from the decision gave Maya her room and took her 240. Step 3's race also showed the other side: when the exclusion constraint refused a booking with 409, its deposit was rolled back with it.
- **Every booking writes to disk five times instead of two.** Measured with `--commit-cost` (`docs/measurements/two-phase-cost.md`): 0.6-0.7 ms one after the other, **1.2 ms** with two-phase commit, **0.5 ms more** at the median, about 1.8 times - on one Mac where a disk flush costs 59 µs. The course laptop measured 7.5 ms more. With the databases on two machines, every one of the five writes would also wait for a network round trip.
- **The locks are held for the whole exchange.** While a booking is prepared, nobody can book that room for those nights and nobody can spend that guest's money. Locally that is about a millisecond; across a network it is hundreds of milliseconds per booking, and the room's other guests queue behind it.
- **A coordinator that dies between the phases leaves the rows locked - with no error and no timeout - until somebody finishes them.** In Step 5 the hotel database held six locks and payments four, all with no process behind them; Omar's booking for a night of the same room waited on a lock held by `{0}` for **17.3 s**, until `COMMIT PREPARED 'booking-R114'` was typed by hand, and then got 409. The app has no statement timeout on the primary on purpose: a timeout would only have answered Omar 500 while the promise went on holding R7.
- **There is no automatic recovery.** This app does not finish leftover promises on start-up; a production coordinator would. Until it does, **whoever is on duty for the hotel app watches `SELECT gid, prepared FROM pg_prepared_xacts` on both databases** - any row older than a few seconds is a stuck promise - looks up its reservation in `decisions`, and finishes both that way. A stuck promise also uses one of the ten slots; ten of them stop every booking with 503.
- **A booking finished by hand gets no confirmation email.** The email waits for the commit, and the process that would have released it is gone. Whoever finishes the promise owes the guest that email. (Before the fix in P12b Step 3 the opposite was wrong: the email was queued before the commit, so a booking aborted with 503 had already emailed the guest.)
- **It works only because both databases are ours and both speak `PREPARE TRANSACTION`.** A card company's system does not; for that, the answer is a saga (L06.4, P12c).

## Rejected

- **One after the other.** The half-finished booking of Step 2: R901 booked, nobody paid, and nothing to tell anybody. Doing both pieces of work before either COMMIT already helps - a declined card commits nothing - but the gap between the two COMMITs stays.
- **One database for both.** The cheapest correct answer - one COMMIT, no coordinator, no stuck promises - and the right one if the hotel could keep the money in its own database. Here the payments database stands for a separate system, so it is not an option.
- **A saga: commit each step, and undo by compensation when a later one fails.** No locks held across two systems and no coordinator to die mid-way, but the half-finished states are visible to others (a booking briefly without its payment), and an undo can itself fail and must be retried. It is the answer when the other side cannot promise (L06.4, P12c).
- **An XA transaction manager in the JVM (JTA, such as Narayana or Atomikos).** It runs the same protocol through the JDBC drivers and keeps its own recovery log, so it would finish stuck promises on restart - the one thing this app does not do. Rejected for now because it adds a transaction manager and its log to the deployment, and hides the protocol this practice is about. It is the first thing to reconsider if stuck promises turn out to need a person too often.
