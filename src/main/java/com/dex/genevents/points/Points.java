package com.dex.genevents.points;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Weekly Top points of clans per payout period ({@code genevents.db}). Kept in memory, written in the background.
 * Period = which payout the week belongs to (weeks 1-2 = 1, 3-4 = 2...).
 */
public final class Points {

    public record Entry(UUID clan, long points) {
    }

    private final Logger log;
    private Connection connection;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "GenEvents-DB");
        t.setDaemon(true);
        return t;
    });
    /** period -> clan -> points */
    private final Map<Integer, Map<UUID, Long>> points = new HashMap<>();
    private final Map<String, String> kv = new HashMap<>();

    public Points(Logger log) {
        this.log = log;
    }

    /** In-memory only (tests). */
    public static Points memory() {
        return new Points(Logger.getLogger("Points"));
    }

    public void open(File file) throws Exception {
        file.getParentFile().mkdirs();
        Class.forName("org.sqlite.JDBC");
        connection = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
        try (Statement st = connection.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS points (period INTEGER NOT NULL, clan TEXT NOT NULL, "
                    + "points INTEGER NOT NULL, PRIMARY KEY (period, clan))");
            st.execute("CREATE TABLE IF NOT EXISTS log (at INTEGER NOT NULL, period INTEGER NOT NULL, clan TEXT NOT NULL, "
                    + "amount INTEGER NOT NULL, reason TEXT NOT NULL)");
            st.execute("CREATE TABLE IF NOT EXISTS kv (k TEXT PRIMARY KEY, v TEXT NOT NULL)");
            try (ResultSet rs = st.executeQuery("SELECT period, clan, points FROM points")) {
                while (rs.next()) {
                    points.computeIfAbsent(rs.getInt(1), k -> new HashMap<>()).put(UUID.fromString(rs.getString(2)), rs.getLong(3));
                }
            }
            try (ResultSet rs = st.executeQuery("SELECT k, v FROM kv")) {
                while (rs.next()) kv.put(rs.getString(1), rs.getString(2));
            }
        }
    }

    public void close() {
        executor.shutdown();
        try {
            executor.awaitTermination(20, TimeUnit.SECONDS);
            if (connection != null) connection.close();
        } catch (InterruptedException | SQLException ignored) {
            // closing anyway
        }
    }

    private void write(String what, SqlWork w) {
        if (connection == null) return;
        executor.execute(() -> {
            try {
                w.run(connection);
            } catch (SQLException ex) {
                log.severe("Points write failed (" + what + "): " + ex.getMessage());
            }
        });
    }

    @FunctionalInterface
    private interface SqlWork {
        void run(Connection c) throws SQLException;
    }

    /** Adds (or removes with a negative amount) points in a period; returns the new total. */
    public long add(int period, UUID clan, long amount, String reason) {
        long now = points.computeIfAbsent(period, k -> new HashMap<>()).merge(clan, amount, Long::sum);
        write("points", c -> {
            try (PreparedStatement ps = c.prepareStatement("INSERT OR REPLACE INTO points VALUES (?, ?, ?)")) {
                ps.setInt(1, period);
                ps.setString(2, clan.toString());
                ps.setLong(3, now);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO log VALUES (?, ?, ?, ?, ?)")) {
                ps.setLong(1, System.currentTimeMillis());
                ps.setInt(2, period);
                ps.setString(3, clan.toString());
                ps.setLong(4, amount);
                ps.setString(5, reason == null ? "" : reason);
                ps.executeUpdate();
            }
        });
        return now;
    }

    public long of(int period, UUID clan) {
        Map<UUID, Long> m = points.get(period);
        return m == null ? 0 : m.getOrDefault(clan, 0L);
    }

    /**
     * Tổng điểm mùa (owner 24/11/2026, no separate Danh Vọng): every clan's points of every period of the season,
     * the running one included. The last payout ranks this total.
     */
    public Map<UUID, Long> seasonTotals() {
        Map<UUID, Long> out = new HashMap<>();
        for (Map.Entry<Integer, Map<UUID, Long>> e : points.entrySet()) {
            for (Map.Entry<UUID, Long> c : e.getValue().entrySet()) out.merge(c.getKey(), c.getValue(), Long::sum);
        }
        return out;
    }

    /** Sum of every period up to {@code lastPeriod}. */
    public long total(UUID clan, int lastPeriod) {
        long sum = 0;
        for (Map.Entry<Integer, Map<UUID, Long>> e : points.entrySet()) {
            if (e.getKey() <= lastPeriod) sum += e.getValue().getOrDefault(clan, 0L);
        }
        return sum;
    }

    /** Ranking of a period, or of every period up to it when {@code cumulative}. */
    public List<Entry> top(int period, boolean cumulative, int limit) {
        return top(period, cumulative, limit, c -> true);
    }

    /** {@code keep}: clans that still exist (owner 01/12/2026: points of deleted clans took the top 3 as "?"). */
    public List<Entry> top(int period, boolean cumulative, int limit, java.util.function.Predicate<UUID> keep) {
        Map<UUID, Long> sum = new LinkedHashMap<>();
        for (Map.Entry<Integer, Map<UUID, Long>> e : points.entrySet()) {
            if (cumulative ? e.getKey() > period : e.getKey() != period) continue;
            for (Map.Entry<UUID, Long> c : e.getValue().entrySet()) sum.merge(c.getKey(), c.getValue(), Long::sum);
        }
        List<Entry> out = new ArrayList<>();
        for (Map.Entry<UUID, Long> e : sum.entrySet()) {
            if (e.getValue() > 0 && keep.test(e.getKey())) out.add(new Entry(e.getKey(), e.getValue()));
        }
        out.sort((a, b) -> Long.compare(b.points(), a.points()));
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }

    /** A clan was disbanded: its points go. */
    public void forget(UUID clan) {
        for (Map<UUID, Long> m : points.values()) m.remove(clan);
        write("forget", c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM points WHERE clan = ?")) {
                ps.setString(1, clan.toString());
                ps.executeUpdate();
            }
        });
    }

    public void wipe() {
        points.clear();
        kv.clear();
        write("wipe", c -> {
            try (Statement st = c.createStatement()) {
                st.executeUpdate("DELETE FROM points");
                st.executeUpdate("DELETE FROM log");
                st.executeUpdate("DELETE FROM kv");
            }
        });
    }

    public String kv(String k) {
        return kv.get(k);
    }

    public void kv(String k, String v) {
        kv.put(k, v);
        write("kv", c -> {
            try (PreparedStatement ps = c.prepareStatement("INSERT OR REPLACE INTO kv VALUES (?, ?)")) {
                ps.setString(1, k);
                ps.setString(2, v);
                ps.executeUpdate();
            }
        });
    }
}
