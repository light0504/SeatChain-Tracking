package vn.seatchain.tracking;

import static vn.seatchain.tracking.Models.*;
import java.util.*;
import java.security.*;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Service
public class TrackingService {
    private final TrackingStore store;
    private final CapstoneClient capstone;

    private record Quota(long start, int count, SessionCache cache) {
    }

    private static final class SessionCache {
        private Snapshot snapshot;
        private long validUntil;
    }

    private static final long RECHECK_MS = 30_000;

    private Snapshot inspect(String token, SessionCache cache) {
        synchronized (cache) {
            long now = System.currentTimeMillis();
            if (cache.snapshot != null && now < cache.validUntil) return cache.snapshot;
            cache.snapshot = null;
            Snapshot current = capstone.inspect(token);
            if (current.refreshOnChange() && Boolean.TRUE.equals(current.active()) && current.acceptUntil() == null) {
                cache.validUntil = Math.min(now + RECHECK_MS,
                        java.time.Instant.parse(current.expiresAt()).toEpochMilli());
                cache.snapshot = current;
            }
            return current;
        }
    }

    public void invalidateTrip(long tripId) {
        List<SessionCache> caches;
        synchronized (this) {
            caches = quotas.values().stream().map(Quota::cache).toList();
        }
        for (SessionCache cache : caches) {
            synchronized (cache) {
                if (cache.snapshot != null && cache.snapshot.tripId() == tripId) {
                    cache.snapshot = null;
                }
            }
        }
    }

    private final Map<String, Quota> quotas = new HashMap<>();

    public TrackingService(TrackingStore store, CapstoneClient capstone) {
        this.store = store;
        this.capstone = capstone;
    }

    private synchronized SessionCache limit(String token, long now) {
        String key;
        try {
            key = HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        quotas.entrySet().removeIf(e -> now - e.getValue().start() > 60000);
        Quota q = quotas.getOrDefault(key, new Quota(now, 0, new SessionCache()));
        if (q.count() >= 30 || quotas.size() >= 10000 && !quotas.containsKey(key))
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Gửi vị trí quá nhanh. Vui lòng thử lại.");
        quotas.put(key, new Quota(q.start(), q.count() + 1, q.cache()));
        return q.cache();
    }

    private static boolean finite(Double v) {
        return v != null && Double.isFinite(v);
    }

    public Accepted ingest(String token, Batch batch) {
        if (token == null || token.isBlank() || token.length() > 100)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Phiên GPS không hợp lệ.");
        long now = System.currentTimeMillis();
        Snapshot snapshot = inspect(token, limit(token, now));
        if (batch == null || batch.points() == null || batch.points().isEmpty() || batch.points().size() > 100)
            throw bad("Mỗi lần gửi từ 1 đến 100 vị trí.");
        for (Point p : batch.points())
            if (p == null || p.id() == null || !p.id().matches("[a-zA-Z0-9-]{8,64}") || !finite(p.latitude())
                    || Math.abs(p.latitude()) > 90 || !finite(p.longitude()) || Math.abs(p.longitude()) > 180
                    || p.timestamp() == null || p.timestamp() > now + 30000 || p.timestamp() < now - 86400000
                    || !finite(p.accuracy()) || p.accuracy() < 0 || p.accuracy() > 10000)
                throw bad("Vị trí hoặc thời gian không hợp lệ.");
        return store.locked("trip-" + snapshot.tripId(), () -> {
            Session saved = store.session(snapshot.sessionId());
            Session s = saved == null ? new Session() : saved;
            s.update(snapshot);
            if (s.route == null) {
                RoutePath route = store.route(s.routeId);
                if (route != null && route.stops().stream().map(RouteStop::stopId).toList()
                        .equals(s.stops.stream().map(Stop::stopId).toList()))
                    s.route = route;
            }
            long cutoff = snapshot.acceptUntil() == null ? Long.MAX_VALUE
                    : java.time.Instant.parse(snapshot.acceptUntil()).toEpochMilli();
            var ordered = batch.points().stream().filter(p -> p.timestamp() <= cutoff)
                    .sorted(Comparator.comparingLong(Point::timestamp)).toList();
            Set<String> fresh = ordered.isEmpty() ? new HashSet<>() : store.points(s.sessionId, ordered);
            Map<String, Point> newPoints = new LinkedHashMap<>();
            for (Point p : ordered)
                if (fresh.contains(p.id()))
                    newPoints.putIfAbsent(p.id(), p);
            double before = s.distanceMeters;
            List<String> ack = batch.points().stream().map(Point::id).toList();
            for (Point p : ordered)
                if (fresh.remove(p.id()) && p.accuracy() <= 100)
                    Geometry.apply(s, p);
            store.save(s, now);
            store.metrics(s, new ArrayList<>(newPoints.values()), s.distanceMeters - before, now);
            return new Accepted(ack, Geometry.view(s, now, false), s.expiresAt,
                    !Boolean.FALSE.equals(snapshot.active()));
        });
    }

    public RoutePath route(long id) {
        return store.route(id);
    }

    public RoutePath saveRoute(long id, RoutePath route) {
        return store.saveRoute(id, Geometry.validate(route));
    }

    public View trip(long id, boolean path) {
        Session s = store.trip(id);
        return s == null ? null : Geometry.view(s, System.currentTimeMillis(), path);
    }

    public List<View> live() {
        long now = System.currentTimeMillis();
        return store.live(now).stream().map(s -> Geometry.view(s, now, false)).toList();
    }

    public View trip(long id, boolean path, Boolean inTransit, Integer currentStopPosition) {
        if ((inTransit == null) != (currentStopPosition == null))
            throw bad("Thiếu trạng thái vận hành chuyến.");
        if (inTransit == null)
            return trip(id, path);
        validatePosition(currentStopPosition);
        Session s = store.trip(id);
        return s == null ? null : Geometry.view(s, System.currentTimeMillis(), path, inTransit, currentStopPosition);
    }

    public List<View> live(List<TripState> states) {
        if (states == null || states.size() > 1000)
            throw bad("Danh sách chuyến không hợp lệ.");
        Map<Long, TripState> selected = new HashMap<>();
        for (TripState state : states) {
            if (state == null || state.tripId() == null || state.tripId() < 1 || state.sessionId() == null
                    || state.sessionId().isBlank() || state.sessionId().length() > 64
                    || selected.putIfAbsent(state.tripId(), state) != null)
                throw bad("Trạng thái chuyến không hợp lệ.");
            validatePosition(state.currentStopPosition());
        }
        if (selected.isEmpty())
            return List.of();
        long now = System.currentTimeMillis();
        List<View> result = new ArrayList<>();
        for (Session s : store.requestedSessions(
                selected.values().stream().map(TripState::sessionId).collect(java.util.stream.Collectors.toSet()))) {
            TripState state = selected.get(s.tripId);
            if (state != null && state.sessionId().equals(s.sessionId))
                result.add(Geometry.view(s, now, false, state.inTransit(), state.currentStopPosition()));
        }
        return result;
    }

    private void validatePosition(int position) {
        if (position < -1 || position >= 100)
            throw bad("Điểm dừng hiện tại không hợp lệ.");
    }

    public Journeys journeys(java.time.LocalDate from, java.time.LocalDate to, int page) {
        if (to.isBefore(from) || java.time.temporal.ChronoUnit.DAYS.between(from, to) > 31 || page < 0 || page > 100000)
            throw bad("Khoảng ngày hoặc trang không hợp lệ.");
        var zone = java.time.ZoneId.of("Asia/Ho_Chi_Minh");
        return store.journeys(from.atStartOfDay(zone).toInstant().toEpochMilli(),
                to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), page);
    }

    public List<Metrics> metricsForTrips(List<Long> ids) {
        if (ids == null || ids.size() > 100 || ids.stream().anyMatch(id -> id == null || id < 1))
            throw bad("Danh sách chuyến không hợp lệ.");
        return store.metricsForTrips(new LinkedHashSet<>(ids));
    }

    public History history(long id) {
        return store.history(id);
    }

    private ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }
}
