# Documentation

Everything written about the hotel booking app, grouped by the question it answers. Start with **Design** to learn what the app must do, read the **Decisions** to learn why it is built the way it is, and open **Measurements** to see the evidence behind each decision.

| Folder | Answers | Read it when |
| --- | --- | --- |
| [`design/`](design) | What must the app do, and how is it divided? | You are new to the project |
| [`adr/`](adr) | Why was each important choice made, and what does it cost? | You want to change how something works |
| [`measurements/`](measurements) | What did we measure, trace or try, and what happened? | You want proof, or want to repeat an experiment |
| [`notes/`](notes) | What did each lecture teach that the code relies on? | You want the theory behind a decision |
| [`activitysheets/`](activitysheets) | What did each practical session ask for? | You want the original task, step by step |

## Design: what the app must do

| Document | Contents |
| --- | --- |
| [Requirements](design/requirements.md) | The booking rules for version 1 and the examples that check them. |
| [Quality scenarios](design/quality-scenarios.md) | Who cares about the app, and measurable targets for speed, safety and change. Planned targets are kept apart from targets that are already checked. S7 (release independence) added in P13. |
| [Business contexts](design/contexts.md) | The hotel vocabulary, which context owns each rule, and the contracts between contexts. |
| [Service boundaries](design/service-boundaries.md) | P13: what runs, who writes each table, who owns what, and what fails with what - the evidence for ADR-009. |
| [Scorecard](design/scorecard.md) | P13: staying one app, taking Payments out and taking Notifications out, scored against S1-S7 and counted in programs, databases and restarts. |
| [Design notes](design/design-notes.md) | A running log, one section per session (P03 onwards): method responsibilities, booking traces, refactorings, and what each step changed and why. |

## Decisions (ADRs)

Each record has the same shape: Status, Context, Decision, Consequences and the options that were rejected.

| ADR | Decision | Evidence |
| --- | --- | --- |
| [001](adr/adr-001-modular-monolith.md) | Build one program split into four modules, not separate services, and when to reconsider. | — |
| [002](adr/adr-002-cache-availability.md) | Cache only the free-room search in Redis (30 s TTL, version-based invalidation); booking never reads the cache. | [Capacity](measurements/capacity.md), [cache experiment](measurements/cache-experiment.md) |
| [003](adr/adr-003-booking-concurrency.md) | Enforce "no two bookings for one room and night" in PostgreSQL with an exclusion constraint. | [Interleaving](measurements/interleaving.md) |
| [004](adr/adr-004-notification-concurrency.md) | Send confirmation emails from a bounded in-memory queue, outside the booking request. | [Queue trace](measurements/queue-trace.md) |
| [005](adr/adr-005-idempotent-booking.md) | Make a booking safe to retry with an `Idempotency-Key`, claimed in the booking's own transaction. | — |
| [006](adr/adr-006-read-replica.md) | Send reads that may be a moment old to a streaming replica; keep a guest's own reads on the primary for 5 seconds. | [Replica lag](measurements/replica-lag.md) |
| [007](adr/adr-007-two-phase-commit.md) | *Superseded by 008.* Commit a booking and its deposit in two databases together with two-phase commit; finish stuck promises from the decisions table. | [Two databases](measurements/two-databases.md), [two-phase cost](measurements/two-phase-cost.md) |
| [008](adr/adr-008-sagas-and-one-database.md) | Which jobs stay inside one database (no double booking, cancel) and which cross systems: the booking and its card-company deposit as an orchestrated saga with an in-tray, the email through an outbox, the special request with version vectors. | [Saga trace](measurements/saga-trace.md), [outbox trace](measurements/outbox-trace.md), [clash report](measurements/clash-report.md) |
| [009](adr/adr-009-notifications-service.md) | Take Notifications out as its own service with its own database for `emails`; the outbox and relay stay with the booking; Rooms, Reservations and Payments stay one app. | [Scorecard](design/scorecard.md), [service boundaries](design/service-boundaries.md) |

## Measurements, traces and experiments

| Document | What was done | Supports |
| --- | --- | --- |
| [Capacity estimate](measurements/capacity.md) | Expected visitors, searches and bookings, and the peak load. | ADR-002 |
| [API check](measurements/api-check.md) | Seven requests against the running app and PostgreSQL, with their real answers. | The HTTP contract |
| [Cache experiment](measurements/cache-experiment.md) | The search timed with and without Redis (`java tools/Measure.java`). | ADR-002 |
| [Interleaving](measurements/interleaving.md) | The statement-by-statement trace that double-books R7, and the four repairs compared. | ADR-003 |
| [Queue trace](measurements/queue-trace.md) | Booking times with the email inside the request and on the queue, a burst, and a shutdown. | ADR-004 |
| [Replica lag](measurements/replica-lag.md) | How far behind the replica runs, and what stopping it did with and without synchronous commit. | ADR-006 |
| [Two databases, one booking](measurements/two-databases.md) | A booking and its deposit committed one after the other, then with prepared transactions, by hand in psql. | P12b |
| [What two-phase commit costs](measurements/two-phase-cost.md) | The same job 200 times one after the other and with two-phase commit (`--commit-cost`), three runs. | P12b |
| [The confirmation that is owed](measurements/outbox-trace.md) | A committed booking whose email was lost when the app was killed, then the outbox that keeps it. | P12c |
| [The booking as a saga](measurements/saga-trace.md) | Hold, charge, confirm: what each answer of a booking leaves in the hotel database and with the card company; the app killed after a charge, recovered at start, and a refund refused into the in-tray. | P12c |
| [A clash, reported](measurements/clash-report.md) | Three edits of a special request with version vectors: accepted, refused as stale, and a clash kept for the front desk - and what a timestamp would have lost. | P12c |

## Lecture notes

| Document | Topic |
| --- | --- |
| [L04 notes](notes/l04-notes.md) | How busy the app must be, how a request reaches the database, and when a cache helps. |
| [L05 notes](notes/l05-notes.md) | Why two simultaneous bookings can both succeed (write skew), why row locks cannot stop it, and the four repairs. |

## Other files

| File | Contents |
| --- | --- |
| [`openapi.yaml`](openapi.yaml) | The HTTP contract. The running app also serves it at `/openapi.yaml`, read from this path. |
| [`diagrams.drawio`](diagrams.drawio) | Open in draw.io. The *Context map* page shows business ownership; *Modules* shows module dependencies. |
| [`requests/`](requests) | Ready-made booking bodies for `curl --data @docs/requests/<file>.json`. |

## Where new documents go

The activity sheets name paths such as `docs/adr-007-….md` or `docs/<topic>.md`. Put them in the matching folder instead: decision records in `adr/`, measurements and traces in `measurements/`, lecture notes in `notes/`, and requirements or design material in `design/`. Then add a line to this index.
