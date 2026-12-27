package db.migration;

import org.flywaydb.core.api.migration.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/**
 * Adopt telemetry collected before durable per-trip metrics were introduced.
 */
public class V4__Backfill_gps_metrics extends BaseJavaMigration {
    private static class Metric {
        long id, route, first = Long.MAX_VALUE, last, count;
        double distance;
        boolean gap;
        String name, vehicle;
    }

    @Override
    public void migrate(Context context) throws Exception {
        var connection = context.getConnection();
        var json = new ObjectMapper();
        Map<Long, Metric> rows = new HashMap<>();
        try (var statement = connection.prepareStatement(
                """
                    SELECT s.trip_id, s.body, p.first_at, p.last_at, p.samples
                    FROM tracking_snapshots s
                    JOIN (SELECT session_id, MIN(recorded_at) first_at, MAX(recorded_at) last_at, COUNT(*) samples
                    FROM tracking_points
                    GROUP BY session_id) p ON p.session_id=s.session_id
                    """);
                var rs = statement.executeQuery()) {
            while (rs.next()) {
                long id = rs.getLong("trip_id");
                Metric m = rows.computeIfAbsent(id, k -> new Metric());
                var body = json.readTree(rs.getString("body"));
                m.id = id;
                m.route = body.path("routeId").asLong();
                m.name = body.path("routeName").asText("");
                m.vehicle = body.path("vehicle").asText("");
                m.first = Math.min(m.first, rs.getLong("first_at"));
                m.last = Math.max(m.last, rs.getLong("last_at"));
                m.count += rs.getLong("samples");
                m.distance += Math.max(0, body.path("distanceMeters").asDouble());
                m.gap |= body.path("gapDetected").asBoolean();
            }
        }
        try (var exists = connection.prepareStatement("SELECT count(*) FROM tracking_trip_metrics WHERE trip_id=?");
                var insert = connection.prepareStatement(
                        """
                            INSERT INTO tracking_trip_metrics(trip_id, route_id, route_name, vehicle, first_recorded_at, last_recorded_at, distance_meters, sample_count, gap_detected, updated_at)
                            VALUES (?,?,?,?,?,?,?,?,?,?)
                            """)) {
            for (Metric m : rows.values()) {
                exists.setLong(1, m.id);
                try (var rs = exists.executeQuery()) {
                    rs.next();
                    if (rs.getLong(1) > 0)
                        continue;
                }
                insert.setLong(1, m.id);
                insert.setLong(2, m.route);
                insert.setString(3, m.name);
                insert.setString(4, m.vehicle);
                insert.setLong(5, m.first);
                insert.setLong(6, m.last);
                insert.setDouble(7, m.distance);
                insert.setLong(8, m.count);
                insert.setBoolean(9, m.gap);
                insert.setLong(10, System.currentTimeMillis());
                insert.executeUpdate();
            }
        }
    }
}
