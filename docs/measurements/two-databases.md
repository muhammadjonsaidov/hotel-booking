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
