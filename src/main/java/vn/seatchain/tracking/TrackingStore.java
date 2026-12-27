package vn.seatchain.tracking;

import static vn.seatchain.tracking.Models.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class TrackingStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    public TrackingStore(JdbcTemplate jdbc, ObjectMapper json,
            org.springframework.transaction.PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.json = json;
        this.tx = new TransactionTemplate(manager);
    }

    private String encode(Object v) {
        try {
            return json.writeValueAsString(v);
        } catch (Exception e) {
            throw new IllegalStateException("Không thể lưu dữ liệu GPS.", e);
        }
    }

    private <T> T decode(String text, Class<T> type) {
        try {
            return json.readValue(text, type);
        } catch (Exception e) {
            throw new IllegalStateException("Không thể đọc dữ liệu GPS.", e);
        }
    }

    private <T> T one(String sql, Class<T> type, Object... args) {
        var rows = jdbc.query(sql, (rs, n) -> decode(rs.getString(1), type), args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public <T> T locked(String key, Supplier<T> action) {
        return tx.execute(status -> {
            jdbc.queryForObject("SELECT guard_id FROM tracking_guards WHERE guard_id=? FOR UPDATE", Integer.class,
                    Math.floorMod(key.hashCode(), 32));
            return action.get();
        });
    }

    public RoutePath route(long id) {
        return one("SELECT body FROM tracking_routes WHERE route_id=?", RoutePath.class, id);
    }

    public RoutePath saveRoute(long id, RoutePath path) {
        return locked("route-" + id, () -> {
            String body = encode(path);
            if (jdbc.update("UPDATE tracking_routes SET body=? WHERE route_id=?", body, id) == 0)
                jdbc.update("INSERT INTO tracking_routes(route_id,body) VALUES (?,?)", id, body);
            return path;
        });
    }

    private Session readSession(java.sql.ResultSet rs) throws java.sql.SQLException {
        Session s = decode(rs.getString("body"), Session.class);
        String route = rs.getString("route_body");
        if (route != null) {
            s.route = decode(route, RoutePath.class);
            s.routeStored = true;
        }
        return s;
    }

    private Session firstSession(String sql, Object... args) {
        var rows = jdbc.query(sql, (rs, n) -> readSession(rs), args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Session session(String id) {
        return firstSession("SELECT body,route_body FROM tracking_snapshots WHERE session_id=?", id);
    }

    public Session trip(long id) {
        return firstSession(
                "SELECT body,route_body FROM tracking_snapshots WHERE trip_id=? ORDER BY updated_at DESC,session_id DESC LIMIT 1",
                id);
    }

    public List<Session> live(long now) {
        return jdbc.query(
                "SELECT body,route_body FROM tracking_snapshots WHERE updated_at>? ORDER BY updated_at DESC LIMIT 200",
                (rs, n) -> readSession(rs), now - 86400000);
    }

    public List<Session> requestedSessions(Collection<String> sessionIds) {
        if (sessionIds.isEmpty())
            return List.of();
        String placeholders = String.join(",", Collections.nCopies(sessionIds.size(), "?"));
        return jdbc.query("SELECT body,route_body FROM tracking_snapshots WHERE session_id IN (" + placeholders + ")",
                (rs, n) -> readSession(rs), sessionIds.toArray());
    }

    public void save(Session s, long now) {
        var node = json.valueToTree(s);
        ((com.fasterxml.jackson.databind.node.ObjectNode) node).remove("route");
        String body = encode(node);
        if (jdbc.update("UPDATE tracking_snapshots SET body=?,updated_at=? WHERE session_id=?", body, now,
                s.sessionId) == 0)
            jdbc.update("INSERT INTO tracking_snapshots(session_id,trip_id,body,updated_at) VALUES (?,?,?,?)",
                    s.sessionId, s.tripId, body, now);
        if (s.route != null && !s.routeStored) {
            jdbc.update("UPDATE tracking_snapshots SET route_body=? WHERE session_id=? AND route_body IS NULL",
                    encode(s.route), s.sessionId);
            s.routeStored = true;
        }
    }

    public boolean point(String sessionId, Point p) {
        Long count = jdbc.queryForObject("SELECT count(*) FROM tracking_points WHERE session_id=? AND point_id=?",
                Long.class, sessionId, p.id());
        if (count != null && count > 0)
            return false;
        jdbc.update("INSERT INTO tracking_points(session_id,point_id,recorded_at,body) VALUES (?,?,?,?)", sessionId,
                p.id(), p.timestamp(), encode(p));
        return true;
    }

    public Set<String> points(String sessionId, List<Point> points) {
        Map<String, Point> unique = new LinkedHashMap<>();
        for (Point p : points)
            unique.putIfAbsent(p.id(), p);
        String placeholders = String.join(",", Collections.nCopies(unique.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(sessionId);
        args.addAll(unique.keySet());
        Set<String> existing = new HashSet<>(jdbc.queryForList(
                "SELECT point_id FROM tracking_points WHERE session_id=? AND point_id IN (" + placeholders + ")",
                String.class, args.toArray()));
        List<Object[]> rows = new ArrayList<>();
        Set<String> fresh = new HashSet<>();
        for (Point p : unique.values())
            if (!existing.contains(p.id())) {
                rows.add(new Object[] { sessionId, p.id(), p.timestamp(), encode(p) });
                fresh.add(p.id());
            }
        if (!rows.isEmpty())
            jdbc.batchUpdate("INSERT INTO tracking_points(session_id,point_id,recorded_at,body) VALUES (?,?,?,?)",
                    rows);
        return fresh;
    }

    public void metrics(Session s, List<Point> points, double delta, long now) {
        if (points.isEmpty())
            return;
        long first = points.stream().mapToLong(Point::timestamp).min().orElseThrow(),
                last = points.stream().mapToLong(Point::timestamp).max().orElseThrow();
        int changed = jdbc.update(
                """
                    UPDATE tracking_trip_metrics
                    SET distance_meters=distance_meters+?, sample_count=sample_count+?,
                        first_recorded_at=LEAST(first_recorded_at,?), last_recorded_at=GREATEST(last_recorded_at,?),
                        gap_detected=(gap_detected OR ? OR ?>last_recorded_at+90000), updated_at=?
                    WHERE trip_id=?
                    """,
                Math.max(0, delta), points.size(), first, last, s.gapDetected, first, now, s.tripId);
        if (changed == 0)
            jdbc.update(
                    """
                        INSERT INTO tracking_trip_metrics(trip_id, route_id, route_name, vehicle, first_recorded_at, last_recorded_at, distance_meters, sample_count, gap_detected, updated_at)
                        VALUES (?,?,?,?,?,?,?,?,?,?)
                        """,
                    s.tripId, s.routeId, s.routeName, s.vehicle, first, last, Math.max(0, delta), points.size(),
                    s.gapDetected, now);
    }

    private Metrics readMetrics(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Metrics(rs.getLong("trip_id"), rs.getLong("route_id"), rs.getString("route_name"),
                rs.getString("vehicle"), java.time.Instant.ofEpochMilli(rs.getLong("first_recorded_at")).toString(),
                java.time.Instant.ofEpochMilli(rs.getLong("last_recorded_at")).toString(),
                Math.round(rs.getDouble("distance_meters")), rs.getLong("sample_count"), rs.getBoolean("gap_detected"));
    }

    public Journeys journeys(long from, long to, int page) {
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM tracking_trip_metrics WHERE first_recorded_at>=? AND first_recorded_at<?",
                Long.class, from, to);
        var items = jdbc.query(
                """
                    SELECT *
                    FROM tracking_trip_metrics
                    WHERE first_recorded_at>=? AND first_recorded_at<?
                    ORDER BY first_recorded_at DESC, trip_id DESC
                    LIMIT 10 OFFSET ?
                    """,
                (rs, n) -> readMetrics(rs), from, to, page * 10);
        return new Journeys(items, page, (int) Math.ceil((count == null ? 0 : count) / 10.0),
                count == null ? 0 : count);
    }

    public List<Metrics> metricsForTrips(Collection<Long> tripIds) {
        if (tripIds.isEmpty())
            return List.of();
        String placeholders = String.join(",", Collections.nCopies(tripIds.size(), "?"));
        return jdbc.query("SELECT * FROM tracking_trip_metrics WHERE trip_id IN (" + placeholders + ")",
                (rs, n) -> readMetrics(rs), tripIds.toArray());
    }

    public History history(long tripId) {
        var metrics = jdbc.query("SELECT * FROM tracking_trip_metrics WHERE trip_id=?", (rs, n) -> readMetrics(rs),
                tripId);
        if (metrics.isEmpty())
            return new History(null, List.of(), List.of(), false, List.of(), List.of(), List.of());
        String sql = """
            SELECT body, session_id, broken
            FROM (
              SELECT p.body, p.session_id,
                     ROW_NUMBER() OVER (ORDER BY p.recorded_at, p.session_id, p.point_id) rn,
                     COUNT(*) OVER () total,
                     CASE WHEN p.recorded_at - LAG(p.recorded_at)
                         OVER (ORDER BY p.recorded_at, p.session_id, p.point_id) > 90000
                         THEN 1 ELSE 0 END broken,
                     CASE WHEN LEAD(p.recorded_at)
                         OVER (ORDER BY p.recorded_at, p.session_id, p.point_id) - p.recorded_at > 90000
                         THEN 1 ELSE 0 END before_gap
              FROM tracking_points p
              JOIN tracking_snapshots s ON s.session_id = p.session_id
              WHERE s.trip_id = ?
            ) q
            WHERE MOD(rn - 1, GREATEST(1, CEIL(total / 1000.0))) = 0
              OR rn = total OR broken = 1 OR before_gap = 1
            ORDER BY rn LIMIT 2000
            """;
        record Trace(Point point, String sessionId, boolean broken) {
        }
        var trace = jdbc.query(sql, (rs, n) -> new Trace(decode(rs.getString("body"), Point.class),
                rs.getString("session_id"), rs.getBoolean("broken")), tripId);
        List<List<List<Double>>> segments = new ArrayList<>();
        List<TraceEndpoint> endpoints = new ArrayList<>();
        List<List<Long>> sampleTimes = new ArrayList<>();
        List<Long> times = new ArrayList<>();
        List<List<Double>> segment = new ArrayList<>();
        String previous = null;
        Point first = null, last = null;
        for (var row : trace) {
            if (row.broken() || previous != null && !previous.equals(row.sessionId())) {
                appendSegment(segments, endpoints, sampleTimes, segment, times, first, last);
                segment = new ArrayList<>();
                times = new ArrayList<>();
                first = null;
                last = null;
            }
            previous = row.sessionId();
            if (row.point().accuracy() <= 100) {
                if (first == null)
                    first = row.point();
                last = row.point();
                segment.add(List.of(last.latitude(), last.longitude()));
                times.add(last.timestamp());
            }
        }
        appendSegment(segments, endpoints, sampleTimes, segment, times, first, last);
        Session s = trip(tripId);
        return new History(metrics.get(0), segments, s == null || s.route == null ? List.of() : s.route.points(),
                !segments.isEmpty(), endpoints, Geometry.mapStops(s), sampleTimes);
    }

    private void appendSegment(List<List<List<Double>>> segments, List<TraceEndpoint> endpoints,
            List<List<Long>> sampleTimes, List<List<Double>> segment, List<Long> times, Point first, Point last) {
        if (segment.isEmpty())
            return;
        int index = segments.size();
        segments.add(segment);
        sampleTimes.add(times);
        endpoints.add(new TraceEndpoint(index, true, java.time.Instant.ofEpochMilli(first.timestamp()).toString()));
        if (segment.size() > 1)
            endpoints.add(new TraceEndpoint(index, false, java.time.Instant.ofEpochMilli(last.timestamp()).toString()));
    }

    public void prune(int days) {
        long cutoff = System.currentTimeMillis() - days * 86400000L;
        tx.executeWithoutResult(s -> {
            jdbc.update("DELETE FROM tracking_points WHERE recorded_at<?", cutoff);
            jdbc.update("DELETE FROM tracking_snapshots WHERE updated_at<?", cutoff);
        });
    }
}
