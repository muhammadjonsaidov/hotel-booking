# The confirmation that is owed

Where the fact "Maya must be told about her booking" is kept, and what happens to it when the app dies. The P12b app, unchanged, started with `HOTEL_EMAIL_SECONDS=10` so the mail server is as slow as a real one; killed with `kill -9` on the process listening on 5080 (the macOS form of `Stop-Process -Force`).

## Step 1

- **/stats before and after the kill:** after Maya's booking (`docs/requests/maya-r7.json`: 201, R101) and within the ten seconds, `notificationsAccepted 1, notificationsCompleted 0` - the email was in P10's queue. The kill ran no shutdown hook (no "Draining the notification queue"). After a normal restart: 0 everywhere, and still 0 eleven seconds later.
- **What the databases hold:** R101, Maya, R7, 12-14 November, Confirmed in the hotel database (the booking page answers 200 from the replica), and Maya's balance 260.00 in the payments database: the booking and its deposit committed, as in P12b.
- **What still knows that an email is owed:** nothing. The queue existed only in the dead process's memory; no table, no log and no process records that Maya was never told, so nothing will ever send it. P12b's fix (the email waits for the commit) does not help here: the commit went through, and the email was lost after it.

| Moment | Where "an email is owed" is kept | Survives the app dying? |
|--------|----------------------------------|--------------------------|
| Before the commit | Held by the request (`AfterCommitNotifications`) | No, and need not: nothing is booked yet |
| After the commit | In P10's queue: a list in the app's memory | No: the list dies with the process |
| After the restart | Nowhere | There is nothing left to survive. The booking is there; the email is owed by nobody |

This is the dual write: the booking is in a database, and the promise to tell Maya only in a running program. Draining the queue on shutdown (P10) helps only a polite stop; a crash, a killed container or a lost machine runs no code on the way out.

## Step 2: the outbox

The note "somebody must be told about R101" is now a row in `outbox`, written in the booking's own transaction (and prepared and committed with it by the two-phase commit). A relay in the app publishes the oldest unsent note to the broker (`notes` on the Redis at 6380), then marks it sent; an email service in the app reads the notes, records each note id in `emails`, sends, and acknowledges the broker only after that commit. Databases recreated first (`docker compose down -v`), so the ids are the sheet's.

- **The broker stopped while Maya books.** `docker compose stop broker`, then `docs/requests/maya-r7.json`: still **201 R101** - the booking never waits for the broker. The outbox held `9001 | BookingConfirmed | R101 | f`, `emails` was empty, and the app said once `Email service: the broker did not answer - trying again every second.` and `Relay: the broker did not answer - trying again every second.` After `docker compose start broker`, a second later: `Email service: reading again.`, `Relay: publishing again.`, `Email for R101 sent (note 9001).` Note 9001 is now `sent = t`, `emails` holds `9001 | R101`, and the stream has one entry with nothing pending. The note as stored: `{"room": "R7", "checkIn": "2026-11-12", "checkOut": "2026-11-14", "guestEmail": "maya@example.com", "reservationId": "R101"}`.
- **The relay killed before the mark.** Started with `HOTEL_CRASH_BEFORE_MARK=1`, Nora's `docs/requests/nora-r7.json` answered **201 R102**, and the app's last line was `HOTEL_CRASH_BEFORE_MARK: note 9002 is published and not marked sent - stopping now.` The outbox then held 9001 `t` and 9002 `f`, `emails` only 9001, and the stream two entries. Started again normally, the relay published 9002 a second time and marked it; the email service printed `Email for R102 sent (note 9002).` and then `Note 9002 again: already handled, no second email.` Afterwards both notes are `t`, `emails` holds 9001 and 9002 once each, `XRANGE notes - +` shows notes 9001, 9002, 9002 (`XLEN 3`), and `XPENDING notes email` is 0.
- **Publish first, then mark: a crash can repeat a note, never lose it.** Marking first and crashing would leave `sent = t` with nothing in the broker - the Step 1 loss again, only quieter. The repeat is made harmless by the receiver: the email service's table of handled note ids, keyed by the note id (the same in both copies), not by the broker's entry id (different). One gap remains, and it is the receiver's: an email service stopped after sending and before its `emails` row commits sends that email again.

| Moment | Where "an email is owed" is kept | Survives the app dying? |
|--------|----------------------------------|--------------------------|
| Before the commit | The outbox row, in the booking's open transaction | No, and need not: nothing is booked yet |
| After the commit | The outbox row, `sent = f` | Yes: it is in the hotel database |
| Published, not yet marked | The outbox row (`f`) and the broker | Yes: published again, skipped by the email service |
| Marked, not yet emailed | The broker, pending for the email service until acknowledged | Yes: handed back to the same reader after a restart |
| Emailed | `emails` | - |
