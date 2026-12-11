-- P12b: the payments database - a second PostgreSQL, standing in for the system that holds the
-- guests' money. PostgreSQL runs this file once, when the payments database is first created.
-- P12c Step 3: it is the card company now - another company's system, which commits every charge and
-- refund at once and never holds a transaction open for the hotel.

-- What each guest has. Nobody may spend money they do not have.
CREATE TABLE accounts (
    guest_email text PRIMARY KEY,
    balance     numeric(10,2) NOT NULL CHECK (balance >= 0),
    closed      boolean NOT NULL DEFAULT false   -- P12c Step 4: a closed card takes nothing and gives nothing back
);

-- P12c Step 3: what the card company decided, one row per request id the hotel sent (c-R101 for a
-- charge, r-R101 for its refund), written in the same transaction as the money. Asked again with the
-- same id, it answers from this row and never acts twice. 'void' marks a charge id refunded before the
-- charge arrived: that charge can never be taken.
CREATE TABLE charges (
    request_id     text PRIMARY KEY,
    reservation_id text NOT NULL,
    guest_email    text NOT NULL,
    kind           text NOT NULL CHECK (kind IN ('charge', 'declined', 'refund', 'void')),
    amount         numeric(10,2) NOT NULL CHECK (amount >= 0)
);

INSERT INTO accounts (guest_email, balance) VALUES
    ('maya@example.com', 500),
    ('omar@example.com', 500),
    ('nora@example.com', 500),
    ('ali@example.com',  100);

-- P10's tools/Burst.java books as guest1R7@example.com ... guest15R8@example.com. They get accounts
-- too, so it still books.
INSERT INTO accounts (guest_email, balance)
SELECT format('guest%s%s@example.com', night, room), 500
FROM generate_series(1, 15) AS night, unnest(ARRAY['R7', 'R8']) AS room;
