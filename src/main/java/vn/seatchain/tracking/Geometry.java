package vn.seatchain.tracking;

import static vn.seatchain.tracking.Models.*;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class Geometry {
  private static final double R = 6371000;

  private Geometry() {
  }

  private static ResponseStatusException bad(String message) {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
  }

  private static boolean finite(Double d) {
    return d != null && Double.isFinite(d);
  }

  public static double distance(List<Double> a, List<Double> b) {
    double x = Math.toRadians(b.get(0) - a.get(0)), y = Math.toRadians(b.get(1) - a.get(1));
    return 2 * R * Math.asin(Math.min(1, Math.sqrt(Math.pow(Math.sin(x / 2), 2)
        + Math.cos(Math.toRadians(a.get(0))) * Math.cos(Math.toRadians(b.get(0))) * Math.pow(Math.sin(y / 2), 2))));
  }

  public static RoutePath validate(RoutePath input) {
    if (input == null || input.points() == null || input.points().size() < 2 || input.points().size() > 10000)
      throw bad("Đường đi cần từ 2 đến 10.000 tọa độ.");
    for (var p : input.points())
      if (p == null || p.size() != 2 || !finite(p.get(0)) || !finite(p.get(1)) || Math.abs(p.get(0)) > 90
          || Math.abs(p.get(1)) > 180)
        throw bad("Tọa độ không hợp lệ.");
    double length = 0;
    for (int i = 1; i < input.points().size(); i++) {
      double d = distance(input.points().get(i - 1), input.points().get(i));
      if (d > 10000)
        throw bad("Các điểm đường đi cách nhau quá 10 km.");
      length += d;
    }
    if (length < 10 || length > 500000)
      throw bad("Độ dài tuyến phải từ 10 m đến 500 km.");
    if (input.stops() == null || input.stops().size() < 2 || input.stops().size() > 100)
      throw bad("Cần ít nhất hai điểm dừng.");
    int last = -1;
    Set<Long> ids = new HashSet<>();
    for (var s : input.stops()) {
      if (s == null || s.stopId() == null || s.stopId() < 1 || s.stopId() > 9007199254740991L || !ids.add(s.stopId())
          || s.pointIndex() == null || s.pointIndex() <= last || s.pointIndex() >= input.points().size())
        throw bad("Điểm dừng hoặc thứ tự không hợp lệ.");
      last = s.pointIndex();
    }
    if (input.stops().get(0).pointIndex() != 0 || last != input.points().size() - 1)
      throw bad("Điểm đầu và cuối phải khớp đường đi.");
    double speed = input.defaultSpeedKph() == null ? 25 : input.defaultSpeedKph();
    if (!Double.isFinite(speed) || speed < 5 || speed > 80)
      throw bad("Vận tốc dự phòng phải từ 5 đến 80 km/h.");
    return new RoutePath(input.points(), input.stops(), speed);
  }

  public static double[] lengths(RoutePath route) {
    double[] out = new double[route.points().size()];
    for (int i = 1; i < out.length; i++)
      out[i] = out[i - 1] + distance(route.points().get(i - 1), route.points().get(i));
    return out;
  }

  private static final double INITIAL_MATCH_METERS = 35, LEAVE_METERS = 45, REJOIN_METERS = 25, HOLD_METERS = 70;

  public record Match(double progress, double off, double score, double latitude, double longitude) {
  }

  private record RouteMatches(Match progress, Match nearest) {
  }

  public static Match match(RoutePath route, List<Double> point, Double previous) {
    return match(route, point, previous, Double.POSITIVE_INFINITY);
  }

  public static Match match(RoutePath route, List<Double> point, Double previous, double maxAdvance) {
    return scan(route, point, previous, maxAdvance).progress();
  }

  private static RouteMatches scan(RoutePath route, List<Double> point, Double previous, double maxAdvance) {
    double[] lens = lengths(route);
    Match best = null, nearest = null;
    double cos = Math.max(.001, Math.cos(Math.toRadians(point.get(0))));
    for (int i = 1; i < route.points().size(); i++) {
      var a = route.points().get(i - 1);
      var b = route.points().get(i);
      double ax = Math.toRadians(a.get(1) - point.get(1)) * cos * R, ay = Math.toRadians(a.get(0) - point.get(0)) * R,
          bx = Math.toRadians(b.get(1) - point.get(1)) * cos * R, by = Math.toRadians(b.get(0) - point.get(0)) * R;
      double dx = bx - ax, dy = by - ay, den = dx * dx + dy * dy,
          t = den > 0 ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / den)) : 0;
      double off = Math.hypot(ax + t * dx, ay + t * dy), progress = lens[i - 1] + t * (lens[i] - lens[i - 1]);
      double score = off + (previous == null ? 0 : Math.max(0, progress - previous - 2000) * .2);
      double lat = a.get(0) + t * (b.get(0) - a.get(0)), lon = a.get(1) + t * (b.get(1) - a.get(1));
      if (nearest == null || off < nearest.off())
        nearest = new Match(progress, off, score, lat, lon);
      if (previous != null && (progress < previous - 100 || progress > previous + maxAdvance))
        continue;
      if (best == null || score < best.score())
        best = new Match(progress, off, score, lat, lon);
    }
    return new RouteMatches(best != null && best.off() <= 150 ? best : null, nearest);
  }

  private static DisplayFix snapped(Match nearest) {
    return new DisplayFix(nearest.latitude(), nearest.longitude(), true);
  }

  private static DisplayFix raw(Point p) {
    return new DisplayFix(p.latitude(), p.longitude(), false);
  }

  private static void updateDisplay(Session s, Point p, Match nearest, boolean gap) {
    if (nearest == null || s.display == null || gap) {
      s.outsideSamples = 0;
      s.insideSamples = 0;
      s.display = nearest != null && nearest.off() <= INITIAL_MATCH_METERS ? snapped(nearest) : raw(p);
      return;
    }
    if (s.display.matchedToRoute()) {
      s.outsideSamples = nearest.off() > LEAVE_METERS ? s.outsideSamples + 1 : 0;
      if (s.outsideSamples >= 2) {
        s.display = raw(p);
        s.outsideSamples = 0;
      } else if (nearest.off() <= HOLD_METERS)
        s.display = snapped(nearest);
    } else {
      s.insideSamples = nearest.off() <= REJOIN_METERS ? s.insideSamples + 1 : 0;
      if (s.insideSamples >= 2) {
        s.display = snapped(nearest);
        s.insideSamples = 0;
      } else
        s.display = raw(p);
    }
  }

  private static void updateHeading(Session s, Point p, boolean gap) {
    DisplayFix display = s.display;
    HeadingAnchor anchor = s.headingAnchor;
    HeadingAnchor next = new HeadingAnchor(display.latitude(), display.longitude(), p.accuracy(), p.timestamp());
    if (gap)
      s.headingDegrees = null;
    if (anchor == null || gap || p.timestamp() - anchor.timestamp() > 90000 || anchor.accuracy() > 50) {
      s.headingAnchor = next;
      return;
    }
    if (p.accuracy() > 50)
      return;
    double minimum = Math.max(12, Math.min(30, (anchor.accuracy() + p.accuracy()) / 2));
    double moved = distance(List.of(anchor.latitude(), anchor.longitude()), List.of(next.latitude(), next.longitude()));
    if (moved < minimum)
      return;
    double lat1 = Math.toRadians(anchor.latitude()), lat2 = Math.toRadians(next.latitude()),
        lon = Math.toRadians(next.longitude() - anchor.longitude());
    double y = Math.sin(lon) * Math.cos(lat2),
        x = Math.cos(lat1) * Math.sin(lat2) - Math.sin(lat1) * Math.cos(lat2) * Math.cos(lon);
    s.headingDegrees = (double) (Math.round(Math.toDegrees(Math.atan2(y, x)) + 360) % 360);
    s.headingAnchor = next;
  }

  public static boolean apply(Session s, Point p) {
    Latest prev = s.latest;
    if (prev != null && p.timestamp() <= prev.timestamp())
      return false;
    if (prev != null && distance(List.of(p.latitude(), p.longitude()),
        List.of(prev.latitude(), prev.longitude())) > Math.max(250, (p.timestamp() - prev.timestamp()) / 1000.0 * 45))
      return false;
    if (s.lastProgress == null && prev != null && prev.progress() != null) {
      s.lastProgress = prev.progress();
      s.lastMatchedAt = prev.timestamp();
    }
    double advance = s.lastMatchedAt == null ? Double.POSITIVE_INFINITY
        : Math.max(250, (p.timestamp() - s.lastMatchedAt) / 1000.0 * 45);
    RouteMatches matches = s.route == null ? new RouteMatches(null, null)
        : scan(s.route, List.of(p.latitude(), p.longitude()), s.lastProgress, advance);
    Match m = matches.progress();
    Double progress = m == null ? null : Math.max(s.lastProgress == null ? 0 : s.lastProgress, m.progress());
    boolean gap = prev != null && p.timestamp() - prev.timestamp() > 90000;
    if (gap) {
      s.gapDetected = true;
      s.samples.clear();
    }
    if (m != null) {
      if (s.lastProgress == null && m.progress() > 200)
        s.gapDetected = true;
      if (s.lastProgress != null)
        s.distanceMeters += Math.max(0, progress - s.lastProgress);
      s.lastProgress = progress;
      s.lastMatchedAt = p.timestamp();
    }
    s.samples.removeIf(v -> p.timestamp() - v.timestamp() > 120000);
    if (progress != null)
      s.samples.add(new Sample(p.timestamp(), progress));
    s.latest = new Latest(p.latitude(), p.longitude(), p.accuracy(), p.timestamp(), progress,
        s.route != null && m == null);
    updateDisplay(s, p, matches.nearest(), gap);
    updateHeading(s, p, gap);
    return true;
  }

  public static List<MapStop> mapStops(Session s) {
    if (s == null || s.route == null)
      return List.of();
    return s.route.stops().stream().map(stop -> new MapStop(
        s.stops.stream().filter(v -> v.stopId().equals(stop.stopId())).map(Stop::name).findFirst()
            .orElse(stop.stopId().toString()),
        stop.pointIndex(), stop.stopId())).toList();
  }

  public static View view(Session s, long now, boolean geometry) {
    return view(s, now, geometry, s.inTransit, s.currentStopPosition);
  }

  public static View view(Session s, long now, boolean geometry, boolean inTransit, int currentStopPosition) {
    Latest p = s.latest;
    boolean stale = p == null || now - p.timestamp() > 90000;
    List<Eta> etas = new ArrayList<>();
    Double speedKph = null;
    if (s.route != null && p != null && !stale && !p.offRoute() && p.progress() != null) {
      Sample first = s.samples.stream().filter(v -> p.timestamp() - v.timestamp() <= 120000).findFirst().orElse(null);
      double measured = first != null && p.timestamp() > first.timestamp()
          ? (p.progress() - first.progress()) / ((p.timestamp() - first.timestamp()) / 1000.0)
          : 0;
      boolean enough = first != null && p.timestamp() - first.timestamp() >= 5000;
      boolean recent = enough && measured >= 1 && measured <= 35;
      double speed = recent ? measured : s.route.defaultSpeedKph() / 3.6;
      speedKph = enough && measured >= 0 && measured <= 35 ? Math.round(measured * 36) / 10.0 : null;
      double[] lens = lengths(s.route);
      for (int i = 0; inTransit && i < s.route.stops().size(); i++) {
        var stop = s.route.stops().get(i);
        double remaining = lens[stop.pointIndex()] - p.progress();
        if (i <= currentStopPosition || remaining < -50)
          continue;
        double seconds = Math.max(0, remaining) / speed;
        String name = s.stops.stream().filter(v -> v.stopId().equals(stop.stopId())).map(Stop::name).findFirst()
            .orElse(stop.stopId().toString());
        etas.add(new Eta(stop.stopId(), name, Math.round(Math.max(0, remaining)), Math.round(seconds),
            Instant.ofEpochMilli(now + Math.round(seconds * 1000)).toString(),
            recent ? "RECENT_SPEED" : "CONFIGURED_SPEED"));
      }
    }
    return new View(s.sessionId, s.tripId, s.routeId, s.routeName, s.vehicle,
        p == null ? null
            : new Position(p.latitude(), p.longitude(), p.accuracy(), Instant.ofEpochMilli(p.timestamp()).toString(),
                s.headingDegrees, s.display),
        stale, p != null && p.offRoute(), Math.round(s.distanceMeters), speedKph, etas,
        geometry && s.route != null ? s.route.points() : List.of(), s.route != null, s.gapDetected,
        Instant.ofEpochMilli(now).toString(), currentStopPosition, inTransit, geometry ? mapStops(s) : List.of());
  }
}
