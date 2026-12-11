# P11 · Activity sheet

## 1. P11 · The guest who was told her own room is taken

P10 left the booking fast and the email on a queue. It left one thing unanswered: what the app should do when a guest presses Book again because the first answer never arrived.





### Where we are

Your hotel-booking folder has the P10 project: the app on `http://localhost:5080`, PostgreSQL and Redis in Docker, 22 green checks, the booking rule enforced by the database, the confirmation email on a bounded queue, and `docs/adr-004-notification-concurrency.md`.

### Why that is a problem now

| What the hotel needs | What the P10 app does |
| --- | --- |
| A guest whose reply was lost to be told she has her room | Each `POST /reservations` is a new request. When Maya retries a booking that was saved, P09’s rule refuses it with `409 Unavailable` — the room is taken, by Maya. Her phone says she has no room; the hotel holds one for her. |
| A client that can retry when it gets no answer | There is nothing to make a retry safe, so the only honest advice to a client is “do not retry” — which means a lost reply loses the booking. |
| Retries that do not make an overload worse | Nothing in the app or its clients spreads retries out, so every client that fails together comes back together. |

### Today’s plan

| Step | What you do | What it adds to the project folder |
| --- | --- | --- |
| 1 · Make the bug real | Write a test that drops the reply and retries, and watch the retry get 409 for Maya’s own room | A failing test in your test file |
| 2 · A table for the keys | Add idempotency_keys, with the key as the primary key | db/init.sql gains one table |
| 3 · Claim the key with the booking | Both writes in one transaction, so a repeated key collides in the database | The key store, and a changed unit of work |
| 4 · Answer the retry | Treat the duplicate-key error as the signal and return the first answer | A retry gets the booking it already made |
| 5 · A key, a different request | Compare the stored request hash and answer 422 when it differs | A reused key is reported, not guessed at |
| 6 · Retry without a storm | A retry helper with backoff, full jitter and a deadline | The retry helper, and a test that it stops |
| 7 · Write ADR-005 | Record the decision, what it costs and what it does not cover | docs/adr-005-idempotent-booking.md |

### How you work today

Work in pairs on one laptop, in the hotel-booking folder from P10, in the same language as before. Swap who types at every new step.

You need Docker Desktop running, your editor, and two terminals in the hotel-booking folder: one for the app, one for the tests. Nothing new is downloaded today.

If you missed P10: download the P10 runnable code in your language from the P10 lesson page and start from that.

### Completed example: the whole mechanism, as SQL

Every language does exactly this, in its own idiom. Read it now; you will build it across Steps 2 to 5.

### What your booking endpoint will do

```text
BEGIN;
  -- 1. Claim the key. It is the primary key, so a second request carrying the same
  --    key waits here until this transaction ends.
  INSERT INTO idempotency_keys (key, request_hash)
  VALUES ('k-7f3a', md5('Maya|maya@example.com|R7|2026-11-12|2026-11-14'));

  -- 2. Do the booking, exactly as P09 and P10 left it.
  INSERT INTO reservations (id, guest_name, guest_email, room, check_in, check_out, status)
  VALUES ('R101', 'Maya', 'maya@example.com', 'R7', '2026-11-12', '2026-11-14', 'Confirmed');

  -- 3. Remember the answer next to the key.
  UPDATE idempotency_keys SET reservation_id = 'R101' WHERE key = 'k-7f3a';
COMMIT;

-- If step 1 fails with "duplicate key", this is a retry. Do not book:
SELECT reservation_id, request_hash FROM idempotency_keys WHERE key = 'k-7f3a';
--   the same hash    -> answer 201 with R101 again
--   a different hash -> answer 422: the key was reused for a different booking
```

### Your turn · open your project

1. Start Docker Desktop and wait until it says “Engine running”.
2. Open your hotel-booking folder in your editor, and open two terminals in the same folder.
3. In the first terminal run `docker compose up -d`, then your P10 checks: 22 green (Python: 19 tests, then “Contracts: 3 kept”).
4. Open `docs/adr-004-notification-concurrency.md` and read its Consequences section. Today adds a fifth ADR beside it.
5. Open `docs/design-notes.md` and add a new heading at the bottom: `# P11 design notes`

**When you finish, you have:** Docker running, your P10 project open with 22 green checks, and a “P11 design notes” heading.
### Explanation

Nothing today changes the booking rule. P09’s exclusion constraint still stops two bookings of one room for the same nights; what you add makes a repeated request get the answer the first one got, instead of being refused by that same rule. The two solve different problems and you need both.



---

## 2. Step 1 · Make the bug real

Before you fix anything, write the test that proves there is something to fix — and watch it fail.





### What the test does

### Diagram: Step 1's test: the reply is ignored, the client retries, and the retry is told the room is taken

P09's rule sees R7 already booked for those nights — by Maya's first attempt — and refuses the retry with 409. One booking exists, and the guest is told she has none.

Diagram as text:

Step 1: The test sends Maya's booking for R7, 12–14 November, with the header `Idempotency-Key: k-7f3a`. The P10 app has never heard of that header and ignores it. Step 2: The app stores reservation R101. P09's exclusion constraint checks that nobody else has R7 on those nights — nobody has. Step 3: The app answers 201 with R101. The test keeps the answer but acts as if it never arrived — exactly what Maya's phone saw in the tunnel. Step 4: A client with no answer sends the same request again. Same body, same key. Step 5: The P10 app has no idea this is a repeat. It treats it as a new booking and tries to insert R102 for R7, 12–14 November. Step 6: P09's rule does its job: R7 is already booked for those nights, so PostgreSQL refuses the row with error 23P01. It is right — the room is taken. By Maya. Step 7: The app answers `409 Unavailable`. On Maya's phone: "this room is not available". In the hotel's database: a confirmed booking in her name. Step 8: The test expected the retry to get the same 201 R101 as the first attempt, so it **fails**. That red test is Step 1's deliverable. Note what it does not fail on: there is exactly one booking. Counting rows would pass today and prove nothing.

**Step by step:** Your test plays Maya's phone. It sends one booking, behaves as if the reply never arrived, and sends it again.

1. The test sends Maya's booking for R7, 12–14 November, with the header `Idempotency-Key: k-7f3a`. The P10 app has never heard of that header and ignores it.
2. The app stores reservation R101. P09's exclusion constraint checks that nobody else has R7 on those nights — nobody has.
3. The app answers 201 with R101. The test keeps the answer but acts as if it never arrived — exactly what Maya's phone saw in the tunnel.
4. A client with no answer sends the same request again. Same body, same key.
5. The P10 app has no idea this is a repeat. It treats it as a new booking and tries to insert R102 for R7, 12–14 November.
6. P09's rule does its job: R7 is already booked for those nights, so PostgreSQL refuses the row with error 23P01. It is right — the room is taken. By Maya.
7. The app answers `409 Unavailable`. On Maya's phone: "this room is not available". In the hotel's database: a confirmed booking in her name.
8. The test expected the retry to get the same 201 R101 as the first attempt, so it **fails**. That red test is Step 1's deliverable. Note what it does not fail on: there is exactly one booking. Counting rows would pass today and prove nothing.

**Legend:**
- **Your test.** Code that sends requests and checks the answers. In this diagram: The Step 1 test, acting as Maya's phone.
- **App instance.** One running copy of the hotel API. In this diagram: Your P10 app on localhost:5080.
- **Database.** A whole database server. In this diagram: PostgreSQL with P09's exclusion constraint: no two confirmed bookings of one room share a night.
- **PostgreSQL logo.** The product the component runs. In this diagram: The database from your docker-compose.yml.
- **Solid arrow with a number.** A request or a write, in the order of its number. In this diagram: Arrows 1, 2, 4 and 5: the two POSTs, and the two INSERTs the app makes for them.
- **Dashed arrow.** A reply to an earlier request. In this diagram: Arrows 3, 6 and 7: the 201 the test ignores, the refusal, and the 409.
- **Dashed vertical line.** Time for one component, running downwards. In this diagram: Time runs downwards. Lower on a line is later.
- **Folded note.** What is true at that moment. In this diagram: What the test asserts, and that it fails today.
- **Badge above an icon.** What that component holds or shows at this step. In this diagram: What the bookings table holds.
- **Moving dot.** A message travelling during the current step. In this diagram: The dot runs along the arrow being sent in this step.

### Why this comes first

A test written after the mechanism can pass without proving anything: you cannot tell whether it is green because the code works or because the test never exercised it.

**A test that fails now, and passes at the end of Step 4, is evidence.** That is the whole reason this step exists, and it is why you should not skip ahead.

### What the test has to do

| Step | Why |
| --- | --- |
| `POST /reservations` for Maya, R7, 12–14 November, with the header `Idempotency-Key: k-7f3a` | A perfectly ordinary booking. The P10 app ignores the header today, which is exactly the point. |
| Keep the reply, but act as if it never arrived | You do not need to break the network. Not looking at the response reproduces what Maya’s phone saw in the tunnel; the test keeps it only to compare later. |
| `POST` the identical request again, same key | This is what a client with no answer does. |
| Assert the second answer is `201` with the same body, and exactly one reservation exists | Today the second answer is `409 Unavailable`: P09’s rule sees R7 taken — by Maya. This assertion fails now and passes at the end of Step 4. |

### Completed example: the request the test sends, twice

### The booking

```text
POST /reservations
Idempotency-Key: k-7f3a
Content-Type: application/json

{"guestName":"Maya","guestEmail":"maya@example.com","room":"R7","checkIn":"2026-11-12","checkOut":"2026-11-14"}
```

### Completed example: the test, in your language

Everything Step 1 adds to your P10 test file, and nothing more. In every language it is a small helper that sends a POST with the `Idempotency-Key` header, and the test. Java, Go, JavaScript and Dart also need their test app to hand back its reservation store or to pass headers through, so that part is shown too; C# and Python already have it from P09. Your test app keeps P10’s unit of work — the key store arrives in Step 3.

Against your P10 app the second answer is 409, so this test fails — which is the point of Step 1. Every other check stays green.

### Added to your API test file

#### C#

```csharp
// ---------------------------------------------------------------- P11: safe retries

// A POST carrying an Idempotency-Key header, as a retry would send it.
private static HttpRequestMessage Booking(string key, object body) =>
    new(HttpMethod.Post, "/reservations")
    {
        Content = JsonContent.Create(body),
        Headers = { { "Idempotency-Key", key } },
    };

[Fact]
public async Task The_same_key_twice_makes_one_booking_and_returns_the_same_id()
{
    var (client, store) = await NewClientWithStore();

    var first = await client.SendAsync(Booking("k-7f3a", Maya));
    var retry = await client.SendAsync(Booking("k-7f3a", Maya));

    Assert.Equal(HttpStatusCode.Created, first.StatusCode);
    Assert.Equal(HttpStatusCode.Created, retry.StatusCode);
    Assert.Equal(await first.Content.ReadAsStringAsync(), await retry.Content.ReadAsStringAsync());
    Assert.Equal(1, store.Count); // the retry did not book again
}
```

#### Python

```python
class SafeRetryTests(unittest.TestCase):
    """P11: a booking that is sent twice is made once, and a retry loop knows when to stop."""

    @staticmethod
    def _book(client: TestClient, key: str, body: dict):
        """A POST carrying an Idempotency-Key header, as a retry would send it."""
        return client.post("/reservations", json=body, headers={"Idempotency-Key": key})

    def test_the_same_key_twice_makes_one_booking_and_returns_the_same_id(self) -> None:
        app, store = new_app()
        client = TestClient(app)

        first = self._book(client, "k-7f3a", MAYA)
        retry = self._book(client, "k-7f3a", MAYA)

        self.assertEqual(201, first.status_code)
        self.assertEqual(201, retry.status_code)
        self.assertEqual(first.content, retry.content)
        self.assertEqual(1, store.count(), "the retry did not book again")
```

#### Java

```java
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

// ...

static MockMvc newApp() {
    return newApp(new InMemoryReservationStore());
}

// The store is handed in so a test can count what was actually saved.
static MockMvc newApp(InMemoryReservationStore store) {
    Stats stats = new Stats();
    BookingService service = new BookingService(ROOMS, new CountingReservationStore(store, stats), new EmailNotificationSender());
    // A list in memory has nothing to save at the end of a request.
    return MockMvcBuilders.standaloneSetup(new HotelApi(ROOMS, work -> work.apply(service), stats, new AvailabilityCache(new InMemoryKeyValueStore()))).build();
}

// ...

// ---------------------------------------------------------------- P11: safe retries

// A POST carrying an Idempotency-Key header, as a retry would send it.
static MockHttpServletRequestBuilder booking(String key, String body) {
    return post("/reservations").contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key", key).content(body);
}

@Test
void the_same_key_twice_makes_one_booking_and_returns_the_same_id() throws Exception {
    InMemoryReservationStore store = new InMemoryReservationStore();
    MockMvc app = newApp(store);

    String first = app.perform(booking("k-7f3a", MAYA))
        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    String retry = app.perform(booking("k-7f3a", MAYA))
        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();

    assertEquals(first, retry);
    assertEquals(1, store.count(), "the retry did not book again");
}
```

#### Go

```go
// newAppWithStore also hands back the list store, so a test can count what was actually saved.
func newAppWithStore() (http.Handler, *reservations.InMemoryReservationStore) {
	hotelRooms := []rooms.Room{{Number: "R7", Type: "Standard"}, {Number: "R8", Type: "Deluxe"}}
	stats := &Stats{}
	list := &reservations.InMemoryReservationStore{}
	store := NewCountingReservationStore(list, stats)
	service := reservations.NewBookingService(hotelRooms, store, &notifications.EmailNotificationSender{}, 0)
	return New(hotelRooms, func(work func(*reservations.BookingService)) error {
		work(service)
		return nil // a list in memory has nothing to save at the end of a request
	}, stats, NewAvailabilityCache(inMemoryKeyValueStore{}), nil), list
}

// ...

// ---------------------------------------------------------------- P11: safe retries

// sendWithKey sends a POST carrying an Idempotency-Key header, as a retry would send it.
func sendWithKey(app http.Handler, key, body string) *httptest.ResponseRecorder {
	request := httptest.NewRequest("POST", "/reservations", strings.NewReader(body))
	request.Header.Set("Content-Type", "application/json")
	request.Header.Set("Idempotency-Key", key)
	response := httptest.NewRecorder()
	app.ServeHTTP(response, request)
	return response
}

func TestTheSameKeyTwiceMakesOneBookingAndReturnsTheSameID(t *testing.T) {
	app, store := newAppWithStore()

	first := sendWithKey(app, "k-7f3a", maya)
	retry := sendWithKey(app, "k-7f3a", maya)

	expect(t, first, 201, `{"id":"R101","status":"Confirmed","notificationFailed":false}`)
	expect(t, retry, 201, first.Body.String())
	if first.Body.String() != retry.Body.String() {
		t.Errorf("the retry answered %s, the first call %s", retry.Body.String(), first.Body.String())
	}
	if count := store.Count(); count != 1 {
		t.Errorf("%d reservations, want 1: the retry booked again", count)
	}
}
```

#### JavaScript

```javascript
// The web app with the in-memory stores and cache, on a free port of this laptop. send() makes one
// request, with any extra headers it is given.
// slowStepMs widens the gap between the check and the save, the way HOTEL_SLOW_STEP does for the
// real app; store is handed back so a test can count what was actually saved.
async function startApp(t, slowStepMs = 0) {
  const stats = new Stats();
  const store = new InMemoryReservationStore();
  const service = new BookingService(rooms, new CountingReservationStore(store, stats), new EmailNotificationSender(), slowStepMs);
  const cache = new AvailabilityCache(new InMemoryKeyValueStore());
  // A list in memory has nothing to save at the end of a request.
  const server = createApi(rooms, work => work(service), stats, cache).listen(0, 'localhost');
  await once(server, 'listening');
  t.after(() => server.close());
  const send = (method, path, body, headers = {}) => fetch(`http://localhost:${server.address().port}${path}`, {
    method, body: body && JSON.stringify(body), headers: { 'Content-Type': 'application/json', Connection: 'close', ...headers },
  });
  send.store = store;
  return send;
}

// ...

// ---------------------------------------------------------------- P11: safe retries

// A POST carrying an Idempotency-Key header, as a retry would send it.
const booking = (send, key, body) => send('POST', '/reservations', body, { 'Idempotency-Key': key });

test('the same key twice makes one booking and returns the same id', async t => {
  const send = await startApp(t);

  const first = await booking(send, 'k-7f3a', maya);
  const retry = await booking(send, 'k-7f3a', maya);

  assert.equal(first.status, 201);
  assert.equal(retry.status, 201);
  assert.equal(await retry.text(), await first.text());
  assert.equal(send.store.count, 1, 'the retry did not book again');
});
```

#### Dart

```dart
Future<Response> send(Handler app, String method, String path,
        [Object? body, Map<String, String> headers = const {}]) async =>
    app(Request(method, Uri.parse('http://localhost$path'),
        body: body == null ? null : jsonEncode(body),
        headers: {'content-type': 'application/json', ...headers}));

// ...

// ---------------------------------------------------------------- P11: safe retries

// A POST carrying an Idempotency-Key header, as a retry would send it.
Future<Response> booking(Handler app, String key, Object body) =>
    send(app, 'POST', '/reservations', body, {'Idempotency-Key': key});

test('the same key twice makes one booking and returns the same id', () async {
  final app = newAppWithStore();

  final first = await booking(app.handler, 'k-7f3a', maya);
  final retry = await booking(app.handler, 'k-7f3a', maya);

  expect(first.statusCode, 201);
  expect(retry.statusCode, 201);
  expect(await retry.readAsString(), await first.readAsString());
  expect(app.store.count, 1, reason: 'the retry did not book again');
});
```

### Your turn · write the failing test

Write it in your project’s API test file, in your own language, beside the booking and search tests.

1. Open your API test file — the one with the booking and search tests (in Go, `api/api_test.go`).
2. Add a test called `the_same_key_twice_makes_one_booking_and_returns_the_same_id` (in your language’s naming style).
3. In it: POST the booking above with the header `Idempotency-Key: k-7f3a`, keep the response, then POST the identical request again.
4. Assert both answers are `201`, the two bodies are identical, and the store holds exactly 1 reservation.
5. Run your checks. The new test must FAIL: the second answer is `409`, not `201`.
6. In `docs/design-notes.md`, under your P11 heading, write one line: what the test asserts, and what the second request gets today.

**When you finish, you have:** A failing test in your test file, and one line in docs/design-notes.md saying the retry gets 409 for Maya’s own room.
### Explanation

If your test passes straight away, it is not doing what you think. The usual cause is asserting only that one reservation exists: P09’s rule already guarantees that, so the count is 1 with or without today’s fix. What is wrong today is the answer the retry gets.



---

## 3. Step 2 · A table for the keys

One row per booking attempt a client has claimed, with the key as the primary key.





### The table

### Add this to db/init.sql

```text
-- P11 Step 2: one row per booking attempt a client has claimed.
-- key is the PRIMARY KEY, so a second request carrying it collides here rather than booking again.
CREATE TABLE idempotency_keys (
    key            text PRIMARY KEY,
    request_hash   text NOT NULL,
    reservation_id text,                -- R101, R102 ... filled in once the booking is made
    created_at     timestamptz NOT NULL DEFAULT now()
);
```

### Why each column is there

| Column | What it is for |
| --- | --- |
| `key` | The value the client sends in the `Idempotency-Key` header. It is the **primary key**, which is what makes a repeat collide instead of booking again — and what makes two simultaneous attempts wait for each other rather than both deciding they are first. |
| `request_hash` | A hash of the request this key was first used for, so Step 5 can tell a genuine retry from a key reused for something else. |
| `reservation_id` | The booking made under this key — `R101`, `R102`. It is `text` because this app’s reservation ids come from the `reservation_ids` sequence formatted with an `R`. It is empty until the booking is made, which is why Step 3 fills it in the same transaction. |
| `created_at` | When the key was first seen, so old keys can be deleted. Keys are kept 24 hours — comfortably longer than any client keeps retrying. **Delete them too early and a retry becomes a new booking.** |

### Why it is a separate table

It belongs to the Reservations module, next to the booking it describes, and it has nothing to do with rooms. Putting it in the `reservations` table instead would mean a booking row that exists before there is a booking.

### Your turn · add the table

1. Open `db/init.sql`.
2. Paste the `idempotency_keys` table above at the bottom of the file, after the `reservation_ids` sequence.
3. Recreate the database so the new file runs: `docker compose down -v`, then `docker compose up -d`.
4. Check it exists: `docker compose exec db psql -U hotel -d hotel -c "\d idempotency_keys"`.
5. Run your checks again. They are still 22 green and your Step 1 test still fails — nothing uses the table yet.

**When you finish, you have:** An idempotency_keys table in your database, your Step 1 test still failing, and the other checks still green.
### Explanation

`docker compose down -v` deletes the database volume, which is how db/init.sql gets run again — PostgreSQL only runs it when the data directory is empty. You lose the bookings you made while testing, which is fine today and is worth remembering when it is not.



---

## 4. Step 3 · Claim the key with the booking

Both writes in one transaction, or neither. This is the step that makes a repeated key collide; Step 4 then answers the collision.





### What one transaction buys

### Diagram: Step 3: the key and the booking are written by one transaction, so a second claim has to wait

The key is the primary key of its table. A retry that arrives while the first request is still working waits for that transaction, then finds the key taken.

Diagram as text:

Step 1: The first request opens **one transaction** for everything it writes. Nothing it writes is visible to anybody else until COMMIT. Step 2: It inserts the key `k-7f3a` with the hash of the request. The key is the table's **primary key**, so this row is now claimed. Step 3: A retry carrying the same key arrives now and tries the same INSERT. Step 4: PostgreSQL makes it **wait**: the key exists in a transaction that has not finished, so nobody can say yet whether it will stay. The retry is not racing — it is queued behind the primary key. Step 5: The first request makes the booking, exactly as P10 did: reservation R101. Step 6: It writes R101 next to the key, so the key now says which booking it produced. Step 7: COMMIT. The key and the booking become real together. If the server had died at any moment before this, neither row would exist — so there is never a key that points at a booking that was not made. Step 8: The commit releases the waiting retry, and its INSERT now fails with **23505, duplicate key**. That error is not a bug to hide: it is how the server learns the request has been seen before. Step 4 answers it.

**Step by step:** Two requests with the same key, a few milliseconds apart: the first attempt, and a retry the phone sent because it gave up waiting.

1. The first request opens **one transaction** for everything it writes. Nothing it writes is visible to anybody else until COMMIT.
2. It inserts the key `k-7f3a` with the hash of the request. The key is the table's **primary key**, so this row is now claimed.
3. A retry carrying the same key arrives now and tries the same INSERT.
4. PostgreSQL makes it **wait**: the key exists in a transaction that has not finished, so nobody can say yet whether it will stay. The retry is not racing — it is queued behind the primary key.
5. The first request makes the booking, exactly as P10 did: reservation R101.
6. It writes R101 next to the key, so the key now says which booking it produced.
7. COMMIT. The key and the booking become real together. If the server had died at any moment before this, neither row would exist — so there is never a key that points at a booking that was not made.
8. The commit releases the waiting retry, and its INSERT now fails with **23505, duplicate key**. That error is not a bug to hide: it is how the server learns the request has been seen before. Step 4 answers it.

**Legend:**
- **Request.** One HTTP request being handled by the app. In this diagram: The first attempt, and a retry with the same key.
- **Database.** A whole database server. In this diagram: PostgreSQL, holding idempotency_keys and reservations.
- **PostgreSQL logo.** The product the component runs. In this diagram: The database from your docker-compose.yml.
- **Solid arrow with a number.** A request or a write, in the order of its number. In this diagram: Arrows 1 to 7: the statements each request sends, in order.
- **Dashed arrow.** A reply to an earlier request. In this diagram: Arrow 8: the duplicate-key error the retry gets once the first transaction commits.
- **Dashed vertical line.** Time for one component, running downwards. In this diagram: Time runs downwards. Lower on a line is later.
- **Folded note.** What is true at that moment. In this diagram: The retry waiting on the claimed key.
- **Badge above an icon.** What that component holds or shows at this step. In this diagram: What the database holds, and what each request is doing.
- **Moving dot.** A message travelling during the current step. In this diagram: The dot runs along the arrow being sent in this step.

### The change to your request path

Your app already runs each request through something that opens a database session and saves what changed at the end — a unit of work. Today that becomes an **explicit transaction**, because you need the key claim to succeed or fail *now*, not when the request finishes.

In order: begin, insert the key, make the booking exactly as before, write the reservation id next to the key, commit.

### Completed example: the three statements

### Inside one transaction

```text
BEGIN;
  -- 1. Claim the key. It is the primary key, so a second request carrying the same
  --    key waits here until this transaction ends.
  INSERT INTO idempotency_keys (key, request_hash)
  VALUES ('k-7f3a', md5('Maya|maya@example.com|R7|2026-11-12|2026-11-14'));

  -- 2. Do the booking, exactly as P09 and P10 left it.
  INSERT INTO reservations (id, guest_name, guest_email, room, check_in, check_out, status)
  VALUES ('R101', 'Maya', 'maya@example.com', 'R7', '2026-11-12', '2026-11-14', 'Confirmed');

  -- 3. Remember the answer next to the key.
  UPDATE idempotency_keys SET reservation_id = 'R101' WHERE key = 'k-7f3a';
COMMIT;

-- If step 1 fails with "duplicate key", this is a retry. Do not book:
SELECT reservation_id, request_hash FROM idempotency_keys WHERE key = 'k-7f3a';
--   the same hash    -> answer 201 with R101 again
--   a different hash -> answer 422: the key was reused for a different booking
```

### Completed example: the unit of work, in your language

Your wiring file opens the transaction, gives the request both stores on that one transaction, and decides from the answer: a 2xx commits, anything else rolls back.

### Your wiring file

#### C#

```csharp
// One request: a fresh store over its own DbContext, counted for GET /stats; save what changed
// at the end. P11 wraps it in one transaction, shared by the reservations and the idempotency
// keys, and commits only when the request succeeded - so a refused booking leaves no key
// behind, and a crash midway leaves neither the key nor the booking.
IResult UnitOfWork(Func<BookingService, IIdempotencyStore, IResult> work)
{
    using var db = databases.CreateDbContext();
    using var transaction = db.Database.BeginTransaction();
    var store = new PostgresReservationStore(db, rooms);
    var keys = new PostgresIdempotencyStore(db);
    var result = work(new BookingService(rooms, new CountingReservationStore(store, stats), notifications, slowStepMs), keys);
    store.SaveChanges();
    if (result is IStatusCodeHttpResult { StatusCode: >= 200 and < 300 }) transaction.Commit();
    else transaction.Rollback();
    return result;
}
```

#### Python

```python
def unit_of_work(work: Callable[[BookingService, IdempotencyStore], Response]) -> Response:
    # One request: a fresh store over its own session, counted for GET /stats; save what changed
    # at the end. P11 makes it one transaction, shared by the reservations and the idempotency
    # keys, and commits only when the request succeeded - so a refused booking leaves no key
    # behind, and a crash midway leaves neither the key nor the booking.
    # If work raises, closing the session rolls the transaction back.
    with Session(engine) as session:
        transaction = session.begin()
        store = PostgresReservationStore(session, rooms)
        keys = PostgresIdempotencyStore(session)
        answer = work(BookingService(rooms, CountingReservationStore(store, stats), notifications,
                                     slow_step_seconds=slow_step), keys)
        store.save_changes()
        if 200 <= answer.status_code < 300:
            transaction.commit()
        else:
            transaction.rollback()
        return answer
```

#### Java

```java
// One request: a fresh store in its own transaction, counted for GET /stats; save what changed
// at the end. P11 shares that transaction - one connection - between the reservations and
// the idempotency keys, and commits only when the request succeeded, so a refused booking
// leaves no key behind, and a crash midway leaves neither the key nor the booking.
HotelApi.UnitOfWork unitOfWork = work -> transactions.execute(transaction -> {
    PostgresReservationStore store = new PostgresReservationStore(db, rooms);
    PostgresIdempotencyStore keys = new PostgresIdempotencyStore(db);
    var result = work.apply(new BookingService(rooms, new CountingReservationStore(store, stats), notifications, slowStepMs), keys);
    if (!result.getStatusCode().is2xxSuccessful()) {
        // A refused booking, a key reused on a different request, a reservation that is not
        // there: nothing this request did may be kept. Roll back.
        transaction.setRollbackOnly();
        return result;
    }
    store.saveChanges();
    return result;
});
```

#### Go

```go
// One request: a fresh store, counted for GET /stats; save what changed at the end. P11 wraps it
// in one transaction, shared by the reservations and the idempotency keys, and commits only when
// the answer is 2xx - so a refused booking leaves no key behind, and a crash midway leaves
// neither the key nor the booking.
unitOfWork := func(work func(*reservations.BookingService, reservations.IdempotencyStore) (api.Answer, error)) (api.Answer, error) {
	tx, err := pool.Begin(ctx)
	if err != nil {
		return api.Answer{}, err
	}
	// Rollback after a Commit does nothing, so this undoes the request's writes on every other
	// path - a 4xx answer, an error, a panic - and always gives the connection back to the pool.
	defer tx.Rollback(ctx)
	store := reservations.NewPostgresReservationStore(ctx, tx, hotelRooms)
	keys := reservations.NewPostgresIdempotencyStore(ctx, tx)
	answer, err := work(reservations.NewBookingService(hotelRooms, api.NewCountingReservationStore(store, stats), queue, slowStep), keys)
	if err != nil {
		return api.Answer{}, err
	}
	if err := store.SaveChanges(); err != nil {
		return api.Answer{}, err
	}
	if answer.Status >= 200 && answer.Status < 300 {
		if err := tx.Commit(ctx); err != nil {
			return api.Answer{}, err
		}
	}
	return answer, nil
}
```

#### JavaScript

```javascript
// One request: a fresh store, counted for GET /stats; save what changed at the end. P11 wraps it
// in one transaction on one pooled client, shared by the reservations and the idempotency keys,
// and commits only when the answer is 2xx - so a refused booking leaves no key behind, and a
// crash midway leaves neither the key nor the booking.
const unitOfWork = async work => {
  const client = await pool.connect();
  let broken = false;
  try {
    await client.query('BEGIN');
    const store = new PostgresReservationStore(client, rooms);
    const keys = new PostgresIdempotencyStore(client);
    const answer = await work(new BookingService(rooms, new CountingReservationStore(store, stats), notifications, slowStepMs), keys);
    await store.saveChanges();
    await client.query(answer.status >= 200 && answer.status < 300 ? 'COMMIT' : 'ROLLBACK');
    return answer;
  } catch (error) {
    // Undo whatever this request wrote. If even that fails, the connection itself is broken, and
    // release(true) below tells the pool to close it rather than hand it to the next request.
    await client.query('ROLLBACK').catch(() => { broken = true; });
    throw error;
  } finally {
    client.release(broken);
  }
};
```

#### Dart

```dart
// One request: a fresh store, counted for GET /stats; save what changed at the end. P11 wraps it
// in one transaction on one pooled connection, shared by the reservations and the idempotency
// keys, and commits only when the answer is 2xx - so a refused booking leaves no key behind, and
// a crash midway leaves neither the key nor the booking. runTx rolls back by itself when the work
// throws.
//
// The pool has one connection, and a transaction keeps it until the end, so requests to this
// instance take turns: a second request waits for the first one's COMMIT or ROLLBACK. A second
// attempt with the same key therefore meets the first one's committed key, never a half-made one.
Future<Response> unitOfWork(
        FutureOr<Response> Function(BookingService service, IdempotencyStore keys) work) =>
    pool.runTx((transaction) async {
      final store = PostgresReservationStore(transaction, rooms);
      final keys = PostgresIdempotencyStore(transaction);
      final answer = await work(
          BookingService(rooms, CountingReservationStore(store, stats), notifications,
              slowStep: slowStep),
          keys);
      await store.saveChanges();
      if (answer.statusCode < 200 || answer.statusCode >= 300) await transaction.rollback();
      return answer;
    });
```

### Completed example: the key store, and the one the tests use

The contract has three operations — claim, complete, release — and two implementations: the PostgreSQL one Step 4 shows, and an in-memory one the tests use, exactly as the reservations have a list store and a PostgreSQL store. The in-memory one checks and adds under one lock, which is its version of the primary key.

Your test app now creates one in-memory key store for the whole test and hands it to every request, the way the real app hands each request the PostgreSQL one.

### The key store contract, the in-memory store, then your test app using it

#### C#

```csharp
namespace HotelBooking.Reservations;

// What the server found when it tried to claim a key.
//   Claimed = true     nobody had used this key: this is a new request, so do the work
//   Claimed = false    the key is already there, with the hash and the answer stored under it
public record KeyClaim(bool Claimed, string? StoredHash = null, string? StoredReservationId = null);

// P11: the store of idempotency keys.
//
// It lives in the Reservations module, next to the reservations themselves, for one reason: the key
// and the booking must be written in the SAME transaction, and two modules holding two database
// connections cannot promise that. The key records which booking request produced which
// reservation, so this is its data.
public interface IIdempotencyStore
{
    // Try to claim the key. The key is the primary key of its table, so a second claim collides in
    // the database rather than in application code - which is also what makes two SIMULTANEOUS
    // attempts safe: the second waits for the first transaction to finish before it finds out.
    KeyClaim Claim(string key, string requestHash);

    // The booking succeeded: record which reservation this key produced.
    void Complete(string key, string reservationId);

    // The booking was refused, so the key must not stay behind: a later attempt has to be free to
    // try again. A rolled-back transaction would also undo the claim - this is the orderly case,
    // where nothing crashed and the server simply answered 409.
    void Release(string key);
}


namespace HotelBooking.Reservations.Internal;

// Keeps idempotency keys in a dictionary, the way InMemoryReservationStore keeps reservations in a
// list. The tests and the demo use it; the real app uses PostgresIdempotencyStore.
public class InMemoryIdempotencyStore : IIdempotencyStore
{
    private record Entry(string RequestHash, string? ReservationId);

    private readonly Dictionary<string, Entry> _keys = [];

    // The dictionary is the whole table here, so checking and adding under one lock is this
    // store's version of the primary key: two simultaneous claims cannot both succeed.
    private readonly Lock _gate = new();

    public KeyClaim Claim(string key, string requestHash)
    {
        lock (_gate)
        {
            if (_keys.TryGetValue(key, out var stored)) return new KeyClaim(false, stored.RequestHash, stored.ReservationId);
            _keys[key] = new Entry(requestHash, null);
            return new KeyClaim(true);
        }
    }

    public void Complete(string key, string reservationId)
    {
        lock (_gate) _keys[key] = _keys[key] with { ReservationId = reservationId };
    }

    // The booking was refused, so the key must not stay: a later attempt has to be free to try
    // again. In PostgreSQL the rolled-back transaction does this; here it is explicit.
    public void Release(string key)
    {
        lock (_gate) _keys.Remove(key);
    }
}


// slowStepMs widens the gap between the check and the save, the way HOTEL_SLOW_STEP does for
// the real app; the store is handed back so a test can count what was actually saved.
private static async Task<(HttpClient Client, InMemoryReservationStore Store)> NewClientWithStore(int slowStepMs = 0)
{
    var stats = new Stats();
    var store = new InMemoryReservationStore();
    var service = new BookingService(Rooms, new CountingReservationStore(store, stats), new EmailNotificationSender(), slowStepMs);
    var builder = WebApplication.CreateBuilder();
    builder.WebHost.UseTestServer();
    var app = builder.Build();
    var keys = new InMemoryIdempotencyStore(); // one store for the whole test, as one table serves a whole run
    HotelApi.Map(app, Rooms, work => work(service, keys), stats, new AvailabilityCache(new InMemoryKeyValueStore())); // a list in memory has nothing to save at the end of a request
    await app.StartAsync();
    return (app.GetTestClient(), store);
}
```

#### Python

```python
from __future__ import annotations

from dataclasses import dataclass
from typing import Protocol


@dataclass(frozen=True)
class KeyClaim:
    """What the server found when it tried to claim a key.

      claimed = True     nobody had used this key: this is a new request, so do the work
      claimed = False    the key is already there, with the hash and the answer stored under it
    """
    claimed: bool
    stored_hash: str | None = None
    stored_reservation_id: str | None = None


class IdempotencyStore(Protocol):
    """P11: the store of idempotency keys.

    It lives in the Reservations module, next to the reservations themselves, for one reason: the
    key and the booking must be written in the SAME transaction, and two modules holding two
    database connections cannot promise that. The key records which booking request produced which
    reservation, so this is its data.
    """

    def claim(self, key: str, request_hash: str) -> KeyClaim:
        """Try to claim the key.

        The key is the primary key of its table, so a second claim collides in the database rather
        than in application code - which is also what makes two SIMULTANEOUS attempts safe: the
        second waits for the first transaction to finish before it finds out.
        """
        ...

    def complete(self, key: str, reservation_id: str) -> None:
        """The booking succeeded: record which reservation this key produced."""
        ...

    def release(self, key: str) -> None:
        """The booking was refused, so the key must not stay behind: a later attempt has to be free
        to try again. A rolled-back transaction would also undo the claim - this is the orderly
        case, where nothing crashed and the server simply answered 409."""
        ...


class InMemoryIdempotencyStore:
    """Keeps idempotency keys in a dictionary, the way InMemoryReservationStore keeps reservations in
    a list. The tests use it; the real app uses PostgresIdempotencyStore below."""

    def __init__(self) -> None:
        # key -> (request hash, reservation id once the booking is made)
        self._keys: dict[str, tuple[str, str | None]] = {}
        # The dictionary is the whole table here, so checking and adding under one lock is this
        # store's version of the primary key: two simultaneous claims cannot both succeed.
        self._lock = threading.Lock()

    def claim(self, key: str, request_hash: str) -> KeyClaim:
        with self._lock:
            if key in self._keys:
                stored_hash, stored_reservation_id = self._keys[key]
                return KeyClaim(False, stored_hash, stored_reservation_id)
            self._keys[key] = (request_hash, None)
            return KeyClaim(True)

    def complete(self, key: str, reservation_id: str) -> None:
        with self._lock:
            self._keys[key] = (self._keys[key][0], reservation_id)

    def release(self, key: str) -> None:
        # The booking was refused, so the key must not stay: a later attempt has to be free to try
        # again. In PostgreSQL the rolled-back transaction does this; here it is explicit.
        with self._lock:
            self._keys.pop(key, None)

def new_app(slow_step_seconds: float = 0):
    """One app over one list store, so a test can look at the store afterwards."""
    store = InMemoryReservationStore()
    keys = InMemoryIdempotencyStore()  # one store for the whole test, as one table serves a whole run
    stats = Stats()
    rooms = [R7, R8]

    def unit_of_work(work):
        # A list in memory has nothing to save at the end of a request, and nothing to roll back.
        return work(BookingService(rooms, CountingReservationStore(store, stats), SilentNotificationSender(),
                                   slow_step_seconds=slow_step_seconds), keys)

    app = create_app(rooms, unit_of_work, stats, AvailabilityCache(InMemoryKeyValueStore()))
    return app, store
```

#### Java

```java
package hotelbooking.reservations;

// P11: the store of idempotency keys.
//
// It lives in the Reservations module, next to the reservations themselves, for one reason: the key
// and the booking must be written in the SAME transaction, and two modules holding two database
// connections cannot promise that. The key records which booking request produced which
// reservation, so this is its data.
public interface IdempotencyStore {
    // Try to claim the key. The key is the primary key of its table, so a second claim collides in
    // the database rather than in application code - which is also what makes two SIMULTANEOUS
    // attempts safe: the second waits for the first transaction to finish before it finds out.
    KeyClaim claim(String key, String requestHash);

    // The booking succeeded: record which reservation this key produced.
    void complete(String key, String reservationId);

    // The booking was refused, so the key must not stay behind: a later attempt has to be free to
    // try again. A rolled-back transaction would also undo the claim - this is the orderly case,
    // where nothing crashed and the server simply answered 409.
    void release(String key);
}


package hotelbooking.reservations.internal;

import hotelbooking.reservations.IdempotencyStore;
import hotelbooking.reservations.KeyClaim;
import java.util.HashMap;
import java.util.Map;

// Keeps idempotency keys in a map, the way InMemoryReservationStore keeps reservations in a list.
// The tests use it; the real app uses PostgresIdempotencyStore.
public class InMemoryIdempotencyStore implements IdempotencyStore {
    private record Entry(String requestHash, String reservationId) {}

    private final Map<String, Entry> keys = new HashMap<>();

    // The map is the whole table here, so checking and adding inside one synchronized block is this
    // store's version of the primary key: two simultaneous claims cannot both succeed.
    private final Object gate = new Object();

    @Override
    public KeyClaim claim(String key, String requestHash) {
        synchronized (gate) {
            Entry stored = keys.get(key);
            if (stored != null) return new KeyClaim(false, stored.requestHash(), stored.reservationId());
            keys.put(key, new Entry(requestHash, null));
            return new KeyClaim(true, null, null);
        }
    }

    @Override
    public void complete(String key, String reservationId) {
        synchronized (gate) {
            keys.put(key, new Entry(keys.get(key).requestHash(), reservationId));
        }
    }

    // The booking was refused, so the key must not stay: a later attempt has to be free to try
    // again. In PostgreSQL the rolled-back transaction does this; here it is explicit.
    @Override
    public void release(String key) {
        synchronized (gate) {
            keys.remove(key);
        }
    }
}


// The store is handed in so a test can count what was actually saved.
static MockMvc newApp(InMemoryReservationStore store) {
    Stats stats = new Stats();
    BookingService service = new BookingService(ROOMS, new CountingReservationStore(store, stats), new EmailNotificationSender());
    InMemoryIdempotencyStore keys = new InMemoryIdempotencyStore(); // one store for the whole test, as one table serves a whole run
    // A list in memory has nothing to save at the end of a request.
    return MockMvcBuilders.standaloneSetup(new HotelApi(ROOMS, work -> work.apply(service, keys), stats, new AvailabilityCache(new InMemoryKeyValueStore()))).build();
}
```

#### Go

```go
package reservations

// KeyClaim is what the server found when it tried to claim a key.
//
//	Claimed = true     nobody had used this key: this is a new request, so do the work
//	Claimed = false    the key is already there, with the hash and the answer stored under it
type KeyClaim struct {
	Claimed             bool
	StoredHash          string
	StoredReservationID string
}

// IdempotencyStore is P11's store of idempotency keys.
//
// It lives in the Reservations module, next to the reservations themselves, for one reason: the key
// and the booking must be written in the SAME transaction, and two modules holding two database
// connections cannot promise that. The key records which booking request produced which
// reservation, so this is its data.
//
// Every method returns an error, unlike ReservationStore: a key that could not be claimed or
// recorded must end the request with a 500, never be read as "new" or as "seen before".
type IdempotencyStore interface {
	// Claim tries to claim the key. The key is the primary key of its table, so a second claim
	// collides in the database rather than in application code - which is also what makes two
	// SIMULTANEOUS attempts safe: the second waits for the first transaction to finish before it
	// finds out.
	Claim(key, requestHash string) (KeyClaim, error)

	// Complete records which reservation this key produced: the booking succeeded.
	Complete(key, reservationID string) error

	// Release removes the key: the booking was refused, so the key must not stay behind and a
	// later attempt has to be free to try again. A rolled-back transaction would also undo the
	// claim - this is the orderly case, where nothing crashed and the server simply answered 409.
	Release(key string) error
}


// InMemoryIdempotencyStore keeps idempotency keys in a map, the way InMemoryReservationStore keeps
// reservations in a list. The tests use it; the real app uses PostgresIdempotencyStore.
type InMemoryIdempotencyStore struct {
	// The map is the whole table here, so checking and adding while holding the mutex is this
	// store's version of the primary key: two simultaneous claims cannot both succeed.
	mutex sync.Mutex
	keys  map[string]KeyClaim // each key with the hash and the reservation stored under it
}

func (store *InMemoryIdempotencyStore) Claim(key, requestHash string) (KeyClaim, error) {
	store.mutex.Lock()
	defer store.mutex.Unlock()
	if stored, found := store.keys[key]; found {
		return stored, nil
	}
	if store.keys == nil {
		store.keys = map[string]KeyClaim{} // the zero value is ready to use, like the list store's
	}
	store.keys[key] = KeyClaim{StoredHash: requestHash}
	return KeyClaim{Claimed: true}, nil
}

func (store *InMemoryIdempotencyStore) Complete(key, reservationID string) error {
	store.mutex.Lock()
	defer store.mutex.Unlock()
	stored, found := store.keys[key]
	if !found {
		return fmt.Errorf("idempotency key %q was never claimed", key)
	}
	stored.StoredReservationID = reservationID
	store.keys[key] = stored
	return nil
}

// Release: the booking was refused, so the key must not stay and a later attempt has to be free to
// try again. In PostgreSQL the rolled-back transaction does this as well; here it is explicit.
func (store *InMemoryIdempotencyStore) Release(key string) error {
	store.mutex.Lock()
	defer store.mutex.Unlock()
	delete(store.keys, key)
	return nil
}

// newAppWithStore also hands back the list store, so a test can count what was actually saved.
func newAppWithStore() (http.Handler, *reservations.InMemoryReservationStore) {
	hotelRooms := []rooms.Room{{Number: "R7", Type: "Standard"}, {Number: "R8", Type: "Deluxe"}}
	stats := &Stats{}
	list := &reservations.InMemoryReservationStore{}
	store := NewCountingReservationStore(list, stats)
	service := reservations.NewBookingService(hotelRooms, store, &notifications.EmailNotificationSender{}, 0)
	keys := &reservations.InMemoryIdempotencyStore{} // one store for the whole test, as one table serves a whole run
	return New(hotelRooms, func(work func(*reservations.BookingService, reservations.IdempotencyStore) (Answer, error)) (Answer, error) {
		return work(service, keys) // a list in memory has nothing to save at the end of a request
	}, stats, NewAvailabilityCache(inMemoryKeyValueStore{}), nil), list
}
```

#### JavaScript

```javascript
// P11: the store of idempotency keys. JavaScript has no interface keyword, so the contract is
// written down here and every key store keeps to it:
//
//   claim(key, requestHash)          try to claim the key, and answer with a KeyClaim. The key is
//                                    the primary key of its table, so a second claim collides in
//                                    the database rather than in application code - which is also
//                                    what makes two SIMULTANEOUS attempts safe: the second waits
//                                    for the first transaction to finish before it finds out
//   complete(key, reservationId)     the booking succeeded: record which reservation this key
//                                    produced
//   release(key)                     the booking was refused, so the key must not stay behind: a
//                                    later attempt has to be free to try again. A rolled-back
//                                    transaction would also undo the claim - this is the orderly
//                                    case, where nothing crashed and the server simply answered 409
//
// A store may answer with a Promise (a database does); the API awaits it.
//
// It lives in the Reservations module, next to the reservations themselves, for one reason: the key
// and the booking must be written in the SAME transaction, and two modules holding two database
// connections cannot promise that. The key records which booking request produced which
// reservation, so this is its data.

// What the server found when it tried to claim a key.
//   claimed = true     nobody had used this key: this is a new request, so do the work
//   claimed = false    the key is already there, with the hash and the answer stored under it
export class KeyClaim {
  constructor(claimed, storedHash = null, storedReservationId = null) {
    Object.assign(this, { claimed, storedHash, storedReservationId });
    Object.freeze(this);
  }
}


import { KeyClaim } from '../idempotency.js';

// Keeps idempotency keys in a Map, the way InMemoryReservationStore keeps reservations in a list.
// The tests use it; the real app uses PostgresIdempotencyStore.
//
// The Map is the whole table here, and that is this store's version of the primary key: Node runs
// one request's code at a time, and there is no await between the check and the set in claim, so
// two simultaneous claims cannot both succeed.
export class InMemoryIdempotencyStore {
  #keys = new Map(); // each key and { requestHash, reservationId }

  claim(key, requestHash) {
    const stored = this.#keys.get(key);
    if (stored) return new KeyClaim(false, stored.requestHash, stored.reservationId);
    this.#keys.set(key, { requestHash, reservationId: null });
    return new KeyClaim(true);
  }

  complete(key, reservationId) {
    this.#keys.get(key).reservationId = reservationId;
  }

  // The booking was refused, so the key must not stay: a later attempt has to be free to try
  // again. In PostgreSQL the rolled-back transaction does this; here it is explicit.
  release(key) {
    this.#keys.delete(key);
  }
}


// The web app with the in-memory stores and cache, on a free port of this laptop. send() makes one
// request, with any extra headers it is given.
// slowStepMs widens the gap between the check and the save, the way HOTEL_SLOW_STEP does for the
// real app; store is handed back so a test can count what was actually saved.
async function startApp(t, slowStepMs = 0) {
  const stats = new Stats();
  const store = new InMemoryReservationStore();
  const service = new BookingService(rooms, new CountingReservationStore(store, stats), new EmailNotificationSender(), slowStepMs);
  const cache = new AvailabilityCache(new InMemoryKeyValueStore());
  const keys = new InMemoryIdempotencyStore(); // one store for the whole test, as one table serves a whole run
  // A list in memory has nothing to save at the end of a request.
  const server = createApi(rooms, work => work(service, keys), stats, cache).listen(0, 'localhost');
  await once(server, 'listening');
  t.after(() => server.close());
  const send = (method, path, body, headers = {}) => fetch(`http://localhost:${server.address().port}${path}`, {
    method, body: body && JSON.stringify(body), headers: { 'Content-Type': 'application/json', Connection: 'close', ...headers },
  });
  send.store = store;
  return send;
}
```

#### Dart

```dart
import 'dart:async';

/// What the server found when it tried to claim a key.
///
///     claimed = true     nobody had used this key: this is a new request, so do the work
///     claimed = false    the key is already there, with the hash and the answer stored under it
class KeyClaim {
  const KeyClaim(this.claimed, [this.storedHash, this.storedReservationId]);

  final bool claimed;
  final String? storedHash;
  final String? storedReservationId;
}

// P11: the store of idempotency keys. A list in memory answers at once, a database answers later
// (a Future), so every answer is FutureOr - the same deal ReservationStore makes.
//
// It lives in the Reservations module, next to the reservations themselves, for one reason: the key
// and the booking must be written in the SAME transaction, and two modules holding two database
// connections cannot promise that. The key records which booking request produced which
// reservation, so this is its data.
abstract interface class IdempotencyStore {
  /// Try to claim the key.
  ///
  /// The key is the primary key of its table, so a second claim collides in the database rather
  /// than in application code - which is also what makes two SIMULTANEOUS attempts safe: the second
  /// waits for the first transaction to finish before it finds out.
  FutureOr<KeyClaim> claim(String key, String requestHash);

  /// The booking succeeded: record which reservation this key produced.
  FutureOr<void> complete(String key, String reservationId);

  /// The booking was refused, so the key must not stay behind: a later attempt has to be free to
  /// try again. A rolled-back transaction would also undo the claim - this is the orderly case,
  /// where nothing crashed and the server simply answered 409.
  FutureOr<void> release(String key);
}


import 'idempotency.dart';

// Keeps idempotency keys in a map, the way InMemoryReservationStore keeps reservations in a list.
// The tests use it; the real app uses PostgresIdempotencyStore.
//
// The map is the whole table here, and that is this store's version of the primary key: Dart runs
// one request's code at a time on this isolate, and there is no await between the check and the
// add in claim, so two simultaneous claims cannot both succeed.
class InMemoryIdempotencyStore implements IdempotencyStore {
  // Each key and the request hash and reservation id stored under it.
  final Map<String, ({String requestHash, String? reservationId})> _keys = {};

  @override
  KeyClaim claim(String key, String requestHash) {
    final stored = _keys[key];
    if (stored != null) return KeyClaim(false, stored.requestHash, stored.reservationId);
    _keys[key] = (requestHash: requestHash, reservationId: null);
    return const KeyClaim(true);
  }

  @override
  void complete(String key, String reservationId) {
    _keys[key] = (requestHash: _keys[key]!.requestHash, reservationId: reservationId);
  }

  // The booking was refused, so the key must not stay: a later attempt has to be free to try
  // again. In PostgreSQL the rolled-back transaction does this; here it is explicit.
  @override
  void release(String key) {
    _keys.remove(key);
  }
}


({Handler handler, InMemoryReservationStore store}) newAppWithStore(
    {Duration slowStep = Duration.zero}) {
  final stats = Stats();
  final rows = InMemoryReservationStore();
  final store = CountingReservationStore(rows, stats);
  final service = BookingService(rooms, store, EmailNotificationSender(), slowStep: slowStep);
  // One store for the whole test, as one table serves a whole run.
  final keys = InMemoryIdempotencyStore();
  // A list in memory has nothing to save at the end of a request.
  Future<Response> unitOfWork(
          FutureOr<Response> Function(BookingService service, IdempotencyStore keys) work) async =>
      work(service, keys);
  return (
    handler: createApi(rooms, unitOfWork, stats, AvailabilityCache(InMemoryKeyValueStore())),
    store: rows,
  );
}
```

### Every file P11 changes in your language

The unit of work now decides commit or roll back from the answer, so in most languages every handler — search and cancel too — hands its answer back to it instead of writing it straight out. And once a request runs inside one transaction, a refused INSERT must not poison it, so the reservation store sets a savepoint around its INSERT. Your answers to the guest do not change.

### Files P11 adds or changes

#### C#

```text
NEW      HotelBooking/Reservations/IIdempotencyStore.cs
NEW      HotelBooking/Reservations/Internal/InMemoryIdempotencyStore.cs
NEW      HotelBooking/Reservations/Internal/PostgresIdempotencyStore.cs
HotelBooking/Reservations/Internal/PostgresReservationStore.cs
         CHANGED: the keys share its DbContext; a deadlocked INSERT is retried once
NEW      HotelBooking/Api/Retry.cs
HotelBooking/Api/HotelApi.cs
         CHANGED: POST /reservations reads Idempotency-Key
HotelBooking/Program.cs
         CHANGED: one transaction for the key and the booking
HotelBooking.Tests/ApiTests.cs
         CHANGED: four more tests, 22 -> 26
```

#### Python

```text
NEW      hotel_booking/reservations/idempotency.py
hotel_booking/reservations/__init__.py
         CHANGED: exports IdempotencyStore and KeyClaim
hotel_booking/reservations/internal.py
         CHANGED: the two key stores; a deadlocked INSERT is retried once
NEW      hotel_booking/api_retry.py
hotel_booking/api.py
         CHANGED: POST reads Idempotency-Key; every handler returns its answer to the unit of work
main.py
         CHANGED: one transaction for the key and the booking
test_api.py
         CHANGED: four more tests, 19 -> 23
```

#### Java

```text
NEW      src/main/java/hotelbooking/reservations/KeyClaim.java
NEW      src/main/java/hotelbooking/reservations/IdempotencyStore.java
NEW      src/main/java/hotelbooking/reservations/internal/InMemoryIdempotencyStore.java
NEW      src/main/java/hotelbooking/reservations/internal/PostgresIdempotencyStore.java
src/main/java/hotelbooking/reservations/internal/PostgresReservationStore.java
         CHANGED: JDBC INSERT in a savepoint, retried once on a deadlock
NEW      src/main/java/hotelbooking/api/Retry.java
src/main/java/hotelbooking/api/HotelApi.java
         CHANGED: POST reads Idempotency-Key; every handler returns its answer to the unit of work
src/main/java/hotelbooking/Main.java
         CHANGED: one transaction for the key and the booking
src/test/java/hotelbooking/ApiTests.java
         CHANGED: four more tests, 22 -> 26
```

#### Go

```text
NEW      reservations/idempotency.go
reservations/internal.go
         CHANGED: the two key stores; a deadlocked INSERT is retried once
NEW      api/retry.go
api/api.go
         CHANGED: POST reads Idempotency-Key; every handler returns its answer to the unit of work
main.go
         CHANGED: one transaction for the key and the booking
api/api_test.go
         CHANGED: four more tests, 22 -> 26
```

#### JavaScript

```text
NEW      src/reservations/idempotency.js
src/reservations/index.js
         CHANGED: exports KeyClaim
NEW      src/reservations/internal/idempotency-store.js
NEW      src/reservations/internal/postgres-idempotency-store.js
src/reservations/internal/postgres-store.js
         CHANGED: SAVEPOINT around the INSERT; a deadlock is retried once
NEW      src/api-retry.js
src/api.js
         CHANGED: POST reads Idempotency-Key; every handler returns its answer to the unit of work
main.js
         CHANGED: one transaction for the key and the booking
test/api.test.js
         CHANGED: four more tests, 22 -> 26
```

#### Dart

```text
NEW      lib/reservations/src/idempotency.dart
lib/reservations/reservations.dart
         CHANGED: exports IdempotencyStore and KeyClaim
NEW      lib/reservations/src/idempotency_store.dart
NEW      lib/reservations/src/postgres_idempotency_store.dart
lib/reservations/src/postgres_store.dart
         CHANGED: SAVEPOINT around the INSERT; a deadlock is retried once
NEW      lib/api_retry.dart
lib/api.dart
         CHANGED: POST reads Idempotency-Key; every handler returns its answer to the unit of work
bin/main.dart
         CHANGED: one transaction for the key and the booking
pubspec.yaml
         CHANGED: crypto 3.0.8, for the md5 request hash
test/api_test.dart
         CHANGED: four more tests, 22 -> 26
```

### What goes wrong if you write the key first and commit it

| When the server dies | What the client sees afterwards |
| --- | --- |
| Between committing the key and making the booking | The key exists and the booking does not. **Every retry from now on is answered with a reservation id that points at nothing** — the guest is told they have a booking that was never made. |
| Inside one transaction, at any point | Neither row exists. The retry claims the key cleanly and books, which is correct. |

### Your turn · claim the key inside the booking’s transaction

Work in your own language, in the file that runs a request’s database work.

1. Read the `Idempotency-Key` header. If the request has no header, behave exactly as P10 did — this must stay backwards compatible.
2. Change your unit of work so it opens an explicit transaction instead of relying on save-at-the-end.
3. Inside it, insert the key with the request hash, then make the booking, then set `reservation_id` on the key row, then commit.
4. Compute the hash as md5 of `guestName|guestEmail|room|checkIn|checkOut`, joined with `|` in that order.
5. Run your checks. Your Step 1 test still fails — a second request currently errors on the duplicate key rather than being answered. Step 4 fixes that.

**When you finish, you have:** A booking endpoint that claims the key and books in one transaction, and a Step 1 test that now fails on the duplicate key rather than on a 409.
### Explanation

Notice the hash does not include anything that changes between attempts — no timestamp, no attempt counter, no trace id. If it did, every retry would look like a different request and Step 5 would reject all of them.



---

## 5. Step 4 · Answer the retry

The duplicate-key error is not a failure to handle away. It is the signal.





### What the server does on a collision

### Diagram: Step 4: the duplicate-key error is the signal, and the answer is the booking already made

On a collision the server does not book. It reads what it stored under the key and answers with that, byte for byte the same as the first time.

Diagram as text:

Step 1: Maya's phone never got the first reply, so it sends the same request again — same body, same key. Step 2: The server does not try to work out what happened to the first attempt. It does what it always does first: claim the key. Step 3: The INSERT fails with **23505, duplicate key**. Catch exactly that error and nothing broader — it means "this key was used before". Roll back to before the INSERT. Step 4: Read the row stored under the key: which reservation it produced, and the hash of the request that produced it. Step 5: The stored hash matches this request's hash, so this is a genuine retry. **No booking is made.** The work is not repeated; the answer is. (A different hash is Step 5.) Step 6: The server answers 201 with R101, byte for byte what the first attempt answered. Maya sees the booking she already had, and the server never needed to know whether the request, the reply or the server itself had failed.

**Step by step:** The first attempt committed R101 under the key k-7f3a and its reply was lost. This is the retry.

1. Maya's phone never got the first reply, so it sends the same request again — same body, same key.
2. The server does not try to work out what happened to the first attempt. It does what it always does first: claim the key.
3. The INSERT fails with **23505, duplicate key**. Catch exactly that error and nothing broader — it means "this key was used before". Roll back to before the INSERT.
4. Read the row stored under the key: which reservation it produced, and the hash of the request that produced it.
5. The stored hash matches this request's hash, so this is a genuine retry. **No booking is made.** The work is not repeated; the answer is. (A different hash is Step 5.)
6. The server answers 201 with R101, byte for byte what the first attempt answered. Maya sees the booking she already had, and the server never needed to know whether the request, the reply or the server itself had failed.

**Legend:**
- **Phone.** A guest using the hotel app. In this diagram: Maya's phone, retrying after the tunnel.
- **App instance.** One running copy of the hotel API. In this diagram: Your P10 app on localhost:5080.
- **Database.** A whole database server. In this diagram: PostgreSQL, where the first attempt left the key and R101.
- **PostgreSQL logo.** The product the component runs. In this diagram: The database from your docker-compose.yml.
- **Solid arrow with a number.** A request or a write, in the order of its number. In this diagram: Arrows 1, 2 and 4: the retry, the claim that fails, and the read of the stored row.
- **Dashed arrow.** A reply to an earlier request. In this diagram: Arrows 3, 5 and 6: the duplicate-key error, the stored row, and the answer Maya gets.
- **Dashed vertical line.** Time for one component, running downwards. In this diagram: Time runs downwards. Lower on a line is later.
- **Folded note.** What is true at that moment. In this diagram: The decision: same hash, so answer and do not book.
- **Badge above an icon.** What that component holds or shows at this step. In this diagram: What Maya's phone ends up showing.
- **Moving dot.** A message travelling during the current step. In this diagram: The dot runs along the arrow being sent in this step.

### The branch

When the key insert fails with a unique violation, this request has been seen before. **Do not book.** Roll back to a savepoint you set just before the INSERT — that undoes only the failed statement and keeps the transaction usable — then read the row stored under that key, and answer with the reservation it names.

Your database driver reports a unique violation with a specific error — PostgreSQL’s SQLSTATE `23505`. Catch exactly that, the way P09 catches `23P01` for the exclusion constraint. Catching every error here would hide real bugs.

### Completed example: what the guest sees, twice

The first attempt and the retry are answered identically, byte for byte. Exactly one reservation exists.

### The first reply, and the retry’s reply

```text
HTTP/1.1 201 Created
Content-Type: application/json

{"id":"R101","status":"Confirmed","notificationFailed":false}

HTTP/1.1 201 Created
Content-Type: application/json

{"id":"R101","status":"Confirmed","notificationFailed":false}

# The same answer, byte for byte. One reservation exists.
```

### Completed example: claiming a key, in your language

The PostgreSQL key store: the INSERT inside a savepoint, exactly 23505 caught, and the stored row read back. In C# you see no savepoint: EF Core sets one itself whenever SaveChanges runs inside a transaction, and rolls back to it when the statement fails.

### The PostgreSQL key store

#### C#

```csharp
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace HotelBooking.Reservations.Internal;

// One row of the idempotency_keys table in db/init.sql.
public class IdempotencyKeyRow
{
    public required string Key { get; set; }
    public required string RequestHash { get; set; }
    public string? ReservationId { get; set; }
}

// Keeps idempotency keys in PostgreSQL, on the SAME DbContext as the reservations - which is what
// puts the key and the booking in one transaction.
public class PostgresIdempotencyStore(ReservationsDb db) : IIdempotencyStore
{
    // PostgreSQL's SQLSTATE for "this row already exists". It is the signal that this is a retry.
    private const string UniqueViolation = "23505";

    public KeyClaim Claim(string key, string requestHash)
    {
        var row = new IdempotencyKeyRow { Key = key, RequestHash = requestHash };
        var entry = db.IdempotencyKeys.Add(row);
        try
        {
            db.SaveChanges(); // INSERT now: the primary key answers here
            return new KeyClaim(true);
        }
        catch (DbUpdateException error) when (error.InnerException is PostgresException { SqlState: UniqueViolation })
        {
            // EF Core still tracks this row as Added, so a later SaveChanges would retry the same
            // INSERT. Detaching it forgets the refused statement without losing the request.
            entry.State = EntityState.Detached;
            var stored = db.IdempotencyKeys.AsNoTracking().Single(existing => existing.Key == key);
            return new KeyClaim(false, stored.RequestHash, stored.ReservationId);
        }
    }

    public void Complete(string key, string reservationId)
    {
        var row = db.IdempotencyKeys.Single(existing => existing.Key == key);
        row.ReservationId = reservationId;
        db.SaveChanges();
    }

    public void Release(string key)
    {
        var row = db.IdempotencyKeys.Find(key);
        if (row is null) return;
        db.IdempotencyKeys.Remove(row);
        db.SaveChanges();
    }
}

```

#### Python

```python
class PostgresIdempotencyStore:
    """Keeps idempotency keys in PostgreSQL, on the SAME session as PostgresReservationStore - which
    is what puts the key and the booking in one transaction."""

    def __init__(self, session: Session) -> None:
        self._session = session

    def claim(self, key: str, request_hash: str) -> KeyClaim:
        try:
            # A SAVEPOINT, as in PostgresReservationStore.save: in PostgreSQL a failed statement
            # poisons the whole transaction, so without it the SELECT below could not run.
            with self._session.begin_nested():
                self._session.add(IdempotencyKeyRow(key=key, request_hash=request_hash))
                self._session.flush()  # INSERT now: the primary key answers here
        except IntegrityError as error:
            if getattr(error.orig, "sqlstate", None) != UNIQUE_VIOLATION:
                raise  # anything else is a real fault, not a retry
            # Seen before. Rolling back to the savepoint has already forgotten the refused row.
            stored = self._session.execute(
                select(IdempotencyKeyRow.request_hash, IdempotencyKeyRow.reservation_id)
                .where(IdempotencyKeyRow.key == key)).one()
            return KeyClaim(False, stored.request_hash, stored.reservation_id)
        return KeyClaim(True)

    def complete(self, key: str, reservation_id: str) -> None:
        row = self._session.get(IdempotencyKeyRow, key)
        row.reservation_id = reservation_id
        self._session.flush()

    def release(self, key: str) -> None:
        row = self._session.get(IdempotencyKeyRow, key)
        if row is None:
            return
        self._session.delete(row)
        self._session.flush()
```

#### Java

```java
package hotelbooking.reservations.internal;

import hotelbooking.reservations.IdempotencyStore;
import hotelbooking.reservations.KeyClaim;
import jakarta.persistence.EntityManager;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import org.hibernate.Session;

// Keeps idempotency keys in PostgreSQL, on the SAME connection as the reservations - the one
// holding the request's transaction, which is what puts the key and the booking in one transaction.
//
// It talks to that connection in plain JDBC rather than through JPA, for one reason. When a
// statement sent through JPA fails, Hibernate marks the whole transaction rollback-only, and a
// retry is FOUND by a failing INSERT. The retry's answer is a 201, and a 201 must commit, so the
// INSERT has to fail where Hibernate does not see it.
public class PostgresIdempotencyStore implements IdempotencyStore {
    // PostgreSQL's SQLSTATE for "this row already exists". It is the signal that this is a retry.
    private static final String UNIQUE_VIOLATION = "23505";

    private final EntityManager db;

    public PostgresIdempotencyStore(EntityManager db) {
        this.db = db;
    }

    @Override
    public KeyClaim claim(String key, String requestHash) {
        return db.unwrap(Session.class).doReturningWork(connection -> {
            // A savepoint, so a refused INSERT rolls back only this statement. Without it PostgreSQL
            // would abort the request's whole transaction, and the SELECT below could not run.
            Savepoint savepoint = connection.setSavepoint("claim_key");
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO idempotency_keys (key, request_hash) VALUES (?, ?)")) {
                insert.setString(1, key);
                insert.setString(2, requestHash);
                insert.executeUpdate(); // INSERT now: the primary key answers here
            } catch (SQLException failure) {
                if (!UNIQUE_VIOLATION.equals(failure.getSQLState())) {
                    throw failure; // anything else is a real fault, not a retry
                }
                connection.rollback(savepoint);
                return stored(connection, key);
            }
            connection.releaseSavepoint(savepoint);
            return new KeyClaim(true, null, null);
        });
    }

    // The hash and the reservation the first request stored under this key.
    private static KeyClaim stored(Connection connection, String key) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT request_hash, reservation_id FROM idempotency_keys WHERE key = ?")) {
            select.setString(1, key);
            try (ResultSet row = select.executeQuery()) {
                row.next();
                return new KeyClaim(false, row.getString("request_hash"), row.getString("reservation_id"));
            }
        }
    }

    @Override
    public void complete(String key, String reservationId) {
        update("UPDATE idempotency_keys SET reservation_id = ? WHERE key = ?", reservationId, key);
    }

    @Override
    public void release(String key) {
        update("DELETE FROM idempotency_keys WHERE key = ?", key);
    }

    private void update(String sql, String... values) {
        db.unwrap(Session.class).doWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int index = 0; index < values.length; index++) {
                    statement.setString(index + 1, values[index]);
                }
                statement.executeUpdate();
            }
        });
    }
}

```

#### Go

```go
// PostgresIdempotencyStore keeps idempotency keys in PostgreSQL, on the SAME transaction as the
// reservations - which is what puts the key and the booking in one transaction.
type PostgresIdempotencyStore struct {
	ctx context.Context
	tx  pgx.Tx
}

func NewPostgresIdempotencyStore(ctx context.Context, tx pgx.Tx) *PostgresIdempotencyStore {
	return &PostgresIdempotencyStore{ctx: ctx, tx: tx}
}

func (store *PostgresIdempotencyStore) Claim(key, requestHash string) (KeyClaim, error) {
	// A SAVEPOINT, so a refused INSERT rolls back only this statement. Without it the whole
	// request's transaction would be aborted, and the SELECT below could not run.
	if _, err := store.tx.Exec(store.ctx, "SAVEPOINT claim_key"); err != nil {
		return KeyClaim{}, err
	}
	_, err := store.tx.Exec(store.ctx, "INSERT INTO idempotency_keys (key, request_hash) VALUES ($1, $2)", key, requestHash)
	if err == nil {
		if _, err := store.tx.Exec(store.ctx, "RELEASE SAVEPOINT claim_key"); err != nil {
			return KeyClaim{}, err
		}
		return KeyClaim{Claimed: true}, nil
	}
	if !isUniqueViolation(err) {
		return KeyClaim{}, err // anything else is a real fault, not a retry
	}
	if _, err := store.tx.Exec(store.ctx, "ROLLBACK TO SAVEPOINT claim_key"); err != nil {
		return KeyClaim{}, err
	}
	var storedHash string
	var storedReservationID *string // NULL until the booking that claimed the key is made
	if err := store.tx.QueryRow(store.ctx,
		"SELECT request_hash, reservation_id FROM idempotency_keys WHERE key = $1", key,
	).Scan(&storedHash, &storedReservationID); err != nil {
		return KeyClaim{}, err
	}
	claim := KeyClaim{StoredHash: storedHash}
	if storedReservationID != nil {
		claim.StoredReservationID = *storedReservationID
	}
	return claim, nil
}

func (store *PostgresIdempotencyStore) Complete(key, reservationID string) error {
	tag, err := store.tx.Exec(store.ctx, "UPDATE idempotency_keys SET reservation_id = $2 WHERE key = $1", key, reservationID)
	if err != nil {
		return err
	}
	if tag.RowsAffected() == 0 {
		return fmt.Errorf("idempotency key %q was never claimed", key)
	}
	return nil
}

func (store *PostgresIdempotencyStore) Release(key string) error {
	_, err := store.tx.Exec(store.ctx, "DELETE FROM idempotency_keys WHERE key = $1", key)
	return err
}

// isUniqueViolation is true only for "this row already exists", so a broken connection or any
// other failure is never read as a retry.
func isUniqueViolation(err error) bool {
	var postgres *pgconn.PgError
	return errors.As(err, &postgres) && postgres.Code == uniqueViolation
}
```

#### JavaScript

```javascript
import { KeyClaim } from '../idempotency.js';

// PostgreSQL's SQLSTATE for "this row already exists". node-postgres puts it in error.code, and it
// is the signal that this is a retry.
const UNIQUE_VIOLATION = '23505';

// Keeps idempotency keys in PostgreSQL, on the SAME client as the reservations - one connection
// holding one transaction, which is what puts the key and the booking in one transaction.
export class PostgresIdempotencyStore {
  #db;

  // db is the client main.js opened the request's transaction on.
  constructor(db) {
    this.#db = db;
  }

  async claim(key, requestHash) {
    // A SAVEPOINT, so a refused INSERT rolls back only this statement. Without it the whole
    // request's transaction would be aborted, and the SELECT below could not run.
    await this.#db.query('SAVEPOINT claim_key');
    try {
      await this.#db.query('INSERT INTO idempotency_keys (key, request_hash) VALUES ($1, $2)', [key, requestHash]);
    } catch (error) {
      if (error.code !== UNIQUE_VIOLATION) throw error; // anything else is a real fault, not a retry
      await this.#db.query('ROLLBACK TO SAVEPOINT claim_key');
      const { rows } = await this.#db.query(
        'SELECT request_hash, reservation_id FROM idempotency_keys WHERE key = $1', [key]);
      return new KeyClaim(false, rows[0].request_hash, rows[0].reservation_id);
    }
    await this.#db.query('RELEASE SAVEPOINT claim_key');
    return new KeyClaim(true);
  }

  async complete(key, reservationId) {
    await this.#db.query('UPDATE idempotency_keys SET reservation_id = $2 WHERE key = $1', [key, reservationId]);
  }

  async release(key) {
    await this.#db.query('DELETE FROM idempotency_keys WHERE key = $1', [key]);
  }
}

```

#### Dart

```dart
import 'package:postgres/postgres.dart';

import 'idempotency.dart';

// PostgreSQL's SQLSTATE for "this row already exists". It is the signal that this is a retry.
const uniqueViolation = '23505';

// Keeps idempotency keys in PostgreSQL, on the SAME session as the reservations - one connection
// holding one transaction, which is what puts the key and the booking in one transaction.
class PostgresIdempotencyStore implements IdempotencyStore {
  // db is the session bin/main.dart opened the request's transaction on.
  PostgresIdempotencyStore(this._db);

  final Session _db;

  @override
  Future<KeyClaim> claim(String key, String requestHash) async {
    // A SAVEPOINT, so a refused INSERT rolls back only this statement. Without it the whole
    // request's transaction would be aborted, and the SELECT below could not run.
    await _db.execute('SAVEPOINT claim_key');
    try {
      await _db.execute(
          Sql.named('INSERT INTO idempotency_keys (key, request_hash) VALUES (@key, @hash)'),
          parameters: {'key': key, 'hash': requestHash});
    } on ServerException catch (error) {
      if (error.code != uniqueViolation) rethrow; // anything else is a real fault, not a retry
      await _db.execute('ROLLBACK TO SAVEPOINT claim_key');
      final rows = await _db.execute(
          Sql.named('SELECT request_hash, reservation_id FROM idempotency_keys WHERE key = @key'),
          parameters: {'key': key});
      final [storedHash, storedReservationId] = rows.first;
      return KeyClaim(false, storedHash as String, storedReservationId as String?);
    }
    await _db.execute('RELEASE SAVEPOINT claim_key');
    return const KeyClaim(true);
  }

  @override
  Future<void> complete(String key, String reservationId) async {
    await _db.execute(
        Sql.named('UPDATE idempotency_keys SET reservation_id = @id WHERE key = @key'),
        parameters: {'id': reservationId, 'key': key});
  }

  @override
  Future<void> release(String key) async {
    await _db.execute(Sql.named('DELETE FROM idempotency_keys WHERE key = @key'),
        parameters: {'key': key});
  }
}

```

### Your turn · answer the repeat

1. Catch the unique violation on the key insert — SQLSTATE `23505` — and nothing broader.
2. On that error, roll back to the savepoint and read `reservation_id` and `request_hash` for that key.
3. Answer `201` with that reservation, in the same shape your app already returns for a new booking.
4. Run your checks. **Your Step 1 test now passes:** two identical requests, one booking.
5. In `docs/design-notes.md`, write one line: what the duplicate-key error means in your code now.

**When you finish, you have:** A retry answered with the original booking, a green Step 1 test, and one line in your design notes.
### Explanation

Returning 201 rather than 200 is deliberate: the client asked to create a booking and ended up with exactly the booking it asked for, and answering identically both times means a client never has to care which attempt succeeded.



---

## 6. Step 5 · The same key, a different request

A client that reuses a key has a bug. Tell it plainly rather than guessing.





### Why the hash is stored

The key says “this is the same intention”. A client can be wrong about that: a cached value that outlives the screen it belonged to, a user editing a form and resubmitting, a bug in a retry loop.

So the server compares the hash it stored when the key was first used. **Same hash** means a genuine retry — answer with the stored booking. **Different hash** means the key was reused for something else.

### Completed example: a key reused for a different room

The key `k-7f3a` was first used for R7. This request carries the same key and asks for R8.

### 422, and why

```text
HTTP/1.1 422 Unprocessable Content
Content-Type: application/problem+json

{"title":"IdempotencyKeyReused","status":422,
 "detail":"This key was used for a different request."}
```

### Completed example: the booking endpoint, in your language

Steps 3 to 5 in one place: no key keeps the P10 path; a key seen before is answered from the stored row, or refused with 422 if the hash differs; a new key books, then completes or releases the key.

### Your booking endpoint

#### C#

```csharp
// P11: no Idempotency-Key header means exactly the P10 behaviour. Only a request that
// carries one takes the new path.
var key = request.Headers["Idempotency-Key"].FirstOrDefault();
var hash = RequestHash(Text("guestName")!, Text("guestEmail")!, Text("room")!, Text("checkIn")!, Text("checkOut")!);

var answer = unitOfWork((service, keys) =>
{
    if (key is null) return ToHttp(service.Reserve(guest, room, new DateRange(start, end)));

    // 1. Claim the key. The database decides who was first.
    var claim = keys.Claim(key, hash);
    if (!claim.Claimed)
    {
        // 2. Seen before. Is it the same request, or the same key on a different one?
        if (claim.StoredHash != hash)
            return Problem(422, "IdempotencyKeyReused", "This key was used for a different request.");
        return Results.Json(new { id = claim.StoredReservationId, status = "Confirmed", notificationFailed = false }, statusCode: 201);
    }

    // 3. A new key: do the booking exactly as P10 does.
    var booking = service.Reserve(guest, room, new DateRange(start, end));
    if (booking.Outcome == "Accepted" && booking.ReservationId is { } id)
        keys.Complete(key, id);          // 4. the key now answers for this reservation
    else
        keys.Release(key);               // refused: let a later attempt try again
    return ToHttp(booking);
});
if (answer is IStatusCodeHttpResult { StatusCode: 201 }) cache.Invalidate(); // after the unit of work: the booking is saved in PostgreSQL
return answer;
```

#### Python

```python
# P11: no Idempotency-Key header means exactly the P10 behaviour. Only a request that
# carries one takes the new path.
key = idempotency_key
request_hash = hash_request(*(body[field] for field in FIELDS))

def book(service: BookingService, keys: IdempotencyStore) -> Response:
    if key is None:
        return to_http(service.reserve(guest, room, stay))

    # 1. Claim the key. The database decides who was first.
    claim = keys.claim(key, request_hash)
    if not claim.claimed:
        # 2. Seen before. Is it the same request, or the same key on a different one?
        if claim.stored_hash != request_hash:
            return problem(422, "IdempotencyKeyReused", "This key was used for a different request.")
        return JSONResponse({"id": claim.stored_reservation_id, "status": "Confirmed",
                             "notificationFailed": False}, 201)

    # 3. A new key: do the booking exactly as P10 does.
    booking = service.reserve(guest, room, stay)
    if booking.outcome == "Accepted" and booking.reservation_id is not None:
        keys.complete(key, booking.reservation_id)  # 4. the key now answers for this reservation
    else:
        keys.release(key)  # refused: let a later attempt try again
    return to_http(booking)

answer = unit_of_work(book)
if answer.status_code == 201:
    cache.invalidate()  # after the unit of work: the booking is saved in PostgreSQL
return answer
```

#### Java

```java
// P11: no Idempotency-Key header means exactly the P10 behaviour. Only a request that
// carries one takes the new path.
String hash = requestHash((String) body.get("guestName"), (String) body.get("guestEmail"),
    (String) body.get("room"), (String) body.get("checkIn"), (String) body.get("checkOut"));

ResponseEntity<?> answer = unitOfWork.run((service, keys) -> {
    if (key == null) return toHttp(service.reserve(guest, room, new DateRange(start, end)));

    // 1. Claim the key. The database decides who was first.
    KeyClaim claim = keys.claim(key, hash);
    if (!claim.claimed()) {
        // 2. Seen before. Is it the same request, or the same key on a different one?
        if (!claim.storedHash().equals(hash)) {
            return problem(422, "IdempotencyKeyReused", "This key was used for a different request.");
        }
        return ResponseEntity.status(201).body(new Booked(claim.storedReservationId(), "Confirmed", false));
    }

    // 3. A new key: do the booking exactly as P10 does.
    BookingResult booking = service.reserve(guest, room, new DateRange(start, end));
    if (booking.outcome().equals("Accepted") && booking.reservationId() != null) {
        keys.complete(key, booking.reservationId()); // 4. the key now answers for this reservation
    } else {
        keys.release(key);                           // refused: let a later attempt try again
    }
    return toHttp(booking);
});
if (answer.getStatusCode().value() == 201) cache.invalidate(); // after the unit of work: the booking is saved in PostgreSQL
return answer;
```

#### Go

```go
// P11: no Idempotency-Key header means exactly the P10 behaviour. Only a request that
// carries one takes the new path. Values, not Get: an empty header is still a key.
keyValues := r.Header.Values("Idempotency-Key")
hash := RequestHash(text["guestName"], text["guestEmail"], text["room"], text["checkIn"], text["checkOut"])

answer, err := unitOfWork(func(service *reservations.BookingService, keys reservations.IdempotencyStore) (Answer, error) {
	if len(keyValues) == 0 {
		return toHttp(service.Reserve(guest, hotelRooms[index], stay)), nil
	}
	key := keyValues[0]

	// 1. Claim the key. The database decides who was first.
	claim, err := keys.Claim(key, hash)
	if err != nil {
		return Answer{}, err
	}
	if !claim.Claimed {
		// 2. Seen before. Is it the same request, or the same key on a different one?
		if claim.StoredHash != hash {
			return problemAnswer(http.StatusUnprocessableEntity, "IdempotencyKeyReused", "This key was used for a different request."), nil
		}
		return jsonAnswer(http.StatusCreated, reservationJSON{ID: claim.StoredReservationID, Status: "Confirmed", NotificationFailed: false}), nil
	}

	// 3. A new key: do the booking exactly as P10 does.
	booking := service.Reserve(guest, hotelRooms[index], stay)
	if booking.Outcome == "Accepted" {
		err = keys.Complete(key, booking.ReservationID) // 4. the key now answers for this reservation
	} else {
		err = keys.Release(key) // refused: let a later attempt try again
	}
	return toHttp(booking), err
})
if err != nil {
	http.Error(w, err.Error(), http.StatusInternalServerError)
	return
}
// After the unit of work: the booking is saved in PostgreSQL.
if answer.Status == http.StatusCreated {
	if err := cache.Invalidate(); err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
}
writeAnswer(w, answer)
```

#### JavaScript

```javascript
// P11: no Idempotency-Key header means exactly the P10 behaviour. Only a request that carries
// one takes the new path.
const key = request.get('Idempotency-Key');
const hash = requestHash(body.guestName, body.guestEmail, body.room, body.checkIn, body.checkOut);

const answer = await unitOfWork(async (service, keys) => {
  if (key === undefined) return toAnswer(await service.reserve(guest, room, stay));

  // 1. Claim the key. The database decides who was first.
  const claim = await keys.claim(key, hash);
  if (!claim.claimed) {
    // 2. Seen before. Is it the same request, or the same key on a different one?
    if (claim.storedHash !== hash) return problemAnswer(422, 'IdempotencyKeyReused', 'This key was used for a different request.');
    return jsonAnswer(201, { id: claim.storedReservationId, status: 'Confirmed', notificationFailed: false });
  }

  // 3. A new key: do the booking exactly as P10 does.
  const booking = await service.reserve(guest, room, stay);
  if (booking.outcome === 'Accepted') await keys.complete(key, booking.reservationId); // 4. the key now answers for this reservation
  else await keys.release(key); // refused: let a later attempt try again
  return toAnswer(booking);
});
if (answer.status === 201) await cache.invalidate(); // after the unit of work: the booking is saved in PostgreSQL
send(response, answer);
```

#### Dart

```dart
// P11: no Idempotency-Key header means exactly the P10 behaviour. Only a request that carries
// one takes the new path.
final key = request.headers['idempotency-key'];
final hash = requestHash(body['guestName'] as String, body['guestEmail'] as String,
    body['room'] as String, body['checkIn'] as String, body['checkOut'] as String);

final answer = await unitOfWork((service, keys) async {
  if (key == null) return toHttp(await service.reserve(guest, room, stay));

  // 1. Claim the key. The database decides who was first.
  final claim = await keys.claim(key, hash);
  if (!claim.claimed) {
    // 2. Seen before. Is it the same request, or the same key on a different one?
    if (claim.storedHash != hash) {
      return problem(
          422, 'IdempotencyKeyReused', 'This key was used for a different request.');
    }
    // The same request again: the answer the first attempt gave, built the same way, so the
    // body is the same byte for byte. notificationFailed is false: the booking is long saved.
    return toHttp(BookingResult('Accepted', claim.storedReservationId));
  }

  // 3. A new key: do the booking exactly as P10 does.
  final booking = await service.reserve(guest, room, stay);
  if (booking.outcome == 'Accepted') {
    // 4. The key now answers for this reservation.
    await keys.complete(key, booking.reservationId!);
  } else {
    await keys.release(key); // refused: let a later attempt try again
  }
  return toHttp(booking);
});
if (answer.statusCode == 201) {
  await cache.invalidate(); // after the unit of work: the booking is saved in PostgreSQL
}
return answer;
```

### Why not just make the booking?

| Option | What happens |
| --- | --- |
| Return the stored booking | The guest asked for R8 and is told they have R7. **Silently wrong.** |
| Make the R8 booking anyway | The key says something was already done under it, so you no longer know what the key means. The bug ships and does something worse under load. |
| **Answer 422** | The client is told exactly what is wrong — same key, different request — which is a message a developer can debug from. |

### Your turn · detect the reused key

1. After catching the duplicate key, compare the stored `request_hash` with the hash of the request you just received.
2. If they match, answer with the stored booking, as Step 4 does.
3. If they differ, answer `422` with the problem body above.
4. Add a test: send a booking with key `k-7f3a`, then send a different room with the same key, and assert the second answer is `422`.
5. In `docs/openapi.yaml`, add the optional `Idempotency-Key` header and the `422` response to POST /reservations, exactly as in the excerpt below, and raise the version to 1.3.0.
6. Run your checks. The new test is green, and so is everything from Steps 1 to 4.

**When you finish, you have:** A 422 for a reused key, a test that proves it, the header and the 422 in docs/openapi.yaml, and all your checks green.

### Completed example: the contract says so too

A client that reads your spec must learn that it may send the header and may get a 422. The title is a code, `IdempotencyKeyReused`, like `Unavailable` and `InvalidDates`, so a client can tell the problems apart without reading a sentence.

### docs/openapi.yaml

```text
# docs/openapi.yaml: POST /reservations gains a header and a 422 (version 1.3.0)
      parameters:
        - name: Idempotency-Key
          in: header
          required: false
          schema: { type: string }
          example: k-7f3a
          description: Made by the client once per booking intention and sent unchanged on every attempt. A repeat with the same key and the same body answers the first 201 again and books nothing; without the header the endpoint behaves as before.
      # ...requestBody and the 201, 400 and 409 responses as before, then:
        "422":
          $ref: "#/components/responses/Problem"
          description: IdempotencyKeyReused when the Idempotency-Key was already used for a different request.
```
### Explanation

The hash is for catching mistakes, not for security. md5 is used because it is short and built into PostgreSQL; if a hostile client could gain something by forcing a collision you would use a stronger hash, but for catching a client bug any hash is enough.



---

## 7. Step 6 · Retry without a storm

The key made a retry safe for the data. Now make it safe for the server.





### The same overload, retried at once

### Diagram: Step 6, without a plan: three clients fail together and retry together

The app failed because of load. Retrying at once sends the same load again, on top of everything else, so it fails again.

Diagram as text:

Step 1: Three clients book at the same moment — a busy evening. Step 2: The app is overloaded and answers 503 to all three. Note the cause: it failed **because of** load. Step 3: They failed at the same instant, so a client that retries at once retries at the same instant as all the others. Step 4: The app gets the same spike again, on top of the new traffic arriving anyway, and fails again. Repeat, and the system stays down after the original cause has gone — held there by its own clients. That is a **retry storm**.

**Step by step:** Three clients stand for the thousands a real hotel has on a busy evening.

1. Three clients book at the same moment — a busy evening.
2. The app is overloaded and answers 503 to all three. Note the cause: it failed **because of** load.
3. They failed at the same instant, so a client that retries at once retries at the same instant as all the others.
4. The app gets the same spike again, on top of the new traffic arriving anyway, and fails again. Repeat, and the system stays down after the original cause has gone — held there by its own clients. That is a **retry storm**.

**Legend:**
- **Client.** A phone or another program calling the hotel API. In this diagram: Clients A, B and C.
- **App instance.** One running copy of the hotel API. In this diagram: Your P10 app on localhost:5080.
- **Solid arrow with a number.** A request or a write, in the order of its number. In this diagram: Arrows 1 to 3 and 7 to 9: the bookings, and the retries sent at once.
- **Dashed arrow.** A reply to an earlier request. In this diagram: Arrows 4 to 6: the 503 every client gets.
- **Dashed vertical line.** Time for one component, running downwards. In this diagram: Time runs downwards. Lower on a line is later.
- **Badge above an icon.** What that component holds or shows at this step. In this diagram: What state the app is in: overloaded, then down again under the retries.
- **Moving dot.** A message travelling during the current step. In this diagram: The dot runs along the arrow being sent in this step.

### The same overload, retried with backoff and jitter

### Diagram: Step 6, with backoff and full jitter: the same three clients come back spread out

Each client waits a random time between zero and its ceiling, so the retries arrive one at a time and a merely busy app can answer them.

Diagram as text:

Step 1: The same overload, the same three 503s. This time each client waits before retrying — first attempt, so a ceiling of 100 ms. Step 2: Each wait is a **random** number between 0 and the ceiling: 37, 81 and 12 ms here. That randomness is **jitter**, and it is the part people leave out. Step 3: Client C drew the shortest wait and retries first. The app has only one request to deal with, and books it. Step 4: Client A comes back 25 ms later, alone. Booked. Step 5: Client B last, also alone. Booked. The same three requests that made a spike now arrive as a trickle. Step 6: If a retry fails again, its ceiling doubles — 200, 400, 800 ms, capped at 3200 — so the longer a failure lasts, the less pressure clients apply. Backoff without jitter keeps everyone in step at each doubling; you need both. And a client stops at its deadline: work after that is work nobody is waiting for.

**Step by step:** The same three clients, just after the same 503. The waits are an example of what the random draw might give.

1. The same overload, the same three 503s. This time each client waits before retrying — first attempt, so a ceiling of 100 ms.
2. Each wait is a **random** number between 0 and the ceiling: 37, 81 and 12 ms here. That randomness is **jitter**, and it is the part people leave out.
3. Client C drew the shortest wait and retries first. The app has only one request to deal with, and books it.
4. Client A comes back 25 ms later, alone. Booked.
5. Client B last, also alone. Booked. The same three requests that made a spike now arrive as a trickle.
6. If a retry fails again, its ceiling doubles — 200, 400, 800 ms, capped at 3200 — so the longer a failure lasts, the less pressure clients apply. Backoff without jitter keeps everyone in step at each doubling; you need both. And a client stops at its deadline: work after that is work nobody is waiting for.

**Legend:**
- **Client.** A phone or another program calling the hotel API. In this diagram: Clients A, B and C, each drawing its own random wait.
- **App instance.** One running copy of the hotel API. In this diagram: Your P10 app on localhost:5080.
- **Folded note.** What is true at that moment. In this diagram: The random wait each client drew.
- **Solid arrow with a number.** A request or a write, in the order of its number. In this diagram: Arrows 1, 3 and 5: the retries, in the order their waits end.
- **Dashed arrow.** A reply to an earlier request. In this diagram: Arrows 2, 4 and 6: each retry booked.
- **Icon marked "slow".** The component is running but answering late. In this diagram: The app, still busy from the overload.
- **Dashed vertical line.** Time for one component, running downwards. In this diagram: Time runs downwards. Lower on a line is later.
- **Badge above an icon.** What that component holds or shows at this step. In this diagram: What state the app is in.
- **Moving dot.** A message travelling during the current step. In this diagram: The dot runs along the arrow being sent in this step.

### Two separate ideas

**Exponential backoff** waits longer after each failure, so the longer a failure lasts the less pressure clients apply.

**Jitter** randomises each wait. With *full jitter* a client waits a random time between zero and the current ceiling.

Backoff without jitter is still dangerous: every client doubles at the same moment, so they stay in step and arrive together at 100 ms, then together at 200. **You need both.**

### Doubling from 100 ms, capped at 3200 ms

With full jitter each actual wait is a random value between zero and that attempt’s ceiling, so this is an upper bound rather than a plan. The last column is what you compare against the caller’s deadline.

| Attempt | Ceiling | Worst case elapsed |
| --- | --- | --- |
| 1 | 100 ms | 100 ms |
| 2 | 200 ms | 300 ms |
| 3 | 400 ms | 700 ms |
| 4 | 800 ms | 1500 ms |
| 5 | 1600 ms | 3100 ms |
| 6 | 3200 ms | 6300 ms |

### When to stop

Not after a fixed number of tries. **Retry while enough time remains for an attempt to plausibly succeed**, and stop when the deadline passes — work done after that is work nobody is waiting for.

And retry only what might succeed next time: a timeout, a connection failure, a `503`. **Never a `400` or a `422`** — the request is wrong, and sending it again will be wrong again, in larger numbers.

### Completed example: the retry helper and its test, in your language

The test fixes each wait at the ceiling and counts the sleeping instead of doing it, so it runs in a millisecond and its answer is exact: four attempts, 700 ms of waiting.

### The retry helper, then its test

#### C#

```csharp
using System.Diagnostics;

namespace HotelBooking.Api;

// P11 Step 6: retrying without making the problem worse.
//
// Two rules, and a third that matters more than both.
//   backoff   wait longer after each failure - 100 ms, 200, 400 ... up to a 3200 ms ceiling
//   jitter    wait a RANDOM time between 0 and that ceiling, so clients that failed together do
//             not come back together and re-create the overload that caused the failure
//   deadline  stop when the next wait would pass the moment the caller stops waiting
//
// The deadline is the rule people leave out, and it is the one that stops a retry loop running
// long after nobody is listening for the answer. It is measured on a clock, so it counts the
// attempts as well as the waits: an attempt that takes 5 s to fail uses 5 s of a 10 s deadline.
public static class Retry
{
    public const int BaseMs = 100;
    public const int CeilingMs = 3200;

    // Runs operation until it returns without throwing, or until the deadline. The last failure is
    // rethrown: a caller that has run out of budget is told why, not given a silent null.
    // wait picks the pause for a ceiling, sleep takes it and now reads the clock in milliseconds;
    // a test passes its own to count them.
    public static T WithBackoff<T>(Func<T> operation, int deadlineMs, Func<int, int>? wait = null, Action<int>? sleep = null, Func<long>? now = null)
    {
        var random = new Random();
        wait ??= ceiling => random.Next(ceiling + 1);   // full jitter: anywhere from 0 to the ceiling
        sleep ??= Thread.Sleep;
        var stopwatch = Stopwatch.StartNew();
        now ??= () => stopwatch.ElapsedMilliseconds;    // a monotonic clock: it never jumps back

        var start = now();
        var ceiling = BaseMs;
        while (true)
        {
            try
            {
                return operation();
            }
            catch (Exception)
            {
                var pause = wait(ceiling);
                // Ask BEFORE waiting: a wait that ends past the deadline is time spent on an
                // answer nobody will read. The clock has also run during the attempt itself.
                if (now() - start + pause > deadlineMs) throw;
                sleep(pause);
                // Doubled up to the ceiling rather than computed as a power of two, which would
                // overflow an int after enough attempts with short random waits.
                ceiling = Math.Min(ceiling * 2, CeilingMs);
            }
        }
    }
}


[Fact]
public void The_retry_helper_stops_at_its_deadline()
{
    var attempts = 0;
    var slept = 0;
    var clock = 0L;

    // Always fails, so only the deadline can end this. The waits are fixed at the ceiling and
    // the sleeping is counted rather than done, so the test is fast and its result is exact.
    // The clock is fake too: sleeping moves it on, and the attempts here take no time.
    var failure = Assert.Throws<InvalidOperationException>(() => Retry.WithBackoff<string>(
        () => { attempts++; throw new InvalidOperationException("the server never answered"); },
        deadlineMs: 1000, wait: ceiling => ceiling, sleep: ms => { slept += ms; clock += ms; }, now: () => clock));

    Assert.Equal("the server never answered", failure.Message);
    Assert.Equal(4, attempts);  // waits of 100, 200, 400 fit in 1000 ms; the 800 after the fourth does not
    Assert.Equal(700, slept);   // 100 + 200 + 400, and then it stopped

    // Now each attempt takes 300 ms to fail. This is the case the old deadline got wrong: it
    // counted only the sleeping, so it made 4 attempts and ran to 1900 ms.
    attempts = 0;
    slept = 0;
    clock = 0;
    Assert.Throws<InvalidOperationException>(() => Retry.WithBackoff<string>(
        () => { attempts++; clock += 300; throw new InvalidOperationException("the server never answered"); },
        deadlineMs: 1000, wait: ceiling => ceiling, sleep: ms => { slept += ms; clock += ms; }, now: () => clock));

    Assert.Equal(3, attempts);  // ends at 300, 700, 1200; at 1200 the 400 ms wait would pass 1000 ms
    Assert.Equal(300, slept);   // 100 + 200, and then it stopped
}
```

#### Python

```python
"""P11 Step 6: retrying without making the problem worse.

Two rules, and a third that matters more than both.
  backoff   wait longer after each failure - 100 ms, 200, 400 ... up to a 3200 ms ceiling
  jitter    wait a RANDOM time between 0 and that ceiling, so clients that failed together do
            not come back together and re-create the overload that caused the failure
  deadline  stop when the next wait would pass the moment the caller stops waiting

The deadline is the rule people leave out, and it is the one that stops a retry loop running
long after nobody is listening for the answer. It is measured on a clock, so it counts the
attempts as well as the waits: an attempt that takes 5 s to fail uses 5 s of a 10 s deadline.
"""
from __future__ import annotations

import random
import time
from typing import Callable, TypeVar

BASE_MS = 100
CEILING_MS = 3200

T = TypeVar("T")


def with_backoff(operation: Callable[[], T], deadline_ms: int,
                 wait: Callable[[int], int] | None = None,
                 sleep: Callable[[int], None] | None = None,
                 now: Callable[[], float] | None = None) -> T:
    """Runs operation until it returns without raising, or until the deadline.

    The last failure is re-raised: a caller that has run out of budget is told why, not given a
    silent None. wait picks the pause for a ceiling, sleep takes it and now reads the clock in
    milliseconds; a test passes its own to count them.
    """
    wait = wait or (lambda ceiling: random.randint(0, ceiling))  # full jitter: anywhere from 0 to the ceiling
    sleep = sleep or (lambda ms: time.sleep(ms / 1000))
    now = now or (lambda: time.monotonic() * 1000)  # a monotonic clock: it never jumps back

    start = now()
    ceiling = BASE_MS
    while True:
        try:
            return operation()
        except Exception:
            pause = wait(ceiling)
            # Ask BEFORE waiting: a wait that ends past the deadline is time spent on an answer
            # nobody will read. The clock has also run during the attempt itself.
            if now() - start + pause > deadline_ms:
                raise
            sleep(pause)
            # Doubled up to the ceiling rather than computed as a power of two, the same in every
            # course language: in C#, Java and Go that power would overflow an int one day.
            ceiling = min(ceiling * 2, CEILING_MS)


def test_the_retry_helper_stops_at_its_deadline(self) -> None:
    attempts = 0
    slept = 0
    clock = 0
    attempt_ms = 0  # how long one attempt takes to fail

    def operation() -> str:
        nonlocal attempts, clock
        attempts += 1
        clock += attempt_ms
        raise RuntimeError("the server never answered")

    def sleep(ms: int) -> None:
        nonlocal slept, clock
        slept += ms
        clock += ms

    # Always fails, so only the deadline can end this. The waits are fixed at the ceiling and
    # the sleeping is counted rather than done, so the test is fast and its result is exact.
    # The clock is fake too: sleeping moves it on, and the attempts here take no time.
    with self.assertRaises(RuntimeError) as failure:
        with_backoff(operation, deadline_ms=1000, wait=lambda ceiling: ceiling, sleep=sleep,
                     now=lambda: clock)

    self.assertEqual("the server never answered", str(failure.exception))
    self.assertEqual(4, attempts, "waits of 100, 200, 400 fit in 1000 ms; the 800 after the fourth does not")
    self.assertEqual(700, slept, "100 + 200 + 400, and then it stopped")

    # Now each attempt takes 300 ms to fail. This is the case the old deadline got wrong: it
    # counted only the sleeping, so it made 4 attempts and ran to 1900 ms.
    attempts, slept, clock, attempt_ms = 0, 0, 0, 300
    with self.assertRaises(RuntimeError):
        with_backoff(operation, deadline_ms=1000, wait=lambda ceiling: ceiling, sleep=sleep,
                     now=lambda: clock)

    self.assertEqual(3, attempts, "ends at 300, 700, 1200; at 1200 the 400 ms wait would pass 1000 ms")
    self.assertEqual(300, slept, "100 + 200, and then it stopped")
```

#### Java

```java
package hotelbooking.api;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntConsumer;
import java.util.function.IntUnaryOperator;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

// P11 Step 6: retrying without making the problem worse.
//
// Two rules, and a third that matters more than both.
//   backoff   wait longer after each failure - 100 ms, 200, 400 ... up to a 3200 ms ceiling
//   jitter    wait a RANDOM time between 0 and that ceiling, so clients that failed together do
//             not come back together and re-create the overload that caused the failure
//   deadline  stop when the next wait would pass the moment the caller stops waiting
//
// The deadline is the rule people leave out, and it is the one that stops a retry loop running
// long after nobody is listening for the answer. It is measured on a clock, so it counts the
// attempts as well as the waits: an attempt that takes 5 s to fail uses 5 s of a 10 s deadline.
public final class Retry {
    public static final int BASE_MS = 100;
    public static final int CEILING_MS = 3200;

    private Retry() {
    }

    // Full jitter: anywhere from 0 to the ceiling, a real sleep and the real clock.
    public static <T> T withBackoff(Supplier<T> operation, int deadlineMs) {
        return withBackoff(operation, deadlineMs, ceiling -> ThreadLocalRandom.current().nextInt(ceiling + 1), Retry::sleep);
    }

    // The real clock, with the wait and the sleep a caller chose.
    public static <T> T withBackoff(Supplier<T> operation, int deadlineMs, IntUnaryOperator wait, IntConsumer sleep) {
        return withBackoff(operation, deadlineMs, wait, sleep, Retry::monotonicMillis);
    }

    // Runs operation until it returns without throwing, or until the deadline. The last failure is
    // rethrown: a caller that has run out of budget is told why, not given a silent null.
    // wait picks the pause for a ceiling, sleep takes it and now reads the clock in milliseconds;
    // a test passes its own to count them.
    public static <T> T withBackoff(Supplier<T> operation, int deadlineMs, IntUnaryOperator wait, IntConsumer sleep,
            LongSupplier now) {
        long start = now.getAsLong();
        int ceiling = BASE_MS;
        while (true) {
            try {
                return operation.get();
            } catch (RuntimeException failure) {
                int pause = wait.applyAsInt(ceiling);
                // Ask BEFORE waiting: a wait that ends past the deadline is time spent on an
                // answer nobody will read. The clock has also run during the attempt itself.
                if (now.getAsLong() - start + pause > deadlineMs) throw failure;
                sleep.accept(pause);
                // Doubled up to the ceiling rather than computed as a power of two, which would
                // overflow an int after enough attempts with short random waits.
                ceiling = Math.min(ceiling * 2, CEILING_MS);
            }
        }
    }

    // A monotonic clock: it never jumps back, unlike the wall clock.
    private static long monotonicMillis() {
        return System.nanoTime() / 1_000_000;
    }

    private static void sleep(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException interrupted) {
            // Keep the request to stop for whoever owns this thread. The loop still ends, because
            // the deadline is read from the clock, but every later sleep returns at once, so the
            // attempts that remain come back to back.
            Thread.currentThread().interrupt();
        }
    }
}


@Test
void the_retry_helper_stops_at_its_deadline() {
    AtomicInteger attempts = new AtomicInteger();
    AtomicInteger slept = new AtomicInteger();
    AtomicInteger clock = new AtomicInteger();

    // Always fails, so only the deadline can end this. The waits are fixed at the ceiling and
    // the sleeping is counted rather than done, so the test is fast and its result is exact.
    // The clock is fake too: sleeping moves it on, and the attempts here take no time.
    IllegalStateException failure = assertThrows(IllegalStateException.class, () -> Retry.<String>withBackoff(
        () -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("the server never answered");
        },
        1000, ceiling -> ceiling, ms -> {
            slept.addAndGet(ms);
            clock.addAndGet(ms);
        }, clock::get));

    assertEquals("the server never answered", failure.getMessage());
    assertEquals(4, attempts.get());  // waits of 100, 200, 400 fit in 1000 ms; the 800 after the fourth does not
    assertEquals(700, slept.get());   // 100 + 200 + 400, and then it stopped

    // Now each attempt takes 300 ms to fail. This is the case the old deadline got wrong: it
    // counted only the sleeping, so it made 4 attempts and ran to 1900 ms.
    attempts.set(0);
    slept.set(0);
    clock.set(0);
    assertThrows(IllegalStateException.class, () -> Retry.<String>withBackoff(
        () -> {
            attempts.incrementAndGet();
            clock.addAndGet(300);
            throw new IllegalStateException("the server never answered");
        },
        1000, ceiling -> ceiling, ms -> {
            slept.addAndGet(ms);
            clock.addAndGet(ms);
        }, clock::get));

    assertEquals(3, attempts.get());  // ends at 300, 700, 1200; at 1200 the 400 ms wait would pass 1000 ms
    assertEquals(300, slept.get());   // 100 + 200, and then it stopped
}
```

#### Go

```go
package api

import (
	"math/rand/v2"
	"time"
)

// P11 Step 6: retrying without making the problem worse.
//
// Two rules, and a third that matters more than both.
//
//	backoff   wait longer after each failure - 100 ms, 200, 400 ... up to a 3200 ms ceiling
//	jitter    wait a RANDOM time between 0 and that ceiling, so clients that failed together do
//	          not come back together and re-create the overload that caused the failure
//	deadline  stop when the next wait would pass the moment the caller stops waiting
//
// The deadline is the rule people leave out, and it is the one that stops a retry loop running
// long after nobody is listening for the answer. It is measured on a clock, so it counts the
// attempts as well as the waits: an attempt that takes 5 s to fail uses 5 s of a 10 s deadline.
const (
	RetryBase    = 100 * time.Millisecond
	RetryCeiling = 3200 * time.Millisecond
)

// RetryWithBackoff runs operation until it returns no error, or until the deadline. The last error
// is returned: a caller that has run out of budget is told why, not given a silent zero value.
//
// wait picks the pause for a ceiling, sleep takes it and now reads the clock; nil means full
// jitter, time.Sleep and the time since the call began. A test passes its own to count them.
func RetryWithBackoff[T any](operation func() (T, error), deadline time.Duration,
	wait func(ceiling time.Duration) time.Duration, sleep func(pause time.Duration),
	now func() time.Duration) (T, error) {
	if wait == nil {
		wait = func(ceiling time.Duration) time.Duration { return rand.N(ceiling + 1) } // full jitter: anywhere from 0 to the ceiling
	}
	if sleep == nil {
		sleep = time.Sleep
	}
	if now == nil {
		origin := time.Now()
		now = func() time.Duration { return time.Since(origin) } // monotonic: it never jumps back
	}

	start := now()
	ceiling := RetryBase
	for {
		result, err := operation()
		if err == nil {
			return result, nil
		}
		pause := wait(ceiling)
		// Ask BEFORE waiting: a wait that ends past the deadline is time spent on an answer nobody
		// will read. The clock has also run during the attempt itself.
		if now()-start+pause > deadline {
			return result, err
		}
		sleep(pause)
		// Doubled up to the ceiling rather than computed as a power of two, which would overflow
		// after enough attempts with short random waits.
		ceiling = min(ceiling*2, RetryCeiling)
	}
}


func TestTheRetryHelperStopsAtItsDeadline(t *testing.T) {
	attempts := 0
	var slept, clock time.Duration

	// Always fails, so only the deadline can end this. The waits are fixed at the ceiling and the
	// sleeping is counted rather than done, so the test is fast and its result is exact.
	// The clock is fake too: sleeping moves it on, and the attempts here take no time.
	_, err := RetryWithBackoff(func() (string, error) {
		attempts++
		return "", errors.New("the server never answered")
	}, 1000*time.Millisecond,
		func(ceiling time.Duration) time.Duration { return ceiling },
		func(pause time.Duration) { slept += pause; clock += pause },
		func() time.Duration { return clock })

	if err == nil || err.Error() != "the server never answered" {
		t.Errorf("the last error was %v, want the server never answered", err)
	}
	if attempts != 4 {
		t.Errorf("%d attempts, want 4: waits of 100, 200, 400 fit in 1000 ms; the 800 after the fourth does not", attempts)
	}
	if slept != 700*time.Millisecond {
		t.Errorf("slept %v, want 700ms: 100 + 200 + 400, and then it stopped", slept)
	}

	// Now each attempt takes 300 ms to fail. This is the case the old deadline got wrong: it
	// counted only the sleeping, so it made 4 attempts and ran to 1900 ms.
	attempts, slept, clock = 0, 0, 0
	_, err = RetryWithBackoff(func() (string, error) {
		attempts++
		clock += 300 * time.Millisecond
		return "", errors.New("the server never answered")
	}, 1000*time.Millisecond,
		func(ceiling time.Duration) time.Duration { return ceiling },
		func(pause time.Duration) { slept += pause; clock += pause },
		func() time.Duration { return clock })

	if err == nil {
		t.Errorf("no error, want the server never answered")
	}
	if attempts != 3 {
		t.Errorf("%d attempts, want 3: they end at 300, 700, 1200 ms; at 1200 the 400 ms wait would pass 1000 ms", attempts)
	}
	if slept != 300*time.Millisecond {
		t.Errorf("slept %v, want 300ms: 100 + 200, and then it stopped", slept)
	}
}
```

#### JavaScript

```javascript
// P11 Step 6: retrying without making the problem worse.
//
// Two rules, and a third that matters more than both.
//   backoff   wait longer after each failure - 100 ms, 200, 400 ... up to a 3200 ms ceiling
//   jitter    wait a RANDOM time between 0 and that ceiling, so clients that failed together do
//             not come back together and re-create the overload that caused the failure
//   deadline  stop when the next wait would pass the moment the caller stops waiting
//
// The deadline is the rule people leave out, and it is the one that stops a retry loop running
// long after nobody is listening for the answer. It is measured on a clock, so it counts the
// attempts as well as the waits: an attempt that takes 5 s to fail uses 5 s of a 10 s deadline.
export const BASE_MS = 100;
export const CEILING_MS = 3200;

// Full jitter: anywhere from 0 to the ceiling, both included.
const anyWaitUpTo = ceiling => Math.floor(Math.random() * (ceiling + 1));
const pauseFor = milliseconds => new Promise(resolve => setTimeout(resolve, milliseconds));
// A monotonic clock in milliseconds: unlike Date.now(), it never jumps back.
const monotonicNow = () => performance.now();

// Runs operation until it answers without throwing, or until the deadline. The last failure is
// rethrown: a caller that has run out of budget is told why, not given a silent null.
// wait picks the pause for a ceiling, sleep takes it and now reads the clock in milliseconds;
// a test passes its own to count them.
export async function withBackoff(operation, deadlineMs, { wait = anyWaitUpTo, sleep = pauseFor, now = monotonicNow } = {}) {
  const start = now();
  let ceiling = BASE_MS;
  while (true) {
    try {
      return await operation();
    } catch (error) {
      const pause = wait(ceiling);
      // Ask BEFORE waiting: a wait that ends past the deadline is time spent on an answer nobody
      // will read. The clock has also run during the attempt itself.
      if (now() - start + pause > deadlineMs) throw error;
      await sleep(pause);
      // Doubled up to the ceiling rather than computed as a power of two, the same in every
      // course language: in C#, Java and Go that power would overflow an int one day.
      ceiling = Math.min(ceiling * 2, CEILING_MS);
    }
  }
}


test('the retry helper stops at its deadline', async () => {
  let attempts = 0;
  let slept = 0;
  let clock = 0;
  // The clock is fake too: sleeping moves it on.
  const fakeTime = {
    wait: ceiling => ceiling,
    sleep: milliseconds => { slept += milliseconds; clock += milliseconds; },
    now: () => clock,
  };

  // Always fails, so only the deadline can end this. The waits are fixed at the ceiling and the
  // sleeping is counted rather than done, so the test is fast and its result is exact. The
  // attempts here take no time.
  await assert.rejects(
    withBackoff(() => {
      attempts += 1;
      throw new Error('the server never answered');
    }, 1000, fakeTime),
    { message: 'the server never answered' },
  );

  assert.equal(attempts, 4, 'waits of 100, 200, 400 fit in 1000 ms; the 800 after the fourth does not');
  assert.equal(slept, 700, '100 + 200 + 400, and then it stopped');

  // Now each attempt takes 300 ms to fail. This is the case the old deadline got wrong: it
  // counted only the sleeping, so it made 4 attempts and ran to 1900 ms.
  attempts = 0;
  slept = 0;
  clock = 0;
  await assert.rejects(
    withBackoff(() => {
      attempts += 1;
      clock += 300;
      throw new Error('the server never answered');
    }, 1000, fakeTime),
    { message: 'the server never answered' },
  );

  assert.equal(attempts, 3, 'ends at 300, 700, 1200; at 1200 the 400 ms wait would pass 1000 ms');
  assert.equal(slept, 300, '100 + 200, and then it stopped');
});
```

#### Dart

```dart
/// P11 Step 6: retrying without making the problem worse.
///
/// Two rules, and a third that matters more than both.
///
///     backoff   wait longer after each failure - 100 ms, 200, 400 ... up to a 3200 ms ceiling
///     jitter    wait a RANDOM time between 0 and that ceiling, so clients that failed together do
///               not come back together and re-create the overload that caused the failure
///     deadline  stop when the next wait would pass the moment the caller stops waiting
///
/// The deadline is the rule people leave out, and it is the one that stops a retry loop running
/// long after nobody is listening for the answer. It is measured on a clock, so it counts the
/// attempts as well as the waits: an attempt that takes 5 s to fail uses 5 s of a 10 s deadline.
library;

import 'dart:async';
import 'dart:math';

const baseMs = 100;
const ceilingMs = 3200;

final _random = Random();
final _stopwatch = Stopwatch()..start();

// Full jitter: anywhere from 0 to the ceiling, both included.
int anyWaitUpTo(int ceiling) => _random.nextInt(ceiling + 1);

Future<void> pauseFor(int milliseconds) =>
    Future<void>.delayed(Duration(milliseconds: milliseconds));

// A monotonic clock in milliseconds: unlike DateTime.now(), it never jumps back.
int monotonicNow() => _stopwatch.elapsedMilliseconds;

/// Runs [operation] until it answers without throwing, or until the deadline. The last failure is
/// rethrown: a caller that has run out of budget is told why, not given a silent null.
///
/// [wait] picks the pause for a ceiling, [sleep] takes it and [now] reads the clock in
/// milliseconds; a test passes its own to count them.
Future<T> withBackoff<T>(FutureOr<T> Function() operation, int deadlineMs,
    {int Function(int ceiling) wait = anyWaitUpTo,
    FutureOr<void> Function(int milliseconds) sleep = pauseFor,
    int Function() now = monotonicNow}) async {
  final start = now();
  var ceiling = baseMs;
  while (true) {
    try {
      return await operation();
    } catch (failure) {
      final pause = wait(ceiling);
      // Ask BEFORE waiting: a wait that ends past the deadline is time spent on an answer nobody
      // will read. The clock has also run during the attempt itself.
      if (now() - start + pause > deadlineMs) rethrow;
      await sleep(pause);
      // Doubled up to the ceiling rather than computed as a power of two, which would overflow
      // an int after enough attempts with short random waits.
      ceiling = min(ceiling * 2, ceilingMs);
    }
  }
}


test('the retry helper stops at its deadline', () async {
  var attempts = 0;
  var slept = 0;
  var clock = 0;
  // The clock is fake too: sleeping moves it on.
  void sleep(int milliseconds) {
    slept += milliseconds;
    clock += milliseconds;
  }

  // Always fails, so only the deadline can end this. The waits are fixed at the ceiling and the
  // sleeping is counted rather than done, so the test is fast and its result is exact. The
  // attempts here take no time.
  await expectLater(
    withBackoff<String>(() {
      attempts++;
      throw TimeoutException('the server never answered');
    }, 1000, wait: (ceiling) => ceiling, sleep: sleep, now: () => clock),
    throwsA(isA<TimeoutException>()
        .having((failure) => failure.message, 'message', 'the server never answered')),
  );

  expect(attempts, 4,
      reason: 'waits of 100, 200, 400 fit in 1000 ms; the 800 after the fourth does not');
  expect(slept, 700, reason: '100 + 200 + 400, and then it stopped');

  // Now each attempt takes 300 ms to fail. This is the case the old deadline got wrong: it
  // counted only the sleeping, so it made 4 attempts and ran to 1900 ms.
  attempts = 0;
  slept = 0;
  clock = 0;
  await expectLater(
    withBackoff<String>(() {
      attempts++;
      clock += 300;
      throw TimeoutException('the server never answered');
    }, 1000, wait: (ceiling) => ceiling, sleep: sleep, now: () => clock),
    throwsA(isA<TimeoutException>()),
  );

  expect(attempts, 3,
      reason: 'ends at 300, 700, 1200; at 1200 the 400 ms wait would pass 1000 ms');
  expect(slept, 300, reason: '100 + 200, and then it stopped');
});
```

### Your turn · write the retry helper

Write it in your own language, as a small function next to your app code.

1. Write a function that takes an operation and a deadline, and retries it with a ceiling starting at 100 ms and doubling to a cap of 3200 ms.
2. Each wait is a random value between zero and the current ceiling — full jitter.
3. Measure the time on a clock started before the first attempt, so the attempts count as well as the waits. Stop when the next wait would end past the deadline, and return the last failure.
4. Add a test: give it an operation that always fails and a short deadline, and assert it stops rather than retrying forever.
5. Run your checks. Everything green.

**When you finish, you have:** A retry helper with backoff, jitter and a deadline, and a test that it stops.
### Explanation

Check whether retries are already happening at more than one layer — many HTTP clients and proxies retry by default. Three layers each retrying three times is twenty-seven requests for one logical call, which is its own small retry storm.



---

## 8. Step 7 · Write ADR-005

Record what you decided, what it costs, and what it does not cover.





### Completed example

Yours does not have to match this word for word, but it must name the same four things: the decision, the cost, the limit, and what you rejected.

### docs/adr-005-idempotent-booking.md

```text
# ADR-005: a booking can be retried safely

## Status
Accepted (P11)

## Context
A client that does not receive a reply cannot tell whether its booking was made.
L06 showed the three cases it cannot distinguish: the request was lost, the
server crashed before COMMIT, or the booking committed and the reply was lost.
Only the third leaves a reservation, and nothing available to the client says
which happened. Retrying blindly is correct twice and wrong once: in the third
case P09's exclusion constraint refuses the retry with 409, because the room is
already booked - by the same guest. She is told the room is taken while the
hotel holds it for her.

## Decision
A client may send an Idempotency-Key header with POST /reservations. The key
identifies the guest's intention to book, is generated by the client once when
the guest taps Book, and is sent unchanged on every attempt at that booking.

The server claims the key and makes the booking in ONE transaction. The key is
the primary key of idempotency_keys, so a repeat collides there.

On a collision the server compares a stored hash of the request:
  - the hash matches    -> answer 201 with the reservation it already made
  - the hash differs    -> answer 422; the key was reused for a different request

Two requests with the same key at the same moment cannot both book: the second
INSERT of the key waits for the first transaction, then finds the key taken and
answers like any retry.

The repeat answers with the reservation id stored under the key and the status
of a successful booking. It does not replay the first answer byte for byte from
storage: if the reservation was cancelled in between, the repeat still says
Confirmed, and GET or DELETE is how a client learns the current state.

Clients retry with exponential backoff from 100 ms, doubling to a 3200 ms cap,
with full jitter, and stop at the caller's deadline.

## Consequences
A retry after a lost reply is answered with the booking the first attempt made,
so the guest is never told her own room is taken, and a client does not have
to work out what happened.

It costs a table, a row per booking attempt, and a cleanup job: keys are deleted
after 24 hours, chosen to comfortably exceed how long any client keeps retrying.
A key deleted too early turns a retry back into a new booking.

The guarantee covers only what happens inside one database. If a future step
calls a payment provider, no transaction spans both, and the attempt will have
to be recorded before the call and marked complete after it.

It does not replace the exclusion constraint from P09. That stops two bookings
of one room for the same nights; this makes a repeated request get the answer
the first one got. Both are needed, and neither does the other's job.

## Rejected
Checking whether a matching booking already exists: the check travels over the
same network that just failed, and "a booking like this" is not well defined
when a guest may genuinely want two.

Making the client ask before retrying: it has nobody to ask, which is the
situation that started this.
```

### What a reader needs from it in six months

| Section | The question it answers |
| --- | --- |
| Context | Why was anything done at all? — a client cannot tell a lost reply from a lost request. |
| Decision | What exactly happens now, precisely enough to re-implement. |
| Consequences | What it costs: a table, a row per attempt, a cleanup job, and the 24-hour key lifetime that must not be shortened casually. |
| Rejected | What was considered and why it was not used, so nobody re-proposes it next year. |

### Your turn · write the ADR

1. Create `docs/adr-005-idempotent-booking.md`.
2. Write the Context in your own words: what a client cannot know, and why retrying blindly is unsafe.
3. Write the Decision: the header, the key, one transaction, the hash comparison, and the two answers.
4. Write the Consequences, including the key lifetime and what breaks if it is too short.
5. Write Rejected, with at least the “just check whether the booking exists” option and why it does not work.

**When you finish, you have:** docs/adr-005-idempotent-booking.md with Context, Decision, Consequences and Rejected sections.
### Explanation

The Consequences section is the one people skip and the one that is read later. “It costs a table and a cleanup job” is what tells a future maintainer not to delete keys after an hour to save space.



---

## 9. Check your project and see what comes next

Everything you built today, and where it goes next.





### Check your project

| Check | How |
| --- | --- |
| Your Step 1 test passes | Two identical requests with the same key get the same `201`, and one booking exists. |
| A reused key is refused | The same key with a different room answers `422`. |
| Two different keys make two bookings | The mechanism must not stop ordinary bookings. |
| A request with no `Idempotency-Key` still works | P10’s behaviour is unchanged for clients that do not send one. |
| `--demo` and `--race` behave as before | P11 must not touch the booking rule P09 built. |
| `docs/adr-005-idempotent-booking.md` exists | With Context, Decision, Consequences and Rejected. |

### Completed example: your folder at the end of P11

### hotel-booking folder

#### C#

```text
hotel-booking/   end of P11
├── db/
│   └── init.sql
├── docs/
│   ├── requests/
│   │   ├── maya-r7.json
│   │   ├── omar-r7.json
│   │   └── omar-r8.json
│   ├── adr-001-modular-monolith.md
│   ├── adr-002-cache-availability.md
│   ├── api-check.md
│   ├── cache-experiment.md
│   ├── capacity.md
│   ├── contexts.md
│   ├── design-notes.md
│   ├── diagrams.drawio
│   ├── l04-notes.md
│   ├── openapi.yaml
│   ├── quality-scenarios.md
│   └── requirements.md
├── HotelBooking/
│   ├── Api/
│   │   ├── AvailabilityCache.cs
│   │   ├── HotelApi.cs   CHANGED: POST /reservations reads Idempotency-Key
│   │   ├── Retry.cs   NEW
│   │   └── Stats.cs
│   ├── Notifications/
│   │   ├── Internal/
│   │   │   ├── EmailNotificationSender.cs
│   │   │   ├── QueuedNotificationSender.cs
│   │   │   └── SmsNotificationSender.cs
│   │   ├── Confirmation.cs
│   │   ├── INotificationSender.cs
│   │   └── NotificationCounts.cs
│   ├── Payments/
│   │   ├── Internal/
│   │   │   └── SimulatedPaymentService.cs
│   │   ├── IPaymentService.cs
│   │   └── PaymentStatus.cs
│   ├── Reservations/
│   │   ├── Internal/
│   │   │   ├── InMemoryIdempotencyStore.cs   NEW
│   │   │   ├── InMemoryReservationStore.cs
│   │   │   ├── PostgresIdempotencyStore.cs   NEW
│   │   │   └── PostgresReservationStore.cs   CHANGED: the keys share its DbContext; a deadlocked INSERT is retried once
│   │   ├── BookingResult.cs
│   │   ├── BookingService.cs
│   │   ├── DateRange.cs
│   │   ├── Guest.cs
│   │   ├── IIdempotencyStore.cs   NEW
│   │   ├── IReservationStore.cs
│   │   ├── OverlapRejectedException.cs
│   │   ├── Reservation.cs
│   │   └── ReservationStatus.cs
│   ├── Rooms/
│   │   ├── Internal/
│   │   │   ├── InMemoryRoomCatalog.cs
│   │   │   └── PostgresRoomCatalog.cs
│   │   ├── IRoomCatalog.cs
│   │   └── Room.cs
│   ├── HotelBooking.csproj
│   └── Program.cs   CHANGED: one transaction for the key and the booking
├── HotelBooking.Tests/
│   ├── ApiTests.cs   CHANGED: four more tests, 22 -> 26
│   ├── ArchitectureTests.cs
│   ├── BookingServiceTests.cs
│   └── HotelBooking.Tests.csproj
├── tools/
│   ├── burst.cs
│   ├── measure.cs
│   └── race-http.cs
└── docker-compose.yml
```

#### Python

```text
hotel-booking/   end of P11
├── db/
│   └── init.sql
├── docs/
│   ├── requests/
│   │   ├── maya-r7.json
│   │   ├── omar-r7.json
│   │   └── omar-r8.json
│   ├── adr-001-modular-monolith.md
│   ├── adr-002-cache-availability.md
│   ├── api-check.md
│   ├── cache-experiment.md
│   ├── capacity.md
│   ├── contexts.md
│   ├── design-notes.md
│   ├── diagrams.drawio
│   ├── l04-notes.md
│   ├── openapi.yaml
│   ├── quality-scenarios.md
│   └── requirements.md
├── hotel_booking/
│   ├── notifications/
│   │   ├── __init__.py
│   │   └── internal.py
│   ├── payments/
│   │   ├── __init__.py
│   │   └── internal.py
│   ├── reservations/
│   │   ├── __init__.py   CHANGED: exports IdempotencyStore and KeyClaim
│   │   ├── booking.py
│   │   ├── domain.py
│   │   ├── idempotency.py   NEW
│   │   └── internal.py   CHANGED: the two key stores; a deadlocked INSERT is retried once
│   ├── rooms/
│   │   ├── __init__.py
│   │   ├── catalog.py
│   │   └── internal.py
│   ├── __init__.py
│   ├── api_cache.py
│   ├── api_retry.py   NEW
│   └── api.py   CHANGED: POST reads Idempotency-Key; every handler returns its answer to the unit of work
├── tools/
│   ├── burst.py
│   ├── measure.py
│   └── race_http.py
├── docker-compose.yml
├── main.py   CHANGED: one transaction for the key and the booking
├── pyproject.toml
├── requirements.txt
├── test_api.py   CHANGED: four more tests, 19 -> 23
└── test_booking_service.py
```

#### Java

```text
hotel-booking/   end of P11
├── db/
│   └── init.sql
├── docs/
│   ├── requests/
│   │   ├── maya-r7.json
│   │   ├── omar-r7.json
│   │   └── omar-r8.json
│   ├── adr-001-modular-monolith.md
│   ├── adr-002-cache-availability.md
│   ├── api-check.md
│   ├── cache-experiment.md
│   ├── capacity.md
│   ├── contexts.md
│   ├── design-notes.md
│   ├── diagrams.drawio
│   ├── l04-notes.md
│   ├── openapi.yaml
│   ├── quality-scenarios.md
│   └── requirements.md
├── src/
│   ├── main/
│   │   ├── java/
│   │   │   └── hotelbooking/
│   │   │       ├── api/
│   │   │       │   ├── AvailabilityCache.java
│   │   │       │   ├── CountingReservationStore.java
│   │   │       │   ├── HotelApi.java   CHANGED: POST reads Idempotency-Key; every handler returns its answer to the unit of work
│   │   │       │   ├── Retry.java   NEW
│   │   │       │   └── Stats.java
│   │   │       ├── notifications/
│   │   │       │   ├── internal/
│   │   │       │   │   ├── EmailNotificationSender.java
│   │   │       │   │   ├── QueuedNotificationSender.java
│   │   │       │   │   └── SmsNotificationSender.java
│   │   │       │   ├── Confirmation.java
│   │   │       │   ├── CountingNotificationSender.java
│   │   │       │   ├── NotificationCounts.java
│   │   │       │   └── NotificationSender.java
│   │   │       ├── payments/
│   │   │       │   ├── internal/
│   │   │       │   │   └── SimulatedPaymentService.java
│   │   │       │   ├── PaymentService.java
│   │   │       │   └── PaymentStatus.java
│   │   │       ├── reservations/
│   │   │       │   ├── internal/
│   │   │       │   │   ├── InMemoryIdempotencyStore.java   NEW
│   │   │       │   │   ├── InMemoryReservationStore.java
│   │   │       │   │   ├── PostgresIdempotencyStore.java   NEW
│   │   │       │   │   └── PostgresReservationStore.java   CHANGED: JDBC INSERT in a savepoint, retried once on a deadlock
│   │   │       │   ├── BookingResult.java
│   │   │       │   ├── BookingService.java
│   │   │       │   ├── DateRange.java
│   │   │       │   ├── Guest.java
│   │   │       │   ├── IdempotencyStore.java   NEW
│   │   │       │   ├── KeyClaim.java   NEW
│   │   │       │   ├── OverlapRejectedException.java
│   │   │       │   ├── Reservation.java
│   │   │       │   ├── ReservationStatus.java
│   │   │       │   └── ReservationStore.java
│   │   │       ├── rooms/
│   │   │       │   ├── internal/
│   │   │       │   │   ├── InMemoryRoomCatalog.java
│   │   │       │   │   └── PostgresRoomCatalog.java
│   │   │       │   ├── Room.java
│   │   │       │   └── RoomCatalog.java
│   │   │       └── Main.java   CHANGED: one transaction for the key and the booking
│   │   └── resources/
│   │       └── application.properties
│   └── test/
│       └── java/
│           └── hotelbooking/
│               ├── ApiTests.java   CHANGED: four more tests, 22 -> 26
│               ├── ArchitectureTests.java
│               └── BookingServiceTests.java
├── tools/
│   ├── Burst.java
│   ├── Measure.java
│   └── RaceHttp.java
├── docker-compose.yml
└── pom.xml
```

#### Go

```text
hotel-booking/   end of P11
├── api/
│   ├── api_test.go   CHANGED: four more tests, 22 -> 26
│   ├── api.go   CHANGED: POST reads Idempotency-Key; every handler returns its answer to the unit of work
│   ├── cache.go
│   ├── retry.go   NEW
│   └── stats.go
├── db/
│   └── init.sql
├── docs/
│   ├── requests/
│   │   ├── maya-r7.json
│   │   ├── omar-r7.json
│   │   └── omar-r8.json
│   ├── adr-001-modular-monolith.md
│   ├── adr-002-cache-availability.md
│   ├── api-check.md
│   ├── cache-experiment.md
│   ├── capacity.md
│   ├── contexts.md
│   ├── design-notes.md
│   ├── diagrams.drawio
│   ├── l04-notes.md
│   ├── openapi.yaml
│   ├── quality-scenarios.md
│   └── requirements.md
├── notifications/
│   ├── internal.go
│   ├── notifications.go
│   └── queue_test.go
├── payments/
│   ├── internal.go
│   └── payments.go
├── reservations/
│   ├── booking_test.go
│   ├── booking.go
│   ├── domain.go
│   ├── idempotency.go   NEW
│   └── internal.go   CHANGED: the two key stores; a deadlocked INSERT is retried once
├── rooms/
│   ├── internal.go
│   └── rooms.go
├── tools/
│   ├── burst/
│   │   └── main.go
│   ├── measure/
│   │   └── main.go
│   └── race/
│       └── main.go
├── architecture_test.go
├── docker-compose.yml
├── go.mod
├── go.sum
└── main.go   CHANGED: one transaction for the key and the booking
```

#### JavaScript

```text
hotel-booking/   end of P11
├── db/
│   └── init.sql
├── docs/
│   ├── requests/
│   │   ├── maya-r7.json
│   │   ├── omar-r7.json
│   │   └── omar-r8.json
│   ├── adr-001-modular-monolith.md
│   ├── adr-002-cache-availability.md
│   ├── api-check.md
│   ├── cache-experiment.md
│   ├── capacity.md
│   ├── contexts.md
│   ├── design-notes.md
│   ├── diagrams.drawio
│   ├── l04-notes.md
│   ├── openapi.yaml
│   ├── quality-scenarios.md
│   └── requirements.md
├── src/
│   ├── notifications/
│   │   ├── internal/
│   │   │   ├── email.js
│   │   │   ├── queued.js
│   │   │   └── sms.js
│   │   └── index.js
│   ├── payments/
│   │   ├── internal/
│   │   │   └── simulated.js
│   │   └── index.js
│   ├── reservations/
│   │   ├── internal/
│   │   │   ├── idempotency-store.js   NEW
│   │   │   ├── postgres-idempotency-store.js   NEW
│   │   │   ├── postgres-store.js   CHANGED: SAVEPOINT around the INSERT; a deadlock is retried once
│   │   │   └── store.js
│   │   ├── booking.js
│   │   ├── domain.js
│   │   ├── idempotency.js   NEW
│   │   └── index.js   CHANGED: exports KeyClaim
│   ├── rooms/
│   │   ├── internal/
│   │   │   ├── catalog.js
│   │   │   └── postgres-catalog.js
│   │   └── index.js
│   ├── api-cache.js
│   ├── api-retry.js   NEW
│   └── api.js   CHANGED: POST reads Idempotency-Key; every handler returns its answer to the unit of work
├── test/
│   ├── api.test.js   CHANGED: four more tests, 22 -> 26
│   ├── architecture.test.js
│   └── booking.test.js
├── tools/
│   ├── burst.js
│   ├── measure.js
│   └── race-http.js
├── docker-compose.yml
├── main.js   CHANGED: one transaction for the key and the booking
├── package-lock.json
└── package.json
```

#### Dart

```text
hotel-booking/   end of P11
├── bin/
│   └── main.dart   CHANGED: one transaction for the key and the booking
├── db/
│   └── init.sql
├── docs/
│   ├── requests/
│   │   ├── maya-r7.json
│   │   ├── omar-r7.json
│   │   └── omar-r8.json
│   ├── adr-001-modular-monolith.md
│   ├── adr-002-cache-availability.md
│   ├── api-check.md
│   ├── cache-experiment.md
│   ├── capacity.md
│   ├── contexts.md
│   ├── design-notes.md
│   ├── diagrams.drawio
│   ├── l04-notes.md
│   ├── openapi.yaml
│   ├── quality-scenarios.md
│   └── requirements.md
├── lib/
│   ├── notifications/
│   │   ├── src/
│   │   │   ├── email.dart
│   │   │   ├── queued.dart
│   │   │   └── sms.dart
│   │   └── notifications.dart
│   ├── payments/
│   │   ├── src/
│   │   │   └── simulated.dart
│   │   └── payments.dart
│   ├── reservations/
│   │   ├── src/
│   │   │   ├── booking.dart
│   │   │   ├── domain.dart
│   │   │   ├── idempotency_store.dart   NEW
│   │   │   ├── idempotency.dart   NEW
│   │   │   ├── postgres_idempotency_store.dart   NEW
│   │   │   ├── postgres_store.dart   CHANGED: SAVEPOINT around the INSERT; a deadlock is retried once
│   │   │   └── store.dart
│   │   └── reservations.dart   CHANGED: exports IdempotencyStore and KeyClaim
│   ├── rooms/
│   │   ├── src/
│   │   │   ├── catalog.dart
│   │   │   └── postgres_catalog.dart
│   │   └── rooms.dart
│   ├── api_cache.dart
│   ├── api_retry.dart   NEW
│   └── api.dart   CHANGED: POST reads Idempotency-Key; every handler returns its answer to the unit of work
├── test/
│   ├── api_test.dart   CHANGED: four more tests, 22 -> 26
│   ├── architecture_test.dart
│   └── booking_service_test.dart
├── tool/
│   ├── burst.dart
│   ├── measure.dart
│   └── race_http.dart
├── analysis_options.yaml
├── docker-compose.yml
└── pubspec.yaml   CHANGED: crypto 3.0.8, for the md5 request hash
```

### Completed example: what your checks print

### Your checks

#### C#

```text
Passed!  - Failed: 0, Passed: 26, Skipped: 0, Total: 26
```

#### Python

```text
python -m unittest
Ran 23 tests
OK

lint-imports
Contracts: 3 kept, 0 broken.
```

#### Java

```text
Tests run: 26, Failures: 0, Errors: 0, Skipped: 0
```

#### Go

```text
go test ./...
ok      hotelbooking                 (3 architecture tests)
ok      hotelbooking/api             (10 API tests)
ok      hotelbooking/notifications   (3 queue tests)
ok      hotelbooking/reservations    (10 booking tests)
```

#### JavaScript

```text
node --test
ℹ tests 26
ℹ pass 26
ℹ fail 0
```

#### Dart

```text
dart test
+26: All tests passed!
```

### What you can now say

A client can retry a booking and get the answer the first attempt got — never a `409` for its own room — and it never has to work out what happened to the first attempt. **That is the whole point: you stopped trying to find out, and made the retry safe instead.**

### What comes next

**P12 · Read replica and read-your-writes** is the practice of L06.2. You add a second PostgreSQL server that follows your database, measure how far behind it runs, move the search to it, and make the booking page keep a promise the guest can actually notice: she always sees her own booking.

### Your turn · save your work

1. Run your full checks one last time and confirm everything is green.
2. Commit your work with the message `P11: idempotent booking and safe retry`.
3. Check `docs/` has adr-005 beside the four ADRs from earlier practices (adr-001 to adr-004).
4. Keep this folder: P12 starts from exactly what you have now.

**When you finish, you have:** A committed project with an idempotent booking endpoint, a retry helper, and five ADRs.
### Explanation

If a check above fails, the most common cause is the key being claimed outside the booking’s transaction — which passes the simple tests and leaves the dangerous gap. Re-read Step 3 before moving on.
