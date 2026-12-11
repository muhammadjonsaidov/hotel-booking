package hotelbooking.reservations.internal;

import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Guest;
import hotelbooking.reservations.Reservation;
import hotelbooking.reservations.ReservationStatus;
import hotelbooking.reservations.OverlapRejectedException;
import hotelbooking.reservations.ReservationStore;
import hotelbooking.reservations.SpecialRequestState;
import hotelbooking.rooms.Room;
import jakarta.persistence.EntityManager;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import org.hibernate.Session;

// Keeps reservations in PostgreSQL. Main creates one per request (a unit of work): it remembers
// the reservations it hands out, and saveChanges writes their changes.
public class PostgresReservationStore implements ReservationStore {
    // P12c Step 5: a version is a JSON object of counters in the version column: {"A": 1, "B": 1}.
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Integer>> VERSION = new TypeReference<>() {};

    private final EntityManager db;
    private final List<Room> rooms;
    private final Map<ReservationRow, Reservation> loaded = new LinkedHashMap<>();

    public PostgresReservationStore(EntityManager db, List<Room> rooms) {
        this.db = db;
        this.rooms = rooms;
    }

    @Override
    public int count() {
        return db.createQuery("SELECT count(r) FROM ReservationRow r", Long.class).getSingleResult().intValue();
    }

    @Override
    public boolean hasOverlap(Room room, DateRange stay) {
        return countConfirmed(room, stay) > 0;
    }

    // The name of the exclusion constraint in db/init.sql, and PostgreSQL's SQLSTATE for "a row
    // conflicted with an exclusion constraint". The store recognises exactly this one violation.
    private static final String NO_OVERLAP_CONSTRAINT = "reservations_no_overlap";
    private static final String EXCLUSION_VIOLATION = "23P01";

    // Set when the constraint refused a save. Main.java reads it and rolls the request back.
    private boolean refused;

    // True when the booking rule refused this request's INSERT, so its transaction must be rolled
    // back instead of committed.
    public boolean wasRefused() {
        return refused;
    }

    // nextval never hands the same number to two callers, and it does not wait for, or roll back
    // with, the transaction that asked for it. That is exactly what an id needs, and it is what
    // stops two requests in this language both being given R101.
    @Override
    public String nextReservationId() {
        Number next = (Number) db.createNativeQuery("SELECT nextval('reservation_ids')").getSingleResult();
        return "R" + next.longValue();
    }

    // PostgreSQL's SQLSTATE for "deadlock detected". Two requests inserting overlapping stays at the
    // same moment can each wait for the other inside the exclusion constraint; PostgreSQL then
    // cancels one of them. Trying that one again is safe, and the second try is told the truth.
    private static final String DEADLOCK = "40P01";

    // P11: the INSERT goes through plain JDBC, on the connection that holds the request's
    // transaction, inside a savepoint. The key claimed before it is in the same transaction, and a
    // refused INSERT must not poison that transaction: rolling back to the savepoint undoes only
    // this statement, so the request can still release its key and answer. (Through JPA, a failed
    // flush would mark the whole transaction rollback-only.)
    @Override
    public void save(Reservation reservation) {
        boolean overlap = db.unwrap(Session.class).doReturningWork(connection -> {
            for (int attempt = 1; ; attempt++) {
                Savepoint savepoint = connection.setSavepoint("save_reservation");
                try (PreparedStatement insert = connection.prepareStatement("""
                        INSERT INTO reservations (id, guest_name, guest_email, room, check_in, check_out, status)
                        VALUES (?, ?, ?, ?, ?, ?, ?)""")) {
                    insert.setString(1, reservation.id());
                    insert.setString(2, reservation.guest().name());
                    insert.setString(3, reservation.guest().email());
                    insert.setString(4, reservation.room().number());
                    insert.setObject(5, reservation.stay().checkIn());
                    insert.setObject(6, reservation.stay().checkOut());
                    insert.setString(7, reservation.status().text());
                    insert.executeUpdate(); // INSERT now: the constraint answers here, not at the end of the request
                    connection.releaseSavepoint(savepoint);
                    return false;
                } catch (SQLException failure) {
                    connection.rollback(savepoint); // undo only this statement; the transaction stays usable
                    if (isOverlapRefusal(failure)) return true;
                    if (DEADLOCK.equals(failure.getSQLState()) && attempt == 1) continue; // once, then give up
                    throw failure; // a duplicate id, or anything else: a real fault, not a double booking
                }
            }
        });
        if (overlap) {
            // Remember that the booking was refused, so the unit of work rolls back rather than commits.
            refused = true;
            throw new OverlapRejectedException(
                    reservation.room().number() + " already has a reservation holding these nights.");
        }
    }

    private static boolean isOverlapRefusal(SQLException failure) {
        return EXCLUSION_VIOLATION.equals(failure.getSQLState())
                && String.valueOf(failure.getMessage()).contains(NO_OVERLAP_CONSTRAINT);
    }

    // Returns null when no reservation has that id.
    @Override
    public Reservation find(String id) {
        ReservationRow row = db.find(ReservationRow.class, id);
        if (row == null) return null;
        Room room = rooms.stream().filter(candidate -> candidate.number().equals(row.room)).findFirst().orElseThrow();
        Reservation reservation = new Reservation(row.id, new Guest(row.guestName, row.guestEmail), room,
            new DateRange(row.checkIn, row.checkOut), ReservationStatus.fromText(row.status));
        reservation.setSpecialRequest(row.specialRequest, row.version == null ? Map.of() : JSON.readValue(row.version, VERSION));
        loaded.put(row, reservation);
        return reservation;
    }

    // Reservations that hold this room - P12c: Pending as well as Confirmed, the semantic lock - and share
    // at least one night with the stay.
    @Override
    public int countConfirmed(Room room, DateRange stay) {
        return db.createQuery("""
                SELECT count(r) FROM ReservationRow r WHERE r.room = :room AND r.status IN ('Pending', 'Confirmed')
                AND r.checkIn < :checkOut AND :checkIn < r.checkOut""", Long.class)
            .setParameter("room", room.number())
            .setParameter("checkIn", stay.checkIn())
            .setParameter("checkOut", stay.checkOut())
            .getSingleResult().intValue();
    }

    // The end of the request: copy each loaded reservation's status to its row; JPA writes what changed.
    public void saveChanges() {
        loaded.forEach((row, reservation) -> row.status = reservation.status().text());
        db.flush();
    }

    // P12c Step 5. FOR UPDATE: two edits of one booking at the same moment are compared one after the other,
    // each against what the other left - never both against the same old version.
    @Override
    public SpecialRequestState lockSpecialRequest(String id) {
        return db.unwrap(Session.class).doReturningWork(connection -> {
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT status, special_request, version::text AS version FROM reservations WHERE id = ? FOR UPDATE")) {
                select.setString(1, id);
                try (ResultSet row = select.executeQuery()) {
                    if (!row.next()) return null;
                    return new SpecialRequestState(ReservationStatus.fromText(row.getString("status")),
                        row.getString("special_request"), JSON.readValue(row.getString("version"), VERSION));
                }
            }
        });
    }

    @Override
    public void writeSpecialRequest(String id, String text, Map<String, Integer> version) {
        update("UPDATE reservations SET special_request = ?, version = CAST(? AS jsonb) WHERE id = ?",
            text, JSON.writeValueAsString(version), id);
    }

    // ON CONFLICT DO NOTHING: the tablet sending the same edit twice is still one clash.
    @Override
    public void keepClash(String id, SpecialRequestState kept, String otherText, Map<String, Integer> otherVersion) {
        update("""
                INSERT INTO clashes (reservation_id, kept_request, kept_version, other_request, other_version)
                VALUES (?, ?, CAST(? AS jsonb), ?, CAST(? AS jsonb)) ON CONFLICT DO NOTHING""",
            id, kept.text(), JSON.writeValueAsString(kept.version()), otherText, JSON.writeValueAsString(otherVersion));
    }

    // One statement on the transaction's connection, in plain JDBC like save.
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
