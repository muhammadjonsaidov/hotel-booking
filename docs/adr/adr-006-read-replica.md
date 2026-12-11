# ADR-006: Reads that may be a moment old go to a replica

## Status

Accepted (P12), 11 December 2026

Keeps ADR-003 (the booking rule in the primary) and ADR-005 (the idempotency key in the booking's transaction) unchanged; supersedes nothing.

## Context

Until P12 the hotel app sent every read and every write to one PostgreSQL. Reads far outnumber writes: every booking is preceded by searches, and every booking page is refreshed. The reads compete with the bookings for one server.

A second PostgreSQL that copies the first, a replica, can take the reads, but it copies a moment later. Measured on my laptop (`docs/measurements/replica-lag.md`), with both servers in Docker on one machine and streaming asynchronously:

| Situation | How far behind |
| --- | --- |
| Nothing happening | 0 bytes |
| A single-row write, the size of a booking | 1.3–1.5 ms until the replica had it |
| A burst of 200 000 rows | 54–62 ms until the replica had the last row; 25 MB behind straight after it |

A guest who books and refreshes within that moment is told her booking does not exist. P12 Step 3 reproduced it with the replica's replay paused: Maya booked R101 (201), and her booking page answered `404 NotFound` with `Hotel-Read-From: replica`.

## Decision

Writes, and every read inside a write, go to the **primary**. The pre-check, the idempotency key (ADR-005) and the INSERT all run in the booking's transaction there, and so does a cancel.

Reads that may be a moment old go to the **replica**, through a second connection pool (`HOTEL_REPLICA_PORT`, default 5433), with no transaction:

| Read | Answered by |
| --- | --- |
| `GET /rooms/availability` | Redis first, as since P08. On a cache miss, the replica |
| `GET /reservations/{id}` (the booking page) | The replica |
| Either of the two, within 5 s of the same client's write | The primary |
| `POST /reservations`, `DELETE /reservations/{id}`, and every read they make | The primary |

**The exception for a guest who has just written.** A booking (201) or a cancel (204) sets the cookie `hotel-wrote-at` (the time it was written, `Max-Age` 5 s, HttpOnly, SameSite=Lax). For 5 seconds after it, that client's reads go to the primary (`ReadYourWrites`; `HOTEL_READ_YOUR_WRITES_SECONDS` changes the window). 5 s is about eighty times the worst lag I measured (62 ms), and about three thousand times the lag of one booking.

**If the replica is stopped, restarting, refusing connections or not answering,** the read is asked again on the primary. A connection is given up after 1 s, and a read on a connection that receives nothing for 3 s fails (`socketTimeout`). After a failure, reads skip the replica for 5 s and go straight to the primary; then one read tries the replica again. (The socket timeout and the 5-second rest were added after P12.)

**A search answered by the replica within the window of the last booking or cancel is answered but not kept in Redis.** Every booking and cancel records its time in Redis (`availability:written-at`, for the window) before it raises the cache version. A search that misses the cache stores its answer only if the primary gave it, or if no write happened within the window. This was added after P12, to fix the stale search described below.

**Every read that reached a database** answers with `Hotel-Read-From: primary` or `replica`. A search answered by Redis has no such header.

**The primary does not wait for the replica** before it confirms a booking: asynchronous replication.

The contract says so: `docs/openapi.yaml` 1.4.0 documents `GET /reservations/{id}`, `Hotel-Read-From` and the cookie.

## Consequences

- The replica takes every database read except those of guests who wrote in the last five seconds. A guest always sees her own booking and her own cancel on the device she made them from. Step 4 checked it live: with the replica paused, Maya's refresh with the cookie got 200 from the primary, the same read without it got 404 from the replica, and six seconds later her expired cookie sent her back to the replica.
- **Someone else may see the hotel up to the replica's lag behind.**
- **The cache no longer keeps a stale search for 30 seconds.** As P12 left it, a search that missed the cache straight after a booking could read the replica before it had the booking, and put that answer in Redis under the version the booking had just raised, for the cache's 30 seconds.
  - Seen in Step 3: with the replica paused, the search answered R7 as free just after Maya booked it, and still did after the replica had caught up.
  - That cached answer reached the guest who booked too, because her search with the cookie asks Redis first.
  - The fix keeps replica answers out of the cache for the window after a write. Checked against the real app: with replay paused, Omar's search still saw R7 free once, a moment old, but it was not kept; Maya's search from the primary, only R8, was, and Omar's next search got it from Redis. The test `a_search_the_replica_answered_just_after_a_booking_is_not_kept_in_the_cache` fails without the fix.
  - The cost: for 5 s after every booking or cancel, cache misses are not cached unless the primary answered them, so under a steady stream of bookings more searches reach the replica.
  - A guest who acts on a search a moment old is still refused with 409 by the primary's exclusion constraint, so the room is never sold twice.
- **The promise belongs to the device.** Maya on her laptop has no cookie and reads the replica like anybody else. The cookie, rather than a note in the app's memory, is what lets the promise hold across two app instances.
- **Five seconds is a guess about the future.** A replica that falls further behind than that breaks the promise again, for her reads and for what the cache keeps: a long burst, or a replica restarting and catching up.
- **A stopped replica costs one reader a second, not every reader.** In Step 5 each read waited for the 1 s connection timeout while the replica was down. With the 5-second rest added after P12, one read pays it, the next ones go straight to the primary (2–3 ms), and one read in every 5 s tries the replica again. Bookings are not affected.
- **A replica that takes the connection and then never answers now costs one read 3 seconds.** That is a frozen replica, or one behind a network that silently drops packets. Without a limit, its reads would wait for ever, holding request threads that the bookings also need. The `socketTimeout` of 3 s added after P12 limits that. Checked with `docker compose pause replica`: the first read answered from the primary after 3.0 s, the next one in 4 ms. A replica query that genuinely takes longer than 3 s would also go to the primary.
- **If the primary is lost, bookings the replica had not received yet are lost with it,** although the guest was told they were made. A replica for reads does not protect bookings.

## Rejected

- **Every read on the primary.** Correct, and the replica does nothing.
- **Waiting for the replica before confirming (`synchronous_commit = remote_apply`).** No read is ever stale, but every booking waits for a second machine. On one laptop that cost was a fraction of a millisecond (0.21–0.34 ms per commit without waiting, 0.32–0.35 ms with it); between two machines it is a network round trip on every booking. Worse, while the replica is down no booking is confirmed at all. Step 5 showed it: with the replica stopped, Ali's booking hung in `SyncRep`, his client gave up after 10 s with no answer, and R105 was saved the moment the replica came back, a booking he was never told about.
- **Remembering the guest's last write position (the LSN) and using the replica only once it has replayed that far.** This is precise, with no window to guess. It needs the position carried in the cookie and a question to the replica on every read. It is worth it when five seconds turns out to be too long to waste on the primary, or too short to be safe.
- **A list of recent writers in the app's memory instead of a cookie.** It is invisible to a second app instance, which ADR-003 already runs.
