# Two databases, one booking

One booking now writes two databases: the reservation in the hotel database (`db`, port 5432) and the deposit in the payments database (`payments`, port 5434). Each commits on its own. This file traces what that means, by hand in two psql sessions: `docker compose exec db psql -U hotel -d hotel` (Terminal 2) and `docker compose exec payments psql -U hotel -d payments` (Terminal 3).

## One after the other (Step 2)

Omar books R8 for the night of 24 December: booking R901 and a deposit of 120 EUR. The ids R901 and R902 are typed by hand; the app's own ids start at R101 and never reach them.

| Moment | Hotel database | Payments database |
|--------|----------------|-------------------|
| Both pieces of work done | R901 written, not committed | 120 taken from Omar, payment written, not committed |
| The hotel database commits | R901 committed: everybody can see it | still not committed |
| The app dies before the second COMMIT (`\q` in Terminal 3) | R901 Confirmed | the transaction is rolled back: no payment, Omar still has 500.00 |

A booking with no payment. Nothing anywhere records that the two belonged together, so nothing will ever finish the second half. The only repair is by hand - `DELETE FROM reservations WHERE id = 'R901'` - and only if somebody notices. In the meantime the replica had copied R901 too, so the booking page showed it to anyone who asked.

Doing both pieces of work before either COMMIT is already better than committing the first before starting the second: a refused payment would have committed nothing. What no ordering removes is the gap between the two COMMITs.

## Promises first (Step 2)

The same booking, R902, with `PREPARE TRANSACTION` instead of `COMMIT`.

| Moment | Hotel database | Payments database |
|--------|----------------|-------------------|
| Both prepared | `booking-R902`: nobody can see it | `payment-R902`: Omar still shows 500.00 |
| Both psql sessions closed, then opened again | still prepared, listed in `pg_prepared_xacts` (owner hotel) | still prepared, listed in `pg_prepared_xacts` |
| Decision written | `decisions`: R902 commit | - |
| `COMMIT PREPARED` on both | R902 Confirmed | 120.00 taken, Omar has 380.00 |

The promises outlived the sessions that made them: a prepared transaction belongs to the database, not to the connection. Whoever comes back - you, or a restarted coordinator - can finish the job, because each side is still holding its half, and the decisions row says which way. Afterwards `pg_prepared_xacts` is empty on both databases and the replica shows R902 Confirmed.

## The coordinator killed between the phases (Step 5)

The app started with `HOTEL_CRASH_BETWEEN_PHASES=1`, which halts the JVM (`Runtime.halt`, no shutdown hook) right after the decision is written. Maya booked R7 for 12-14 November (`docs/requests/maya-r7.json`): booking R114. The id is not the sheet's R105 because the extra checks in Step 3 used some numbers.

| Moment | Hotel database | Payments database | Maya, Omar |
|--------|----------------|-------------------|------------|
| Both promised, decision written, app halted | `booking-R114` prepared; `decisions`: R114 commit; R7 not visible | `payment-R114` prepared; Maya still shows 260.00 | Maya's curl: `Empty reply from server` (Windows: connection reset). She does not know whether she has a room. The app's last line names both promises. |
| App restarted normally; Omar books R7 13-15 November | Omar's INSERT waits: `pg_stat_activity` shows `Lock / transactionid`, blocked by `{0}` - no process, a promise. Six locks with no pid: `reservations` (AccessShare, RowExclusive), `reservations_pkey`, `reservations_no_overlap`, the `reservation_ids` sequence, and the transaction id | Four locks with no pid: `accounts`, `accounts_pkey`, `payments` (RowExclusive), and the transaction id | Omar's terminal prints nothing. The pre-check found no committed booking, so the app inserted, and the exclusion constraint must know how Maya's promise ends. No timeout ends the wait. |
| Read the decision | `decisions`: R114 **commit** | - | - |
| `COMMIT PREPARED 'booking-R114'` | R114 Confirmed, Maya's | - | Omar's INSERT meets R114: **409 Unavailable**, after 17.3 s of waiting. His deposit was never committed: 380.00. |
| `COMMIT PREPARED 'payment-R114'` | - | 240 taken: Maya has 20.00 | - |
| Afterwards | nothing prepared; the replica shows R114 too | nothing prepared | Maya never got a confirmation email: the process that held her booking died before releasing it. |

Two healthy databases did nothing for as long as nobody came. Neither may decide alone: the hotel database cannot commit (for all it knows, payments said no) and cannot undo (payments may already have been told to commit). A promise that nobody finishes is not an error anywhere - nothing fails and nothing logs - it is a room and a guest's money that stay locked.

Which way to finish comes from the decisions table, never from a guess:

| The decisions table says | On both databases | Why |
|--------------------------|-------------------|-----|
| commit | `COMMIT PREPARED` | The app decided before it died. A database may already have been told; finishing the other way would split the job. |
| nothing for that reservation | `ROLLBACK PREPARED` | The decision is always written first, so nobody can have been told to commit. |
| abort | `ROLLBACK PREPARED` | The app decided to undo it. |

This is what a recovery job does: list every promise (`SELECT gid FROM pg_prepared_xacts` on both), look up its decision, finish it that way. A production coordinator does it by itself on start-up; this app does not, and ADR-007 says so.
