# ADR-005: A booking can be retried safely

## Status

Accepted (P11), 11 December 2026

Builds on ADR-003 (the booking rule in the database) and keeps it; supersedes nothing.

## Context

A client that does not get a reply cannot tell whether its booking was made. L06 named the three cases it cannot tell apart: the request was lost on the way, the server crashed before COMMIT, or the booking committed and the reply was lost on the way back. Only the third leaves a reservation, and nothing the client can see says which one happened.

So retrying blindly is right twice and wrong once. In the third case the retry is a brand-new booking as far as the P10 app knows, and P09's exclusion constraint refuses it with `409 Unavailable`, because the room is already booked - by the same guest. The Step 1 test showed it: Maya's first attempt got `201 R101`, her retry got `409`, and the database held exactly one Confirmed reservation in her name. Her phone said the room was taken while the hotel held it for her. Counting reservations could not show the bug; only the answer to the retry was wrong.

The only safe advice to a client was "never retry", which means a lost reply loses the booking.

## Decision

A client may send an `Idempotency-Key` header with `POST /reservations`. The key names the guest's intention to book: the client makes it once, when the guest taps Book, and sends it unchanged on every attempt at that booking. Without the header the endpoint behaves exactly as before.

The server claims the key and makes the booking in **one transaction**, on one connection:

1. `INSERT` the key into `idempotency_keys` with `request_hash` = md5 of `guestName|guestEmail|room|checkIn|checkOut`.
2. Make the booking exactly as P09 and P10 do.
3. Write the new reservation id next to the key.
4. Commit only a 2xx answer; anything else rolls back, so a refused booking leaves no key behind, and a crash at any point leaves neither the key nor the booking.

The key is the primary key of `idempotency_keys`, so a repeat collides in the database. In this app the key store (`PostgresIdempotencyStore`, in the Reservations module) uses plain JDBC on the request's connection, with the `INSERT` inside a savepoint. It catches exactly SQLSTATE `23505` and nothing broader, rolls back to the savepoint, and reads the row stored under the key. It then compares the stored hash with this request's hash:

- **The hash matches:** a genuine retry. It answers `201` with the reservation already made, and books nothing.
- **The hash differs:** the key was reused for a different request. It answers `422 IdempotencyKeyReused` and books nothing.

Two requests with the same key at the same moment cannot both book. The second `INSERT` of the key waits for the first transaction, then finds the key taken and is answered like any retry.

A repeat answers with the reservation id stored under the key and the shape of a successful booking (`status: Confirmed`, `notificationFailed: false`). It does not replay the first answer byte for byte from storage. If the reservation was cancelled in between, the repeat still says Confirmed; `GET` or `DELETE` is how a client learns the current state.

Clients retry with exponential backoff from 100 ms, doubling to a 3200 ms cap, with full jitter, and stop at the caller's deadline (`hotelbooking.api.Retry`). They retry only what might succeed next time - a timeout, a connection failure, a `503` - never a `400` or a `422`.

The contract says all of this: `docs/openapi.yaml` 1.3.0 documents the optional header and the 422.

Measured:
- Against PostgreSQL, two attempts with `k-7f3a` both got `201 {"id":"R101","status":"Confirmed","notificationFailed":false}`, byte for byte. There was one reservation and one confirmation email, and the retry sent no booking queries.
- With `HOTEL_SLOW_STEP=1`, a second attempt sent 0.2 s after the first waited about 0.9 s on the claimed key, then got the same `201 R102`.
- The same key used for R8 after R7 got `422`.
- Checks: 25 green.

## Consequences

- A retry after a lost reply gets the booking the first attempt made. The guest is never told her own room is taken, and a client does not have to work out what happened: it may now retry a booking, as long as it keeps the key.
- **It costs a table, a row per booking attempt with a key, and a cleanup job.** Keys are kept for 24 hours, chosen to comfortably exceed how long any client keeps retrying. The app deletes them itself (`PostgresIdempotencyStore.deleteExpired`, `KEEP_KEYS` = 24 hours): once at start-up, then every hour, on a daemon thread. It prints how many it deleted, and a failed run is tried again an hour later. Added after P12: a key 25 hours old was deleted at start-up and one 23 hours old was kept.
- **A key deleted too early turns a retry back into a new booking,** which the exclusion constraint then refuses with 409: the original bug returns. Do not shorten the 24 hours to save space without knowing how long clients retry.
- The booking path is a little longer: one more `INSERT` and one `UPDATE` per keyed booking, inside the same transaction. The reservation `INSERT` now runs in a savepoint through plain JDBC, so a refusal no longer aborts the transaction. A deadlock between two simultaneous overlapping bookings is retried once.
- A repeat always reports `notificationFailed: false`, because that flag is not stored with the key. It can differ from the first answer only when the first confirmation email failed.
- The guarantee covers only what happens inside one database. If a future step calls a payment provider, no transaction spans both. The attempt will then have to be recorded before the call and marked complete after it.
- It does not replace the exclusion constraint from P09. That stops two bookings of one room for the same nights; this makes a repeated request get the answer the first one got. Both are needed, and neither does the other's job.

## Rejected

- **Checking whether a matching booking already exists before booking.** The check travels over the same network that just failed. "A booking like this" is not well defined either, when a guest may genuinely want two rooms or two stays.
- **Making the client ask before retrying.** It has nobody to ask: not knowing is the situation that started this.
- **Answering a reused key with the stored booking, or booking anyway.** The first tells a guest who asked for R8 that they have R7, silently wrong. The second leaves a key that no longer says what was done under it. A `422` tells the client exactly what is wrong.
- **Writing the key in its own transaction first, then booking.** A crash between the two commits leaves a key pointing at a booking that was never made, and every later retry would be told about it.
- **Retrying at once, or with backoff but no jitter.** Clients that failed together come back together and re-create the overload that made them fail: a retry storm.
