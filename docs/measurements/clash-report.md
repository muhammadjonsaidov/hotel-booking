# A clash, reported

R101 is Maya's confirmed booking of R7, 12-14 November, its special request at version `{}`. Three edits of it arrive, each saying which version it was based on (`PUT /reservations/R101/special-request`, the files in `docs/requests/`). The hotel app is machine A; the front desk's tablet, which kept its own copy of R101 while its Wi-Fi was down and counted its change as machine B, is played by `front-desk-extra-bed.json` - the message it sends when it reconnects.

| Edit | Based on | Stored then | Answer |
|---|---|---|---|
| Maya's phone: late checkout | {} | {} | 200, version {"A":1} |
| Maya's phone: early check-in | {} | {"A":1} | 409 VersionStale: older |
| The tablet: extra bed | {"B":1} | {"A":1} | 409 EditClash: kept both |

R101 still says "late checkout" (`GET /reservations/R101`: `"specialRequest":"late checkout","version":{"A":1}`); the clashes table holds both requests for the front desk:

```
 reservation_id | kept_request  | kept_version | other_request | other_version
----------------+---------------+--------------+---------------+---------------
 R101           | late checkout | {"A": 1}     | extra bed     | {"B": 1}
```

Also seen on the same run: the tablet sending its edit a second time answered 409 EditClash again and left one clash row (`ON CONFLICT DO NOTHING`); Maya's late checkout sent again, as after a lost reply, answered 200 with the stored `{"A":1}` - the stored text is already the one it asks for; and an edit based on `{"A":5}` answered 400, because only A counts for A and A has made one change.

With a timestamp instead, the tablet's clock - 200 ms fast - would have won, and the late checkout would have disappeared without an error or a log line.

## The same two edits, decided by a clock instead - worked out, not observed

The tablet's clock running 200 ms fast is the lecture's Tashkent machine.

| Edit | Stamped | Kept |
|---|---|---|
| Maya's late checkout, machine A | 10:00:00.04 (A's clock is right) | late checkout |
| The tablet's extra bed, machine B | 10:00:00.20 (B's clock runs 200 ms fast) | extra bed |
| Last write wins keeps | the larger stamp: .20 | "extra bed" - and "late checkout" is gone, with no error and no log line |

The version vector does not decide which request is right - nobody but the front desk can - it only notices that neither edit saw the other, and keeps both.
