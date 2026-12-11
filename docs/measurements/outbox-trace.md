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
