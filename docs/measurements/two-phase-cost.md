# What two-phase commit costs

Measured with the Step 4 tool (`java -jar build/libs/hotel-booking-1.0-SNAPSHOT.jar --commit-cost`, `src/main/java/hotelbooking/CommitCost.java`): the same job - one row in each database - 200 times each way, taking turns, after 20 to warm up, both databases in Docker Desktop on one Mac. Scratch tables only; the hotel's own tables were never touched, and nothing was left prepared.

| Run | One after the other (median) | Two-phase commit (median) | Two-phase adds |
|-----|------------------------------|---------------------------|----------------|
| 1 | 0.7 ms (95th percentile 0.8) | 1.2 ms (95th percentile 1.4) | 0.5 ms |
| 2 | 0.6 ms (95th percentile 0.7) | 1.2 ms (95th percentile 1.3) | 0.5 ms |
| 3 | 0.7 ms (95th percentile 0.8) | 1.2 ms (95th percentile 1.4) | 0.5 ms |

Why about twice as long: one after the other writes to disk twice (two COMMITs). Two-phase commit writes five times - two PREPAREs, the decision row, two COMMIT PREPAREDs - and each waits for its own disk; it also sends nine statements instead of six. The course laptop measured 5.2 ms against 12.8 ms, about two and a half times. Here a flush is very cheap - `fsync` and `synchronous_commit` are on, and `pg_test_fsync` measured one `fdatasync` at 59 µs on Docker Desktop's virtual disk - so the three extra round trips weigh about as much as the three extra flushes, and the ratio comes out near 1.8 rather than 2.5.

What the number does not show: for the whole 1.2 ms the room and the guest's money are locked, not for a moment at the end - and in the app far longer, because the exchange also includes the booking's own work and the coordinator's connections. With the two databases in different cities, every one of those five writes would also wait for the network, and the locks would be held for hundreds of milliseconds. The milliseconds are the cheap part of the bill.

| Step | One after the other | Two-phase commit |
|------|---------------------|------------------|
| The work | One row in each database | One row in each database |
| Phase one | - | PREPARE TRANSACTION on both: 2 writes |
| The decision | - | One row in the decisions table: 1 write |
| Making it permanent | COMMIT on each: 2 writes | COMMIT PREPARED on both: 2 writes |
| Locks held | Each for its own commit | Both, for the whole exchange |
