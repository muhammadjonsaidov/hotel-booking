# P13 · Activity sheet

## 1. P13 · Service-boundary design studio

Your app now books across systems the hotel does not control. Today you decide whether one part of your own app should become a separate service - with your running app as the evidence, not a slogan.





### Where we are

Your hotel-booking folder has the P12c project: the app on `http://localhost:5080`, five Docker services (the hotel database, its replica, the card company, the search cache and the broker), 48 green checks, and eight ADRs in docs/.

In L07 you met three ways to build an app - one program, one program with walls inside, or several programs that talk over the network - and the question of when splitting pays for itself.

### Why that is a problem now

| What the hotel wants | What the P12c app does |
| --- | --- |
| Marketing changes the confirmation email every week: new wording, a spa link, later an SMS | The email service runs inside the booking app. Every email change is a release of the whole app, and the booking API restarts with it. |
| The booking rules change about once a month | They are released on the same day as every email change, whether they changed or not. |
| An email problem never stops a booking | Through the broker, an email can already wait (P12c). But anything that brings the email loop's process down brings the API down with it: it is the same process. |
| The booking team and the marketing team each release when they are ready | Both release one program, so every release needs both teams to agree on the day. |

### Where one booking goes today

### Diagram: After P12c: one booking, and everything that is released with it

The email service looks like a box of its own, but it is a loop inside the same program as the booking API, and it keeps its table in the booking's database. Change an email and you release, restart and risk the bookings too.

Diagram as text:

Step 1: Maya books R7 for 12-14 November. One program answers: the hotel app on port 5080. Step 2: The app holds the room, charges the 240 EUR deposit at the card company and waits for its answer, then confirms R101 - with note 9001 in the same commit. Step 3: The relay - a loop inside the same app - publishes note 9001 to the broker, then marks it sent. Step 4: The email service reads the note, records its id in the `emails` table - in the hotel database - and sends Maya her email. Step 5: Count the programs: the two databases and the broker run in Docker; **everything else is one program**. The API, the saga, the relay and the email service are released together, restarted together, and stop together if any one of them brings the process down. Step 6: The hotel's marketing team wants to change the confirmation email every week. Today each change is a release of the booking app. Is the email part worth its own program? That is the whole practice.

**Step by step:** One booking from Maya's phone through the app exactly as P12c left it. Today you change no code: you look at what runs, who owns what, and what would have to move for one part to be released on its own.

1. Maya books R7 for 12-14 November. One program answers: the hotel app on port 5080.
2. The app holds the room, charges the 240 EUR deposit at the card company and waits for its answer, then confirms R101 - with note 9001 in the same commit.
3. The relay - a loop inside the same app - publishes note 9001 to the broker, then marks it sent.
4. The email service reads the note, records its id in the `emails` table - in the hotel database - and sends Maya her email.
5. Count the programs: the two databases and the broker run in Docker; **everything else is one program**. The API, the saga, the relay and the email service are released together, restarted together, and stop together if any one of them brings the process down.
6. The hotel's marketing team wants to change the confirmation email every week. Today each change is a release of the booking app. Is the email part worth its own program? That is the whole practice.

**Legend:**
- **Phone.** A guest using a device that talks to the hotel app. In this diagram: Maya's phone, sending docs/requests/maya-r7.json.
- **Program.** One running program: a process you can start, stop and release on its own. In this diagram: Your P12c app on localhost:5080: the API, the booking saga and the outbox relay, in one process.
- **Database.** A database server and the tables in it. In this diagram: The db service: the tables of all four modules, including `emails`.
- **Card company.** Another company's system that holds the guests' money and commits every charge at once. In this diagram: The payments service on port 5434, playing the card company: accounts and charges.
- **Broker.** A store of messages that hands each one on to whoever reads it. In this diagram: The broker service on port 6380: a stream called notes.
- **Email service.** The part that sends the guests' emails. In this diagram: The email service. Drawn apart because it only talks to the rest through the broker - but it runs inside the app's process.
- **PostgreSQL logo.** The product the component runs. In this diagram: The hotel database and the card company's database run PostgreSQL 18.
- **Redis logo.** The product the component runs. In this diagram: The broker is a second Redis 8, written to disk on every note.
- **Solid arrow with a number.** A request or a write, in the order of its number. In this diagram: Arrows 1-3: the booking request, the commit, and the charge the app waits for.
- **Dotted green arrow.** Data sent on without waiting for an answer. In this diagram: Arrows 4 and 5: the note handed on without anybody waiting for it.
- **Badge above an icon.** What that component holds or shows at this step. In this diagram: What each component holds, or what is true of it, at that step.
- **Moving dot.** A message travelling during the current step. In this diagram: The dot runs along the arrow being sent in this step.

### Today's plan

| Step | What you do | What it adds to the project folder |
| --- | --- | --- |
| Step 1 · What runs, and who writes what | Book once and find the writes it left, in every store | `docs/service-boundaries.md`: the inventory |
| Step 2 · One email change, three ways to build the app | Follow the same change through a monolith, your modular monolith and microservices | `docs/service-boundaries.md`: the comparison |
| Step 3 · Who owns what | Give every capability an owner, its data, and a line for what crosses | The draw.io page "Service boundaries" and the owners table |
| Step 4 · Call or event | Stop the broker, then the card company, and book each time | `docs/service-boundaries.md`: what fails with what |
| Step 5 · The scorecard | Score staying, taking Payments out and taking Notifications out | `docs/scorecard.md` and scenario S7 |
| Step 6 · The decision | Write the decision, its price, and what would change your mind | `docs/adr-009-notifications-service.md` |

### How you work today

Work in pairs on one laptop, in the hotel-booking folder from P12c. **Nobody writes code today:** you run your app, read its databases and broker, and write Markdown files and one draw.io page. Swap who types at every new step.

You need Docker Desktop running, your editor, draw.io (app.diagrams.net or the desktop app), and two terminals in the hotel-booking folder: one for the app, one for docker compose, psql and curl.exe.

If you missed P12c: download the P12c runnable code in your language from the P12c lesson page and start from that.

### Completed example: the folder at the end of today

Only docs/ changes. The code, docker-compose.yml and db/ are exactly as P12c left them.

### hotel-booking, end of P13

```text
hotel-booking/
  docs/
    adr-001-modular-monolith.md ... adr-008-sagas-and-one-database.md
    adr-009-notifications-service.md     new: the decision (Step 6)
    design-notes.md                      a "# P13 design notes" heading at the bottom
    diagrams.drawio                      new page: Service boundaries (Step 3)
    quality-scenarios.md                 S7 added (Step 5)
    scorecard.md                         new (Step 5)
    service-boundaries.md                new (Steps 1-4)
    requests/ ...                        unchanged
  (the P12c code, docker-compose.yml and db/ - unchanged)
```

### How to start your app

### Terminal 1

#### C#

```text
dotnet run --project HotelBooking
```

#### Python

```text
python main.py
```

#### Java

```text
mvn -q spring-boot:run
```

#### Go

```text
go run .
```

#### JavaScript

```text
node main.js
```

#### Dart

```text
dart run bin/main.dart
```

### Your turn · start from empty databases

Empty databases make your ids the same as the pages': R101, note 9001.

1. Start Docker Desktop and wait until it says "Engine running".
2. Open your hotel-booking folder in your editor, and open two terminals in the same folder.
3. In Terminal 2: `docker compose down -v`, then `docker compose up -d --wait`.
4. In Terminal 1, start the app (the command above, for your language).
5. Run your P12c checks: 48 green (Python: 45 tests, then "Contracts: 3 kept").
6. Create `docs/service-boundaries.md` with the heading `# Service boundaries`, and add `# P13 design notes` at the bottom of `docs/design-notes.md`.

**When you finish, you have:** Your P12c app running on empty databases, 48 green checks, and two new headings.
### Explanation

Why is "everything in one program" a problem only now? It was not one in P06: one team, one release schedule, nothing that changed faster than anything else. What is new is two teams with different speeds - booking monthly, marketing weekly. A boundary between programs earns its cost only when something on one side needs to change, scale or fail on its own. Today you find out whether anything in the hotel app does.



---

## 2. Step 1 · What runs, and who writes what

A boundary is drawn around data and the code that writes it. Before you draw one, find the writes a single booking leaves behind - in your own app, not from memory.





### One booking, and what it writes

### Diagram: Step 1: one booking, and the writes it leaves behind

One booking writes in four stores: the hotel database, the search cache, the card company and the broker. Everything except the charge is written by one program - its saga, its relay and its email service.

Diagram as text:

Step 1: Maya books R7 for two nights. The **API** takes the request. Step 2: The **saga** holds the room: R101 is written as Pending, with its row in saga_runs - one transaction in the hotel database. It also bumps the search cache's version, so old search answers stop being used (P08). Step 3: The saga asks the card company for 240 EUR under the request id c-R101, and waits for the answer. The card company writes the charge and Maya's new balance in its own database; back in the hotel database, the saga records "charged". Step 4: The saga finishes in one more transaction: the run is done, R101 is Confirmed, and note 9001 is written to the outbox. The cache's version is bumped again. Step 5: Maya is told 201. Everything after this happens without her waiting. Step 6: The **relay**, a loop in the same program, publishes note 9001 to the broker, and only then marks it sent in the outbox - one more write in the hotel database. Step 7: The **email service**, another loop in the same program, reads note 9001 from the broker. Step 8: It records the note's id in `emails` - back in the hotel database - and sends the email. Four parts of one program wrote to one database; that is what Step 3 untangles.

**Step by step:** One booking on your P12c app, slowed down. Each arrow is a write you can find afterwards with psql or redis-cli - Step 1 asks you to find all of them.

1. Maya books R7 for two nights. The **API** takes the request.
2. The **saga** holds the room: R101 is written as Pending, with its row in saga_runs - one transaction in the hotel database. It also bumps the search cache's version, so old search answers stop being used (P08).
3. The saga asks the card company for 240 EUR under the request id c-R101, and waits for the answer. The card company writes the charge and Maya's new balance in its own database; back in the hotel database, the saga records "charged".
4. The saga finishes in one more transaction: the run is done, R101 is Confirmed, and note 9001 is written to the outbox. The cache's version is bumped again.
5. Maya is told 201. Everything after this happens without her waiting.
6. The **relay**, a loop in the same program, publishes note 9001 to the broker, and only then marks it sent in the outbox - one more write in the hotel database.
7. The **email service**, another loop in the same program, reads note 9001 from the broker.
8. It records the note's id in `emails` - back in the hotel database - and sends the email. Four parts of one program wrote to one database; that is what Step 3 untangles.

**Legend:**
- **Phone.** A guest using a device that talks to the hotel app. In this diagram: Maya's phone: curl.exe sending docs/requests/maya-r7.json.
- **Program.** One running program: a process you can start, stop and release on its own. In this diagram: Your P12c app. One lifeline, because the API, the saga, the relay and the email service are one process.
- **Database.** A database server and the tables in it. In this diagram: The db service: reservations, saga_runs, idempotency_keys, outbox and emails.
- **Card company.** Another company's system that holds the guests' money and commits every charge at once. In this diagram: The payments service: the charges table.
- **Broker.** A store of messages that hands each one on to whoever reads it. In this diagram: The broker service: the stream notes.
- **PostgreSQL logo.** The product the component runs. In this diagram: The hotel database and the card company's database run PostgreSQL 18.
- **Redis logo.** The product the component runs. In this diagram: The broker is a second Redis 8, written to disk on every note.
- **Solid arrow with a number.** A request or a write, in the order of its number. In this diagram: Arrows 1-4 and 8: a request or a write the sender waits for.
- **Dashed arrow.** A reply to an earlier request. In this diagram: Arrow 5: the 201 Maya is told.
- **Dotted green arrow.** Data sent on without waiting for an answer. In this diagram: Arrows 6 and 7: the note handed on through the broker, nobody waiting.
- **Badge above an icon.** What that component holds or shows at this step. In this diagram: The rows a store holds after that step.
- **Dashed vertical line.** Time for one component, running downwards. In this diagram: Time runs downwards. Lower on a line is later.
- **Moving dot.** A message travelling during the current step. In this diagram: The dot runs along the arrow being sent in this step.

### Completed example: what you see

Maya books R7 for 12-14 November on empty databases. Then each store is asked what it holds.

### curl.exe and docker compose, from the hotel-booking folder

```text
curl.exe -i -X POST http://localhost:5080/reservations -H "Content-Type: application/json" --data "@docs/requests/maya-r7.json"
HTTP/1.1 201 Created

{"id":"R101","status":"Confirmed","notificationFailed":false}

docker compose ps --format "table {{.Service}}\t{{.State}}"
SERVICE    STATE
broker     running
cache      running
db         running
payments   running
replica    running
```

### Completed example: the tables, and the rows for R101

### psql and redis-cli

```text
docker compose exec db psql -U hotel -d hotel -c "\dt"
              List of tables
 Schema |       Name       | Type  | Owner 
--------+------------------+-------+-------
 public | clashes          | table | hotel
 public | emails           | table | hotel
 public | idempotency_keys | table | hotel
 public | outbox           | table | hotel
 public | reservations     | table | hotel
 public | rooms            | table | hotel
 public | saga_runs        | table | hotel
(7 rows)

docker compose exec payments psql -U hotel -d payments -c "\dt"
          List of tables
 Schema |   Name   | Type  | Owner 
--------+----------+-------+-------
 public | accounts | table | hotel
 public | charges  | table | hotel
(2 rows)

-- the hotel database: docker compose exec db psql -U hotel -d hotel
SELECT id, guest_name, room, check_in, check_out, status FROM reservations;
  id  | guest_name | room |  check_in  | check_out  |  status   
------+------------+------+------------+------------+-----------
 R101 | Maya       | R7   | 2026-11-12 | 2026-11-14 | Confirmed
(1 row)

SELECT reservation_id, state, outcome, charge_request, refund_request, amount, updated_at FROM saga_runs;
 reservation_id | state | outcome | charge_request | refund_request | amount |          updated_at           
----------------+-------+---------+----------------+----------------+--------+-------------------------------
 R101           | done  | Booked  | c-R101         |                | 240.00 | 2026-12-01 12:37:43.989128+00
(1 row)

SELECT id, event, reservation_id, sent, created_at FROM outbox;
  id  |      event       | reservation_id | sent |          created_at           
------+------------------+----------------+------+-------------------------------
 9001 | BookingConfirmed | R101           | t    | 2026-12-01 12:37:43.989128+00
(1 row)

SELECT note_id, reservation_id, sent_at FROM emails;
 note_id | reservation_id |            sent_at            
---------+----------------+-------------------------------
    9001 | R101           | 2026-12-01 12:37:44.241773+00
(1 row)

-- the card company's database: docker compose exec payments psql -U hotel -d payments
SELECT request_id, reservation_id, kind, amount FROM charges;
 request_id | reservation_id |  kind  | amount 
------------+----------------+--------+--------
 c-R101     | R101           | charge | 240.00
(1 row)

SELECT guest_email, balance FROM accounts WHERE guest_email = 'maya@example.com';
   guest_email    | balance 
------------------+---------
 maya@example.com |  260.00
(1 row)

docker compose exec broker redis-cli XRANGE notes - +
1) 1) "1796128664071-0"
   2) 1) "note"
      2) "9001"
      3) "event"
      4) "BookingConfirmed"
      5) "reservation"
      6) "R101"
      7) "payload"
      8) "{\"room\": \"R7\", \"checkIn\": \"2026-11-12\", \"checkOut\": \"2026-11-14\", \"guestEmail\": \"maya@example.com\", \"reservationId\": \"R101\"}"
```

### Who writes which table

Four parts of one program write to one database. Three of them belong to the booking; one - the email service - does not.

| Table | Store | Written by |
| --- | --- | --- |
| reservations, saga_runs, idempotency_keys | hotel database | the API and the saga |
| outbox | hotel database | the saga writes the note; the relay marks it sent |
| emails | hotel database | the email service |
| charges | card company | the card company, when the saga asks |
| notes (a stream) | broker | the relay |

### Your turn · find the writes

Keep the app running in Terminal 1; type everything else in Terminal 2.

1. Book: `curl.exe -i -X POST http://localhost:5080/reservations -H "Content-Type: application/json" --data "@docs/requests/maya-r7.json"`. It answers 201 with R101.
2. List what runs: `docker compose ps`. Five services, and no container for any of the app's parts: they are inside the app.
3. Open the hotel database with `docker compose exec db psql -U hotel -d hotel`, run `\dt`, then read R101's rows in reservations, saga_runs, outbox and emails (the queries are in the completed example). Quit with `\q`.
4. Open the card company's database with `docker compose exec payments psql -U hotel -d payments` and read the charges row for R101.
5. Read the note the broker holds: `docker compose exec broker redis-cli XRANGE notes - +`.
6. In `docs/service-boundaries.md`, add `## What runs today` with a table: store, runs where, tables or keys, written by. Use the completed example below to check your rows, not to copy them.

**When you finish, you have:** An inventory of every store, every table in it, and the part of the app that writes it - from your own app's evidence.

### Completed example: docs/service-boundaries.md, first section

### docs/service-boundaries.md

```text
## What runs today

| Store | Runs where | Tables or keys | Written by |
|---|---|---|---|
| Hotel app | one process, port 5080 | nothing of its own | - |
| db: hotel database | Docker, port 5432 | reservations, saga_runs, idempotency_keys | the API and the saga |
| | | outbox | the saga writes the note; the relay marks it sent |
| | | emails | the email service |
| | | clashes | the API, when two edits of a special request clash |
| | | rooms | db/init.sql; the front desk sets in_service by hand |
| replica | Docker, port 5433 | a copy of db | PostgreSQL itself |
| payments: the card company | Docker, port 5434 | accounts, charges | the card company, when the saga asks |
| cache | Docker, port 6379 | copies of search answers, and the version that retires them | the API: answers on a miss, the version on every booking and cancel |
| broker | Docker, port 6380 | the stream notes | the relay |

Four parts of one program write to the hotel database: the API, the saga, the relay and the email service.
```
### Explanation

Why go to the databases instead of reading the code? Because the code tells you who is allowed to write a table, and the database tells you who did. In a big app the two drift apart: a script, an old endpoint, a report that "just reads" and then updates one column. A boundary drawn from the code alone misses exactly the writes that will hurt you when you split.



---

## 3. Step 2 · One email change, three ways to build the app

Take one change - marketing rewrites the confirmation email - and follow it through three ways of building the same hotel app.





### The three ways, in one line each

| Way | What it is | Where you have seen it |
| --- | --- | --- |
| Monolith | One program with no walls inside: any code can call any other code. | P04: the booking, the email and the storage in one project, with nothing stopping one from reaching into another. |
| Modular monolith | One program with walls inside: each module calls another only through its public interface, and architecture checks enforce it. | P06 to P12c: Rooms, Reservations, Payments and Notifications, and the three checks. |
| Microservices | Several programs, each with its own database, talking over the network. | The card company is the nearest thing you have: another program with another database, reached only through its interface. |

### Shipping the new email, three ways

| What happens | Monolith | Modular monolith (today) | Microservices |
| --- | --- | --- | --- |
| Which code changes | The email code, and anything else that touches it - nothing stops other code from calling it | Only the Notifications module; the checks prove nothing else uses its insides | Only the notification service |
| What is released | The whole app | The whole app | The notification service alone |
| What restarts | The API, the saga, the relay, the email loop | The same: they are one process | The notification service; bookings keep running |
| Who must agree on the day | Everybody | The booking team and marketing | Marketing alone |
| What a mistake can stop | Anything | Anything that brings the process down | Emails, which can wait (Step 4) |

### What each way costs to run

Microservices buy releases and failures of their own; they pay in programs, databases, network crossings and contracts. Nothing here says which way is better for the hotel - Step 5 puts numbers on that.

| Cost | Monolith | Modular monolith | Microservices |
| --- | --- | --- | --- |
| Programs to start, update and watch | 1 | 1 | one per service: 4 for the hotel's modules |
| Databases the hotel runs | 1 | 1 | one per service |
| A join across modules | One SQL query | One SQL query, against the spirit of the walls | Impossible: ask the other service, or keep a copy |
| A booking crosses the network | To its database | To its database | Between services too, and every crossing can fail on its own |
| Contracts to keep between teams | None outside the code | None outside the code | One per crossing, with its own tests |

### Your turn · one more change

1. In `docs/service-boundaries.md`, add `## One change, three ways`.
2. Copy the "Shipping the new email" table above, then add a second table for another change: the booking team changes the rule for overlapping stays.
3. Fill each cell for the second change in your own words. (Hint: which team does it belong to, and which program does it restart in each way?)
4. Under the tables, write one line: for which of the two changes do microservices help, and why only that one?

**When you finish, you have:** Two changes followed through three ways of building the app, and one line on when splitting helps.
### Explanation

The surprise for most people is the second change: in all three ways the bookings restart, because the overlap rule lives in the very part that takes bookings. Splitting spares a change only the parts it does not touch - so it helps the weekly email change a lot, and the monthly booking change hardly at all. That is why the question is never "are microservices good?" but "which part changes, scales or fails on its own?"



---

## 4. Step 3 · Who owns what

A boundary goes around what one team owns: the rules, the data, and the decisions. Draw the hotel's - and find the one place it is crossed the wrong way.





### The same app, drawn by owner

### Diagram: Step 3: who owns what today, and where the line is crossed

The booking side and the email service already talk only through the broker. One thing is on the wrong side of the line: the email service keeps its `emails` table in the booking team's database.

Diagram as text:

Step 1: The **booking team** owns the booking side: rooms, reservations, the saga, the deposit - and the rules that decide whether a room is sold. Step 2: The deposit is taken by a **call**: the booking waits for the card company's answer, because it cannot confirm without it. The card company is another company with its own database. Step 3: The reservation and its outbox note commit together. The outbox stays with the booking: if it moved anywhere else, the note could be lost again - P12c's Step 1. Step 4: The relay publishes the note. From here on, nothing on the booking side waits. Step 5: The note is the **only thing that crosses** to the email service: an event carrying the guest's email, the room and the dates. The email service reads nothing else of the booking's. Step 6: Except one write: the email service records each note id in `emails`, a table in the booking team's database. That is a **shared database**, and the one thing on the wrong side of the line.

**Step by step:** The same app, drawn by owner instead of by process. The booking team owns Rooms, Reservations and Payments; the marketing team owns what the emails say and when they go.

1. The **booking team** owns the booking side: rooms, reservations, the saga, the deposit - and the rules that decide whether a room is sold.
2. The deposit is taken by a **call**: the booking waits for the card company's answer, because it cannot confirm without it. The card company is another company with its own database.
3. The reservation and its outbox note commit together. The outbox stays with the booking: if it moved anywhere else, the note could be lost again - P12c's Step 1.
4. The relay publishes the note. From here on, nothing on the booking side waits.
5. The note is the **only thing that crosses** to the email service: an event carrying the guest's email, the room and the dates. The email service reads nothing else of the booking's.
6. Except one write: the email service records each note id in `emails`, a table in the booking team's database. That is a **shared database**, and the one thing on the wrong side of the line.

**Legend:**
- **Program.** One running program: a process you can start, stop and release on its own. In this diagram: The booking side of your P12c app: Rooms, Reservations and Payments, and the outbox relay that belongs with them.
- **Card company.** Another company's system that holds the guests' money and commits every charge at once. In this diagram: The payments service: another company's system with its own database.
- **Database.** A database server and the tables in it. In this diagram: The db service: the booking team's tables - and `emails`, which is not theirs.
- **Broker.** A store of messages that hands each one on to whoever reads it. In this diagram: The broker service: the stream notes, the hand-over point between the two teams.
- **Email service.** The part that sends the guests' emails. In this diagram: The email service: the Notifications module, owned by the marketing team.
- **PostgreSQL logo.** The product the component runs. In this diagram: The hotel database and the card company's database run PostgreSQL 18.
- **Redis logo.** The product the component runs. In this diagram: The broker is a second Redis 8, written to disk on every note.
- **Solid arrow with a number.** A request or a write, in the order of its number. In this diagram: Arrows 1, 2 and 5: a write or request the sender waits for. Arrow 5 is the one that crosses into the other team's database.
- **Dotted green arrow.** Data sent on without waiting for an answer. In this diagram: Arrows 3 and 4: the note, handed on without waiting.
- **Badge above an icon.** What that component holds or shows at this step. In this diagram: Who owns a component, or what is wrong with it, at that step.
- **Moving dot.** A message travelling during the current step. In this diagram: The dot runs along the arrow being sent in this step.

### Capabilities and owners

The outbox is the booking team's, even though P12c put its code in the Notifications module: it has to commit with the reservation, or P12c's Step 1 comes back. The only table on the wrong side is `emails`.

| Capability | Owner | Data it owns | What crosses to it | How |
| --- | --- | --- | --- | --- |
| Sell each room once | booking team | rooms, reservations, saga_runs, idempotency_keys, clashes | the deposit's answer | a call to the card company |
| Take and refund deposits | booking team | none: the card company owns the money; saga_runs keeps the charge id | the guest's money | a call |
| Remember an email is owed | booking team | outbox | - | written in the booking's own transaction |
| Tell the guest | marketing team | emails | guest email, room, dates | an event: the note on the broker |

### How to draw it

One rectangle per capability, with its owner's name on top and its tables inside. The card company and the broker as two more shapes. A solid arrow for a call, a dashed arrow for an event, each labelled with what crosses. Mark `emails` where it is today, and draw a red line from it to the team it belongs to.

### Your turn · draw the boundaries

1. Open `docs/diagrams.drawio` in draw.io and add a page called `Service boundaries` (right-click the page tabs, Insert Page).
2. Draw the four capabilities as rectangles, each with its owner and its tables inside.
3. Draw the card company and the broker. Draw every crossing: solid arrows for calls, dashed arrows for events, each labelled with what crosses.
4. Mark the table that is on the wrong side of a line.
5. In `docs/service-boundaries.md`, add `## Who owns what` with the owners table in your own words.

**When you finish, you have:** A "Service boundaries" page in diagrams.drawio and an owners table that agree with each other.

### Completed example: docs/service-boundaries.md, owners

### docs/service-boundaries.md

```text
## Who owns what

| Capability | Module | Owner | Data it owns | What it needs from others | How it gets it |
|---|---|---|---|---|---|
| Sell each room once | Rooms, Reservations | booking team | rooms, reservations, saga_runs, idempotency_keys, clashes | the deposit | a call to the card company |
| Take and refund deposits | Payments | booking team | none: the card company owns accounts and charges; saga_runs keeps the charge id | the guest's money | a call |
| Tell the guest | Notifications | marketing team | emails | guest email, room, dates | an event: the note on the broker |
| Remember that an email is owed | the outbox and its relay | booking team | outbox | - | written in the booking's own transaction |

On the wrong side of the line: `emails` is the email service's table, kept in the booking team's database.
```
### Explanation

Why is one shared table such a big deal? Because a table two programs write is a contract nobody wrote down. The day the booking team adds a column, renames one or moves the database, the email service breaks - and neither team can release without the other. Data ownership means exactly one program writes a table; every other program asks that program, or is told by an event.



---

## 5. Step 4 · Call or event: what a failure on the other side does

A crossing is either a call - the sender waits for the answer - or an event - the sender moves on. Break the far side of each once, and watch what a booking notices.





### The event: the broker stopped

### Diagram: Step 4: a booking while the broker is down - an event can wait

R102 is booked and confirmed with the broker stopped. Its note waits as an unsent row in the outbox, and goes out within seconds of the broker coming back. Nobody waited for the email.

Diagram as text:

Step 1: You stop the broker: `docker compose stop broker`. Nothing can publish or read notes now. Step 2: Nora books R8 for 20-22 November. The saga holds the room, charges the deposit and confirms - none of that needs the broker. Step 3: R102 is Confirmed and note 9002 is in the outbox, in one commit. Step 4: Nora is told 201 at the usual speed. The booking never asked the broker anything. Step 5: The relay tries to publish note 9002 and cannot. The row stays unsent; the relay tries again every second. Step 6: You start the broker again. Step 7: On its next pass the relay publishes note 9002 and marks it sent, and the email service records it. The failure stayed on the event's side of the line: the booking was not in the same **failure domain** as the email.

**Step by step:** The broker stands for everything on the far side of an event. Stop it, book, and watch what the booking notices.

1. You stop the broker: `docker compose stop broker`. Nothing can publish or read notes now.
2. Nora books R8 for 20-22 November. The saga holds the room, charges the deposit and confirms - none of that needs the broker.
3. R102 is Confirmed and note 9002 is in the outbox, in one commit.
4. Nora is told 201 at the usual speed. The booking never asked the broker anything.
5. The relay tries to publish note 9002 and cannot. The row stays unsent; the relay tries again every second.
6. You start the broker again.
7. On its next pass the relay publishes note 9002 and marks it sent, and the email service records it. The failure stayed on the event's side of the line: the booking was not in the same **failure domain** as the email.

**Legend:**
- **You.** The student at the laptop. In this diagram: You, running docker compose in the hotel-booking folder.
- **Phone.** A guest using a device that talks to the hotel app. In this diagram: Nora's phone: curl.exe sending docs/requests/nora-r8.json.
- **Program.** One running program: a process you can start, stop and release on its own. In this diagram: Your P12c app; the arrows to the broker are its relay.
- **Database.** A database server and the tables in it. In this diagram: The db service: R102 and its outbox row.
- **Broker.** A store of messages that hands each one on to whoever reads it. In this diagram: The broker service, stopped and started by you.
- **PostgreSQL logo.** The product the component runs. In this diagram: The hotel database and the card company's database run PostgreSQL 18.
- **Redis logo.** The product the component runs. In this diagram: The broker is a second Redis 8, written to disk on every note.
- **Solid arrow with a number.** A request or a write, in the order of its number. In this diagram: Arrows 1-3 and 6: your commands, the booking and its commit.
- **Dashed arrow.** A reply to an earlier request. In this diagram: Arrow 4: the 201 Nora is told while the broker is down.
- **Red arrow with a cross.** A message that was sent and never arrived. In this diagram: Arrow 5: the publish that cannot reach the stopped broker.
- **Dotted green arrow.** Data sent on without waiting for an answer. In this diagram: Arrow 7: the same note, published once the broker is back.
- **Grey icon marked "down".** The component has stopped and answers nothing. In this diagram: The broker while it is stopped.
- **Badge above an icon.** What that component holds or shows at this step. In this diagram: What the hotel database holds at that step.
- **Dashed vertical line.** Time for one component, running downwards. In this diagram: Time runs downwards. Lower on a line is later.
- **Moving dot.** A message travelling during the current step. In this diagram: The dot runs along the arrow being sent in this step.

### The call: the card company down

### Diagram: Step 4: a booking while the card company is down - a call cannot wait

The saga cannot confirm without the card company's answer, so the booking itself fails: 503 DepositUnconfirmed. A call puts the far side inside the booking's failure domain, and leaves a refund owed until the app next starts.

Diagram as text:

Step 1: You stop the card company: `docker compose stop payments`. Step 2: Nora books again: R7 for 20-22 November. Step 3: The saga holds the room: R103 Pending, and its run. Step 4: The saga asks for the deposit under c-R103, and no answer comes. Step 5: The app keeps trying for a few seconds, then gives up. It cannot know whether the card company took the money before it went down. Step 6: So the saga decides "not booked": R103 is Cancelled and the room is free again at once. The run is left compensating, owing a refund it cannot ask for yet. Step 7: Nora is told 503 DepositUnconfirmed. Unlike her first booking's email, this booking itself failed: a **call** made the card company part of the booking's failure domain. Step 8: You start the card company again. Nothing happens yet: P12c finishes an unfinished run only when the app starts. Step 9: You restart the app. It voids c-R103 at the card company - so a charge that turns up late is refused - and the run is compensated. Nora paid nothing. Keep this in mind for Payments in Step 5: taking it out of the app would put one more program on this path.

**Step by step:** Now the other kind of crossing. Stop the card company - a call the booking cannot finish without - and book again.

1. You stop the card company: `docker compose stop payments`.
2. Nora books again: R7 for 20-22 November.
3. The saga holds the room: R103 Pending, and its run.
4. The saga asks for the deposit under c-R103, and no answer comes.
5. The app keeps trying for a few seconds, then gives up. It cannot know whether the card company took the money before it went down.
6. So the saga decides "not booked": R103 is Cancelled and the room is free again at once. The run is left compensating, owing a refund it cannot ask for yet.
7. Nora is told 503 DepositUnconfirmed. Unlike her first booking's email, this booking itself failed: a **call** made the card company part of the booking's failure domain.
8. You start the card company again. Nothing happens yet: P12c finishes an unfinished run only when the app starts.
9. You restart the app. It voids c-R103 at the card company - so a charge that turns up late is refused - and the run is compensated. Nora paid nothing. Keep this in mind for Payments in Step 5: taking it out of the app would put one more program on this path.

**Legend:**
- **You.** The student at the laptop. In this diagram: You, running docker compose in the hotel-booking folder, and restarting the app.
- **Phone.** A guest using a device that talks to the hotel app. In this diagram: Nora's phone: curl.exe sending docs/requests/nora-r7.json.
- **Program.** One running program: a process you can start, stop and release on its own. In this diagram: Your P12c app, running the booking saga - and, after its restart, finishing the run.
- **Database.** A database server and the tables in it. In this diagram: The db service: R103 and its saga run.
- **Card company.** Another company's system that holds the guests' money and commits every charge at once. In this diagram: The payments service, stopped and started by you.
- **PostgreSQL logo.** The product the component runs. In this diagram: The hotel database and the card company's database run PostgreSQL 18.
- **Solid arrow with a number.** A request or a write, in the order of its number. In this diagram: Arrows 1-3, 5, 7 and 8: your commands, the booking, the saga's writes, and the void on the next start.
- **Red arrow with a cross.** A message that was sent and never arrived. In this diagram: Arrow 4: the charge that gets no answer.
- **Bracket beside a line.** A stretch of time one component spends waiting. In this diagram: The few seconds the app keeps trying before it gives up.
- **Dashed arrow.** A reply to an earlier request. In this diagram: Arrow 6: the 503 Nora is told.
- **Grey icon marked "down".** The component has stopped and answers nothing. In this diagram: The card company while it is stopped.
- **Badge above an icon.** What that component holds or shows at this step. In this diagram: What a store holds, or owes, at that step.
- **Dashed vertical line.** Time for one component, running downwards. In this diagram: Time runs downwards. Lower on a line is later.
- **Moving dot.** A message travelling during the current step. In this diagram: The dot runs along the arrow being sent in this step.

### Two crossings, two failures

An event keeps the far side out of the booking's failure domain. A call puts it in: whatever the booking waits for, the booking fails with.

| Crossing | Kind | Far side down | The booking | The guest is told |
| --- | --- | --- | --- | --- |
| booking → email | event | broker stopped | confirmed; the note waits in the outbox | 201 at once; the email comes seconds after the broker is back |
| booking → card company | call | card company stopped | not booked: R103 Cancelled at once; a refund is owed until the app next starts | 503 DepositUnconfirmed, after a few seconds of trying |

### Completed example: what you see

### docker compose, curl.exe and psql

```text
docker compose stop broker

curl.exe -i -X POST http://localhost:5080/reservations -H "Content-Type: application/json" --data "@docs/requests/nora-r8.json"
HTTP/1.1 201 Created

{"id":"R102","status":"Confirmed","notificationFailed":false}

-- the hotel database
SELECT id, event, reservation_id, sent FROM outbox ORDER BY id;
  id  |      event       | reservation_id | sent 
------+------------------+----------------+------
 9001 | BookingConfirmed | R101           | t
 9002 | BookingConfirmed | R102           | f
(2 rows)

docker compose start broker

-- a few seconds later
SELECT id, event, reservation_id, sent FROM outbox ORDER BY id;
  id  |      event       | reservation_id | sent 
------+------------------+----------------+------
 9001 | BookingConfirmed | R101           | t
 9002 | BookingConfirmed | R102           | t
(2 rows)

SELECT note_id, reservation_id FROM emails ORDER BY note_id;
 note_id | reservation_id 
---------+----------------
    9001 | R101
    9002 | R102
(2 rows)

docker compose stop payments

curl.exe -i -X POST http://localhost:5080/reservations -H "Content-Type: application/json" --data "@docs/requests/nora-r7.json" -w "\n%{time_total}\n"
HTTP/1.1 503 Service Unavailable

{"title":"DepositUnconfirmed","status":503,"detail":"The card company did not answer, so nothing was booked. Any deposit it took will be refunded."}
6.047203

-- the hotel database
SELECT reservation_id, state, outcome, charge_request, refund_request, updated_at FROM saga_runs WHERE reservation_id = 'R103';
 reservation_id |    state     |      outcome       | charge_request | refund_request |          updated_at           
----------------+--------------+--------------------+----------------+----------------+-------------------------------
 R103           | compensating | DepositUnconfirmed | c-R103         | r-R103         | 2026-12-01 12:38:58.384344+00
(1 row)

SELECT id, status FROM reservations WHERE id = 'R103';
  id  |  status   
------+-----------
 R103 | Cancelled
(1 row)

docker compose start payments

# Terminal 1: stop the app (Stop-Process, as in P12c) and start it again. It prints:
Recovery: R103 was compensating, now compensated.

-- the card company's database
SELECT request_id, reservation_id, kind, amount FROM charges WHERE reservation_id = 'R103';
 request_id | reservation_id | kind | amount 
------------+----------------+------+--------
 c-R103     | R103           | void |   0.00
(1 row)

SELECT guest_email, balance FROM accounts WHERE guest_email = 'nora@example.com';
   guest_email    | balance 
------------------+---------
 nora@example.com |  260.00
(1 row)
```

### Your turn · break each side once

The app keeps running in Terminal 1 the whole time.

1. Stop the broker: `docker compose stop broker`.
2. Book for Nora: `curl.exe -i -X POST http://localhost:5080/reservations -H "Content-Type: application/json" --data "@docs/requests/nora-r8.json"` - 201, R102.
3. In `docker compose exec db psql -U hotel -d hotel`: `SELECT id, event, reservation_id, sent FROM outbox ORDER BY id;` - note 9002 is not sent.
4. Start the broker: `docker compose start broker`. Wait a few seconds and run the same query: 9002 is sent, and `SELECT note_id, reservation_id FROM emails ORDER BY note_id;` has it.
5. Stop the card company: `docker compose stop payments`. Book again for Nora, with a timer: `curl.exe -i -X POST http://localhost:5080/reservations -H "Content-Type: application/json" --data "@docs/requests/nora-r7.json" -w "\n%{time_total}\n"` - 503 DepositUnconfirmed, and the seconds it tried.
6. Read R103's run and reservation in the hotel database (the queries are in the completed example): compensating, and Cancelled.
7. Start the card company again: `docker compose start payments`. Then restart the app: stop it with `Stop-Process -Id (Get-NetTCPConnection -LocalPort 5080 -State Listen).OwningProcess -Force` and start it again. It prints `Recovery: R103 was compensating, now compensated.`, and the card company holds c-R103 as a void.
8. In `docs/service-boundaries.md`, add `## What fails with what`: one line for each failure - what the booking did, what the guest was told, and whether the far side is in the booking's failure domain.

**When you finish, you have:** Two failures you caused and watched, and two lines saying what each did to a booking.

### Completed example: docs/service-boundaries.md, failures

### docs/service-boundaries.md

```text
## What fails with what

- Broker stopped (an event): Nora's booking R102 was answered 201 at once. Note 9002 waited unsent in the outbox and was emailed seconds after the broker came back. The email's failure stayed on its side of the line.
- Card company stopped (a call): her second booking, R103, was answered 503 DepositUnconfirmed after a few seconds of trying, and was Cancelled at once. The refund it owed was settled when the app next started: c-R103 became a void, and Nora paid nothing. Because the booking waits for it, the card company is in the booking's failure domain.
```
### Explanation

So why is the deposit not an event too? Because the booking needs its answer before it can tell the guest anything: "booked" is only true once the money is taken. An event fits when the sender does not need the outcome to finish its own job - the booking is finished whether or not the email has gone out yet. Choosing call or event is choosing what the booking is allowed to not know yet.



---

## 6. Step 5 · The scorecard

Three real choices: keep one app, take Payments out, or take Notifications out. Score each against the quality scenarios you wrote in P05, then count what each costs to run.





### One new scenario: release independence

P05's six scenarios have nothing about releasing one part alone, so add a seventh in the same format.

### docs/quality-scenarios.md, at the end

```text
## S7 · Release independence: an email change does not restart bookings

| Part | S7 |
|---|---|
| Source | The hotel's marketing team |
| Stimulus | Changes the wording of the confirmation email |
| Environment | Every week, while guests are booking |
| Artifact | The Notifications module and the program that runs it |
| Response | The new email is live the same day; the booking API keeps answering |
| Measure | 0 restarts of the booking API for an email change |
| Checked in | P13 (scored), P17 (built) |
```

### Completed example: Payments, scored

**+** the choice helps the scenario, **0** it changes nothing, **−** it makes it worse. Every score has a reason you could defend.

| Scenario | Take Payments out | Why |
| --- | --- | --- |
| S1 · Performance | 0 | Search touches neither payments nor emails. |
| S2 · Data integrity | 0 | The exclusion constraint stays in the hotel database. |
| S3 · Availability | − | A booking would wait on one more program: the payments service, then the card company. |
| S4 · Security | − | One more program on the network to protect - and it handles money. |
| S5 · Modifiability | 0 | SMS confirmations do not touch payments. |
| S6 · Sustainability | − | One more program running all day for one call per booking. |
| S7 · Release | − | Email changes still restart the booking app: Payments is not what changes weekly. |

**The six parts of a quality scenario** In short: A quality scenario turns a wish like “reliable” into a situation you can test, with a number. The six parts are: who or what causes it (source), what happens (stimulus), when (environment), which part of the app is hit (artifact), what the app must do (response), and the number that proves it (measure).

1. Source: the email provider. Stimulus: it stops answering.
2. Environment: for 10 minutes, during normal bookings.
3. Artifact: BookingService.Reserve and the notification sender.
4. Response: every valid booking is still Accepted and saved; the failed message is reported.
5. Measure: 0 lost bookings; every failure counted. The P04 test below already proves it for one booking.

C#:

```text
    [Fact]
    public void A_failed_confirmation_keeps_the_booking()
    {
        var (service, store, _) = NewService(failingSender: true);
        var result = service.Reserve(Maya, R7, Nov(12, 14));
        Assert.Equal("Accepted R101", result.ToString());
        Assert.True(result.NotificationFailed);
        Assert.Equal(1, store.Count);
    }
```

Python:

```text
    def test_a_failed_confirmation_keeps_the_booking(self):
        service, store, _ = new_service(failing_sender=True)
        result = service.reserve(MAYA, R7, nov(12, 14))
        self.assertEqual("Accepted R101", str(result))
        self.assertTrue(result.notification_failed)
        self.assertEqual(1, store.count())
```

Java:

```text
    @Test
    void a_failed_confirmation_keeps_the_booking() {
        Fixture fixture = newService(true);
        BookingResult result = fixture.service().reserve(MAYA, R7, nov(12, 14));
        assertEquals("Accepted R101", result.toString());
        assertTrue(result.notificationFailed());
        assertEquals(1, fixture.store().count());
    }
```

Go:

```text
func TestAFailedConfirmationKeepsTheBooking(t *testing.T) {
	service, store, _ := newService(true)
	result := service.Reserve(maya, r7, nov(12, 14))
	if result.String() != "Accepted R101" {
		t.Errorf("got %q, want %q", result.String(), "Accepted R101")
	}
	if !result.NotificationFailed {
		t.Error("the result should report the failed confirmation")
	}
	if store.Count() != 1 {
		t.Errorf("saved %d reservations, want 1", store.Count())
	}
}
```

JavaScript:

```text
test('a failed confirmation keeps the booking', async () => {
  const { service, store } = newService(true);
  const result = await service.reserve(maya, r7, nov(12, 14));
  assert.equal(String(result), 'Accepted R101');
  assert.equal(result.notificationFailed, true);
  assert.equal(store.count, 1);
});
```

Dart:

```text
  test('a failed confirmation keeps the booking', () async {
    final fixture = newService(failingSender: true);
    final result = await fixture.service.reserve(maya, r7, nov(12, 14));
    expect('$result', 'Accepted R101');
    expect(result.notificationFailed, isTrue);
    expect(fixture.store.count, 1);
  });
```

### What each choice costs to run

These are counts, not measurements: they follow from the plan (4 email changes and 1 booking change a month) and from the app you traced in Step 1.

| Cost (counted from the plan) | Stay one app | Take Payments out | Take Notifications out |
| --- | --- | --- | --- |
| Restarts of the booking app a month | 5 | 5 | 1 |
| Programs to start, update and watch | 1 | 2 | 2 |
| Hotel databases to run and back up | 1 | 1 or 2 | 2 |
| Programs a booking waits on | 2: hotel database, card company | 3: + the payments service | 2: unchanged |
| New contracts between the hotel's own programs, each with its own tests | 0 | 1: charge and refund | 1: the note |

### Your turn · fill your scorecard

1. Add S7 to the end of `docs/quality-scenarios.md`, as above.
2. Create `docs/scorecard.md` from the template in the completed example below.
3. Fill the "Stay one app" and "Take Notifications out" columns for S1-S7: a score and a one-line reason in each cell. Use your Step 4 evidence for S3.
4. Check the cost table against your own app. If your plan for next month is different, change the numbers and say why.
5. Write the last line: which choice wins, and on which scenarios it wins.

**When you finish, you have:** A scorecard with a score and a reason in every cell, and costs counted from a plan you stated.

### Completed example: the docs/scorecard.md template

### docs/scorecard.md

```text
# Scorecard: what to take out of the hotel app

Plan for next month (an assumption): 4 email changes, 1 booking-rule change.

| Scenario | Stay one app | Take Payments out | Take Notifications out |
|---|---|---|---|
| S1 · Performance | ... | 0 Search touches neither payments nor emails. | ... |
| S2 · Data integrity | ... | 0 The exclusion constraint stays in the hotel database. | ... |
| S3 · Availability | ... | − A booking would wait on one more program: the payments service, then the card company. | ... |
| S4 · Security | ... | − One more program on the network to protect - and it handles money. | ... |
| S5 · Modifiability | ... | 0 SMS confirmations do not touch payments. | ... |
| S6 · Sustainability | ... | − One more program running all day for one call per booking. | ... |
| S7 · Release | ... | − Email changes still restart the booking app: Payments is not what changes weekly. | ... |

| Cost (counted from the plan) | Stay one app | Take Payments out | Take Notifications out |
|---|---|---|---|
| Restarts of the booking app a month | 5 | 5 | 1 |
| Programs to start, update and watch | 1 | 2 | 2 |
| Hotel databases to run and back up | 1 | 1 or 2 | 2 |
| Programs a booking waits on | 2: hotel database, card company | 3: + the payments service | 2: unchanged |
| New contracts between the hotel's own programs, each with its own tests | 0 | 1: charge and refund | 1: the note |

Winner: ... - it wins on ...
```
### Explanation

This is a small version of what architects call a trade-off analysis: you do not ask which choice is best, you ask what each one does to scenarios you already agreed matter. Most scores come out 0 - and that is useful, because it shows how little of the app a split actually touches. The decision rests on the few rows that are not 0, and on whether their gain is worth the costs underneath.



---

## 7. Step 6 · The decision

An ADR records the decision, what it costs, what you rejected - and what would make you change your mind.





### The boundary the completed example decides on

### Diagram: Step 6: the boundary ADR-009 draws - Notifications as its own service

The booking side does not change: the outbox and the relay stay with the reservation. The email service becomes its own program with its own database, and the note on the broker becomes a contract two teams keep.

Diagram as text:

Step 1: Maya books R7. The hotel app does exactly what it did before: hold, charge, confirm. Step 2: The reservation and note 9001 still commit together in the hotel database. The outbox and the relay stay on the booking side. Step 3: The relay publishes the note. Its fields - guest email, room, dates - are now a **contract**: the notification team may rely on them, and the booking team may not rename one without asking. Step 4: The notification service is its own program. Marketing releases it every week; the booking app is not restarted. Step 5: It keeps `emails` in its own database. Nothing of the booking team's is written by anybody else. Step 6: The price: one more program and one more database to run, deploy, back up and watch, and a contract test to keep the note's fields honest. Step 5's scorecard is where you decide it is worth it - or not.

**Step by step:** The completed example's decision, drawn. Compare it with the map on the welcome page: only the right-hand side has changed.

1. Maya books R7. The hotel app does exactly what it did before: hold, charge, confirm.
2. The reservation and note 9001 still commit together in the hotel database. The outbox and the relay stay on the booking side.
3. The relay publishes the note. Its fields - guest email, room, dates - are now a **contract**: the notification team may rely on them, and the booking team may not rename one without asking.
4. The notification service is its own program. Marketing releases it every week; the booking app is not restarted.
5. It keeps `emails` in its own database. Nothing of the booking team's is written by anybody else.
6. The price: one more program and one more database to run, deploy, back up and watch, and a contract test to keep the note's fields honest. Step 5's scorecard is where you decide it is worth it - or not.

**Legend:**
- **Phone.** A guest using a device that talks to the hotel app. In this diagram: Maya's phone, sending docs/requests/maya-r7.json.
- **Program.** One running program: a process you can start, stop and release on its own. In this diagram: Two programs now: the hotel app (booking side) and the notification service.
- **Database.** A database server and the tables in it. In this diagram: Two databases of the hotel's own: the booking team's, without `emails`, and the notification service's.
- **Card company.** Another company's system that holds the guests' money and commits every charge at once. In this diagram: The payments service, unchanged.
- **Broker.** A store of messages that hands each one on to whoever reads it. In this diagram: The broker service: the stream notes, now the contract between two teams.
- **Email service.** The part that sends the guests' emails. In this diagram: The notification service: P12c's email service in a program of its own.
- **PostgreSQL logo.** The product the component runs. In this diagram: The hotel database and the card company's database run PostgreSQL 18.
- **Redis logo.** The product the component runs. In this diagram: The broker is a second Redis 8, written to disk on every note.
- **Solid arrow with a number.** A request or a write, in the order of its number. In this diagram: Arrows 1-3 and 6: the booking, its commit, the charge, and the notification service's own write.
- **Dotted green arrow.** Data sent on without waiting for an answer. In this diagram: Arrows 4 and 5: the note, published and delivered without anybody waiting.
- **Badge above an icon.** What that component holds or shows at this step. In this diagram: What each component holds, or what it costs, at that step.
- **Moving dot.** A message travelling during the current step. In this diagram: The dot runs along the arrow being sent in this step.

### Completed example: ADR-009

### docs/adr-009-notifications-service.md

```text
# ADR-009: Notifications becomes its own service; everything else stays in one app

## Status
Accepted (P13). Builds on ADR-008.

## Context
- The marketing team plans to change the confirmation email every week; the booking rules change about once a month. Both are the hotel's plan, not measurements.
- The email service already gets everything it needs from one event, the note on the broker (P12c). It reads nothing else of the booking's, and writes one table, `emails`, which lives in the booking team's database.
- Today every email change is a release of the whole app: 5 restarts of the booking API a month, 4 of them for emails.
- Payments is a call the booking waits on: with the card company down, a booking fails with 503 DepositUnconfirmed (Step 4). Its rules change rarely.

## Decision
Take Notifications out of the app as its own program, the notification service, with its own database for `emails`. It keeps reading the note from the broker. The outbox and the relay stay with the booking: they must commit with the reservation.

Rooms, Reservations and Payments stay in one app.

## Consequences
- An email change is released without restarting the booking API: 1 booking-app restart a month instead of 5 (counted from the plan).
- A crash in the email code no longer stops bookings (S3), and SMS can be added inside the notification service alone (S5).
- One more program and one more database to run, update, back up and watch (S6 gets slightly worse).
- The note's fields - reservation id, guest email, room, dates - become a contract between two teams. Renaming one needs both teams, and a contract test checks the note on every release.
- The notification service can no longer join `emails` with `reservations`: anything it needs about a booking must travel in the note.

## Rejected
- Taking Payments out: one more program on a path the booking waits for (S3 worse), with no release benefit, because its rules change rarely.
- Every module its own service: four programs and four databases to buy independent releases nobody has asked for; the confirm step, which checks the room is in service in the same transaction as the reservation, would become a call.
- Staying one app: 4 of every 5 booking-app releases would be for emails, and each needs both teams to agree on the day.

## What would change our mind
- Email changes drop to about once a month: the release benefit is gone; stay one app.
- One developer runs everything: a second program costs more than it saves.
- The card company, or the way deposits work, starts changing every week: score Payments again.
```

### Your turn · write ADR-009

Your scorecard decides, not the completed example. If it says "stay one app", your ADR says so: name it `docs/adr-009-stay-one-app.md`.

1. Create your ADR-009 with Status, Context, Decision, Consequences, Rejected and What would change our mind, in your own words and with your own numbers.
2. In Consequences, name at least one thing that gets worse.
3. In What would change our mind, name a number from your scorecard that would flip the decision.
4. Under `# P13 design notes` in `docs/design-notes.md`, write one line: the first thing a team would have to agree on before the notification service could be released alone.

**When you finish, you have:** ADR-009 that follows from your scorecard, and one design note.
### Explanation

The section people skip is "What would change our mind", and it is the one that keeps an ADR honest. A decision made for a weekly email change should be revisited when the changes become monthly; a decision made for a team of six should be revisited when the team is one person. Writing the reversal down now means nobody has to argue about it later - they only have to check the number.



---

## 8. Check your project and see what comes next

Your hotel-booking folder now holds the evidence for a decision: what runs, who owns what, what fails with what, and what each choice would cost.





### The finished folder

### hotel-booking, end of P13

```text
hotel-booking/
  docs/
    adr-001-modular-monolith.md ... adr-008-sagas-and-one-database.md
    adr-009-notifications-service.md     new: the decision (Step 6)
    design-notes.md                      a "# P13 design notes" heading at the bottom
    diagrams.drawio                      new page: Service boundaries (Step 3)
    quality-scenarios.md                 S7 added (Step 5)
    scorecard.md                         new (Step 5)
    service-boundaries.md                new (Steps 1-4)
    requests/ ...                        unchanged
  (the P12c code, docker-compose.yml and db/ - unchanged)
```

### Check before you leave

| Check | How |
| --- | --- |
| 48 green checks, no code changed | Your test command; the only files you changed are in docs/. |
| The inventory | Every store in docs/service-boundaries.md, with who writes each table. |
| The boundary map | The draw.io page "Service boundaries": every capability with its owner and tables, every crossing marked call or event. |
| The scorecard | A score and a reason in every cell; costs counted from a stated plan. |
| The decision follows from the scorecard | ADR-009 names what gets worse and the number that would reverse it - whichever way you decided. |

### What comes next

**P14** makes Notifications a clean module first: it owns the `emails` table, everything reaches it through its public contract, and an architecture test fails the build if any other module touches `emails`. The move out, with its own database and a way back, comes in **P17**, after L08 and L09. If your ADR said "stay one app", P14 is still the right next step: a clean module is what staying well looks like.

Keep this folder - P14 starts from it.
### Explanation

If two pairs decided differently, compare their plans first, not their verdicts. A pair that assumed monthly email changes and a pair that assumed weekly ones should disagree - that is the scorecard working. Two pairs with the same plan and different decisions have a score with a weak reason somewhere; find it together.
