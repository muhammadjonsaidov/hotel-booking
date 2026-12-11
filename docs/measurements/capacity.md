# Capacity estimate: hotel booking app

These are estimates from assumptions, not measurements. P08 measures the real app.

## Assumptions

| Assumption | Value | Reason |
|---|---|---|
| Visitors per day | 1,440 | the booking page today: about one visitor a minute |
| Searches per visitor | 20 | guests try several dates |
| Bookings per day | 20 | 40 rooms, most stays are two nights |
| Peak factor | 10 | Friday evenings and holiday sales |
| Queries per search | 40 | FindFreeRooms asks once per room |

## Results

| Number | Calculation | Result |
|---|---|---|
| Searches, average | 28,800 ÷ 86,400 s | 0.33 per second |
| Searches, peak | 0.33 × 10 | 3.33 per second = 200 a minute (S1) |
| Database queries, peak | 3.33 × 40 rooms | 133 per second |
| Storage | 20 × 365 × 600 bytes | 4.38 MB a year |
| Bandwidth, peak | 3.33 × 2 KB and 0.17 × 2 MB | search 6.67 KB/s, photos 333 KB/s |

## To measure later

- p95 of 1,000 searches for 12–14 Nov, target ≤ 1 s (S1): measured in P08 - 3.4 ms without a cache, 2.4 ms with it, far inside the target ([cache-experiment.md](cache-experiment.md)).
- Database queries per search (GET /stats): measured in P08 - 2 per search without a cache (2,000 for 1,000 searches), 2 in all with the cache (999 hits), one per room, as the estimate above assumed (40 rooms: 40) ([cache-experiment.md](cache-experiment.md)).
