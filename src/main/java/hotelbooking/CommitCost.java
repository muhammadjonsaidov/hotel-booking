package hotelbooking;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * P12b Step 4: times one hotel row + one payments row, 200 times each as two plain commits and as two-phase
 * commit, on scratch tables only (dropped afterwards). The ways alternate so drift hits both; 20 warm-up rounds
 * are discarded. An app mode (--commit-cost), not a tools/ script, because the jar has the PostgreSQL driver.
 */
final class CommitCost {
    static final int ROUNDS = 200;
    static final int WARM_UP = 20;

    /** One commit strategy, given both connections and the job number. */
    @FunctionalInterface
    interface Way {
        void run(Connection hotel, Connection payments, int job) throws SQLException;
    }

    private CommitCost() {
    }

    static Connection connect(String portVariable, String defaultPort, String database) throws SQLException {
        /* Autocommit: BEGIN and COMMIT are sent as written, so only the SQL below is timed, nothing the driver adds. */
        return DriverManager.getConnection("jdbc:postgresql://localhost:"
            + System.getenv().getOrDefault(portVariable, defaultPort) + "/" + database, "hotel", Main.DB_PASSWORD);
    }

    static void oneAfterTheOther(Connection hotel, Connection payments, int job) throws SQLException {
        execute(hotel, "BEGIN");
        execute(hotel, "INSERT INTO cost_bookings VALUES (?)", job);
        execute(hotel, "COMMIT");
        execute(payments, "BEGIN");
        execute(payments, "INSERT INTO cost_payments VALUES (?)", job);
        execute(payments, "COMMIT");
    }

    static void twoPhase(Connection hotel, Connection payments, int job) throws SQLException {
        execute(hotel, "BEGIN");
        execute(hotel, "INSERT INTO cost_bookings VALUES (?)", job);
        execute(hotel, "PREPARE TRANSACTION 'cost-booking-" + job + "'");
        execute(payments, "BEGIN");
        execute(payments, "INSERT INTO cost_payments VALUES (?)", job);
        execute(payments, "PREPARE TRANSACTION 'cost-payment-" + job + "'");
        execute(hotel, "INSERT INTO cost_decisions VALUES (?, 'commit')", job);
        execute(hotel, "COMMIT PREPARED 'cost-booking-" + job + "'");
        execute(payments, "COMMIT PREPARED 'cost-payment-" + job + "'");
    }

    /** Executes one statement, binding the job number when it has a parameter. */
    static void execute(Connection connection, String sql, int... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < parameters.length; index++) {
                statement.setInt(index + 1, parameters[index]);
            }
            statement.execute();
        }
    }

    /**
     * An interrupted run can leave prepared transactions that lock their tables and block DROP TABLE forever;
     * roll them back.
     */
    static void forgetOldRuns(Connection connection) throws SQLException {
        List<String> gids = new ArrayList<>();
        try (Statement select = connection.createStatement();
             ResultSet rows = select.executeQuery("SELECT gid FROM pg_prepared_xacts WHERE gid LIKE 'cost-%'")) {
            while (rows.next()) gids.add(rows.getString("gid"));
        }
        for (String gid : gids) execute(connection, "ROLLBACK PREPARED '" + gid + "'");
    }

    /** Median and 95th percentile (the time 190 of 200 jobs stayed under). */
    static double[] summary(List<Double> milliseconds) {
        List<Double> ordered = milliseconds.stream().sorted().toList();
        int middle = ordered.size() / 2;
        double median = (ordered.get(middle - 1) + ordered.get(middle)) / 2;
        return new double[] {median, ordered.get(ordered.size() * 95 / 100 - 1)};
    }

    static void run() throws SQLException {
        try (Connection hotel = connect("HOTEL_DB_PORT", "5432", "hotel");
             Connection payments = connect("HOTEL_PAYMENTS_PORT", "5434", "payments")) {
            forgetOldRuns(hotel);
            forgetOldRuns(payments);
            execute(hotel, "DROP TABLE IF EXISTS cost_bookings, cost_decisions");
            execute(hotel, "CREATE TABLE cost_bookings (id int PRIMARY KEY)");
            execute(hotel, "CREATE TABLE cost_decisions (id int PRIMARY KEY, decision text NOT NULL)");
            execute(payments, "DROP TABLE IF EXISTS cost_payments");
            execute(payments, "CREATE TABLE cost_payments (id int PRIMARY KEY)");

            Map<String, Way> ways = new LinkedHashMap<>();
            ways.put("one after the other", CommitCost::oneAfterTheOther);
            ways.put("two-phase commit", CommitCost::twoPhase);
            Map<String, List<Double>> timings = new LinkedHashMap<>();
            for (String name : ways.keySet()) timings.put(name, new ArrayList<>());

            int job = 0;
            for (int turn = 0; turn < WARM_UP + ROUNDS; turn++) {
                for (Map.Entry<String, Way> way : ways.entrySet()) {
                    job += 1;
                    long started = System.nanoTime();
                    way.getValue().run(hotel, payments, job);
                    if (turn >= WARM_UP) timings.get(way.getKey()).add((System.nanoTime() - started) / 1_000_000.0);
                }
            }
            execute(hotel, "DROP TABLE cost_bookings, cost_decisions");
            execute(payments, "DROP TABLE cost_payments");

            System.out.println("Booking and deposit, " + ROUNDS + " times each way, after " + WARM_UP + " to warm up:");
            Map<String, Double> medians = new LinkedHashMap<>();
            for (Map.Entry<String, List<Double>> timing : timings.entrySet()) {
                double[] medianAndSlow = summary(timing.getValue());
                medians.put(timing.getKey(), medianAndSlow[0]);
                /* Locale.ROOT: always a decimal point, regardless of system locale. */
                System.out.println(String.format(Locale.ROOT, "  %-20s median %.1f ms   95th percentile %.1f ms",
                    timing.getKey(), medianAndSlow[0], medianAndSlow[1]));
            }
            double extra = medians.get("two-phase commit") - medians.get("one after the other");
            System.out.println(String.format(Locale.ROOT, "Two-phase commit adds %.1f ms to the median booking.", extra));
        }
    }
}
