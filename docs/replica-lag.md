# How far behind the replica runs

Measured on my laptop on 11 December 2026: PostgreSQL 18 in Docker, one replica on the same machine, streaming asynchronously (P12 Step 1). Every query ran in psql on the primary (`docker compose exec db psql -U hotel -d hotel`), using the sheet's measurement and `pg_stat_replication`.

| Moment | replay_lag | bytes_behind |
| --- | --- | --- |
| Nothing happening | (empty) | 0 |
| Straight after inserting 200 000 rows | 18 ms (old) | 25 262 584 |
| One second later | 25 ms | 0 |

When nothing is happening, `replay_lag` is empty: the replica had caught up and nothing had been written for a while, so there was no recent change to time.

## Three bursts, timed until the replica had the last row

Each burst inserted 200 000 rows in one statement and committed. A procedure on the primary then watched `pg_stat_replication` until the replica's replay position reached the position of that commit.

| Run | Until the replica had the last row | replay_lag one second later |
| --- | --- | --- |
| 1 | 54 ms | 1 ms |
| 2 | 62 ms | 61 ms |
| 3 | 59 ms | 1 ms |

The same timing for a single-row write, the size of one booking, gave 1.5, 1.3 and 1.5 ms.

## What the numbers say

Straight after the burst, `replay_lag` still showed 18 ms, a figure about the last change the replica had confirmed before the burst, while 25 MB of the burst was still unapplied. One second later it showed 25 ms for a replica that was fully caught up. Across the three runs it read 1, 61 and 1 ms one second after bursts that all took about 60 ms. It is the lag of the last change the replica confirmed, not of the change it is still applying, so it answers a question about the past.

So a read sent to the replica within about 60 ms of a large write can miss it, and a read within a millisecond or two of a single booking can too.

**Right after a large write I would trust `bytes_behind`.** It is the distance between the primary's newest position in the log and the position the replica has applied, measured at that moment. `replay_lag` still describes an older change, and showed 18 ms while the replica was 25 MB behind.
