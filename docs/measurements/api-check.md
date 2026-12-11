# API check: seven requests against PostgreSQL

Start from an empty database, then start the app in a second terminal:

```text
docker compose down -v
docker compose up -d
```

Run each request from the hotel-booking folder. curl prints the body, then the status code (on Windows type curl.exe).
Write ✓ after a request when your answer is exactly the expected one.

## 1. Search 12–14 Nov: R7 and R8 are free ✓

```text
curl -s -w "\n%{http_code}\n" "http://localhost:5080/rooms/availability?checkIn=2026-11-12&checkOut=2026-11-14"
```

Expected:

```text
{"checkIn":"2026-11-12","checkOut":"2026-11-14","rooms":[{"number":"R7","type":"Standard"},{"number":"R8","type":"Deluxe"}],"next":null}
200
```

## 2. Maya books R7 for 12–14 Nov ✓

```text
curl -s -w "\n%{http_code}\n" -X POST -H "Content-Type: application/json" --data "@docs/requests/maya-r7.json" http://localhost:5080/reservations
```

Expected:

```text
{"id":"R101","status":"Confirmed","notificationFailed":false}
201
```

## 3. Omar asks for R7 for 13–15 Nov: the night of the 13th is Maya’s ✓

```text
curl -s -w "\n%{http_code}\n" -X POST -H "Content-Type: application/json" --data "@docs/requests/omar-r7.json" http://localhost:5080/reservations
```

Expected:

```text
{"title":"Unavailable","status":409,"detail":"The room is booked for at least one night of this stay."}
409
```

## 4. Omar asks for R8 for 15–15 Nov: no night at all ✓

```text
curl -s -w "\n%{http_code}\n" -X POST -H "Content-Type: application/json" --data "@docs/requests/omar-r8.json" http://localhost:5080/reservations
```

Expected:

```text
{"title":"InvalidDates","status":400,"detail":"checkOut must be after checkIn."}
400
```

## 5. Search 12–14 Nov again: only R8 is free ✓

```text
curl -s -w "\n%{http_code}\n" "http://localhost:5080/rooms/availability?checkIn=2026-11-12&checkOut=2026-11-14"
```

Expected:

```text
{"checkIn":"2026-11-12","checkOut":"2026-11-14","rooms":[{"number":"R8","type":"Deluxe"}],"next":null}
200
```

## 6. Cancel R101 ✓

```text
curl -s -w "\n%{http_code}\n" -X DELETE http://localhost:5080/reservations/R101
```

Expected:

```text
204
```

## 7. Cancel R101 a second time ✓

```text
curl -s -w "\n%{http_code}\n" -X DELETE http://localhost:5080/reservations/R101
```

Expected:

```text
{"title":"NotFound","status":404,"detail":"There is no confirmed reservation R101."}
404
```

## Restart check: the booking survives

## 8. Maya books R7 for 12–14 Nov again ✓

```text
curl -s -w "\n%{http_code}\n" -X POST -H "Content-Type: application/json" --data "@docs/requests/maya-r7.json" http://localhost:5080/reservations
```

Expected:

```text
{"id":"R102","status":"Confirmed","notificationFailed":false}
201
```

## 9. Stop the app (Ctrl+C in its terminal) and start it again ✓

## 10. After the restart, search 12–14 Nov: R7 is still booked ✓

```text
curl -s -w "\n%{http_code}\n" "http://localhost:5080/rooms/availability?checkIn=2026-11-12&checkOut=2026-11-14"
```

Expected:

```text
{"checkIn":"2026-11-12","checkOut":"2026-11-14","rooms":[{"number":"R8","type":"Deluxe"}],"next":null}
200
```

R7 is still booked after the restart: the reservation lives in PostgreSQL, not in the app's memory.

## The reservations table after the restart check

```text
docker compose exec db psql -U hotel -d hotel -c "SELECT id, guest_name, room, check_in, check_out, status FROM reservations ORDER BY id;"

  id  | guest_name | room |  check_in  | check_out  |  status
------+------------+------+------------+------------+-----------
 R101 | Maya       | R7   | 2026-11-12 | 2026-11-14 | Cancelled
 R102 | Maya       | R7   | 2026-11-12 | 2026-11-14 | Confirmed
(2 rows)
```

Checked on 20 November 2026 against an empty database (docker compose down -v, then up -d): all seven answers and the restart check matched exactly.

## Re-checked at the end of P12c (11 December 2026)

Two P07 checks that had no record before:

| Check | Answer |
|---|---|
| `GET /rooms/availability?checkIn=2026-10-01&checkOut=2026-10-03&limit=1` | 200, `"rooms":[{"number":"R7","type":"Standard"}],"next":"R7"` ✓ |
| the same with `&after=R7` | 200, `"rooms":[{"number":"R8","type":"Deluxe"}],"next":null` ✓ |
| the same with `limit=0` | 400 InvalidRequest, "limit must be a whole number from 1 to 100." ✓ |
| `GET /openapi.yaml` | 200, `application/yaml` ✓ |
| `docs/openapi.yaml` | parses as OpenAPI 3.1.0, contract 1.6.0, 5 paths, all 11 `$ref`s resolve ✓ |

Paging is now also covered by `ApiTests.a_search_pages_with_limit_and_after`.

