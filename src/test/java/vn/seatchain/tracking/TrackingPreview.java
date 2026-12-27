package vn.seatchain.tracking;

import static vn.seatchain.tracking.Models.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Generates a local-only preview from synthetic fixes using the actual tracking
 * calculation.
 */
public final class TrackingPreview {
  private record StopTiming(Long stopId, String name, int position, String arrivalAt, String departureAt,
      String startAt, String completedAt, Long dwellSeconds) {
  }

  private record BusStops(Long tripId, List<StopTiming> stops) {
  }

  private record Frame(String time, List<View> vehicles, List<BusStops> stopTimings) {
  }

  private static String timestamp(long start, int frame) {
    return frame < 0 ? null : Instant.ofEpochMilli(start + frame * 10000L).toString();
  }

  private static Long duration(int start, int end) {
    return start >= 0 && end >= start ? (end - start) * 10L : null;
  }

  private static final class Motion {
    double progress;
    int arrivalMiddle = -1, departureMiddle = -1, arrivalEnd = -1, completed = -1;

    Motion(double start) {
      progress = start;
    }

    void advance(int frame, double step, double middle, double total) {
      if (frame == 0)
        return;
      if (arrivalEnd >= 0) {
        if (completed < 0 && frame - arrivalEnd >= 2)
          completed = frame;
        return;
      }
      if (arrivalMiddle >= 0 && departureMiddle < 0) {
        if (frame - arrivalMiddle >= 3)
          departureMiddle = frame;
        return;
      }
      double next = Math.min(total, progress + step);
      if (arrivalMiddle < 0 && next >= middle) {
        progress = middle;
        arrivalMiddle = frame;
        return;
      }
      progress = next;
      if (progress >= total)
        arrivalEnd = frame;
    }

    int stop() {
      return arrivalEnd >= 0 ? 2 : arrivalMiddle >= 0 ? 1 : 0;
    }

    boolean moving() {
      return arrivalEnd < 0 && (arrivalMiddle < 0 || departureMiddle >= 0);
    }

    BusStops times(long id, long start) {
      return new BusStops(id, List.of(
          new StopTiming(1L, "ASNAM Coffee", 0, null, Instant.ofEpochMilli(start).toString(),
              Instant.ofEpochMilli(start - 30000).toString(), null, 30L),
          new StopTiming(2L, "Bến giữa tuyến", 1, timestamp(start, arrivalMiddle), timestamp(start, departureMiddle),
              null, null, duration(arrivalMiddle, departureMiddle)),
          new StopTiming(3L, "Lelia Beautylab", 2, timestamp(start, arrivalEnd), null, null,
              timestamp(start, completed), duration(arrivalEnd, completed))));
    }
  }

  private record Preview(List<List<Double>> geometry, List<MapStop> routeStops, double defaultSpeedKph,
      List<Frame> frames) {
  }

  private static List<Double> pointAt(RoutePath route, double[] lengths, double progress, double offset) {
    int end = 1;
    while (end < lengths.length - 1 && lengths[end] < progress)
      end++;
    List<Double> a = route.points().get(end - 1), b = route.points().get(end);
    double segment = lengths[end] - lengths[end - 1];
    double fraction = segment == 0 ? 0 : Math.max(0, Math.min(1, (progress - lengths[end - 1]) / segment));
    double lat = a.get(0) + (b.get(0) - a.get(0)) * fraction, lon = a.get(1) + (b.get(1) - a.get(1)) * fraction;
    double cosine = Math.cos(Math.toRadians(lat)), north = (b.get(0) - a.get(0)) * 111320,
        east = (b.get(1) - a.get(1)) * 111320 * cosine;
    double magnitude = Math.hypot(north, east);
    if (magnitude > 0) {
      lat += offset * east / magnitude / 111320;
      lon -= offset * north / magnitude / (111320 * cosine);
    }
    return List.of(lat, lon);
  }

  private static Snapshot snapshot(String id, long trip, String vehicle, long start, int stop, boolean moving) {
    return new Snapshot(id, trip, 1L, "ASNAM Coffee – Đường số 2", vehicle,
        Instant.ofEpochMilli(start + 3600000).toString(), stop, moving, List.of(new Stop(1L, "ASNAM Coffee", 0),
            new Stop(2L, "Bến giữa tuyến", 1), new Stop(3L, "Lelia Beautylab", 2)));
  }

  public static void main(String[] args) throws Exception {
    ObjectMapper json = new ObjectMapper();
    List<List<Double>> points = json.convertValue(json.readTree(Path.of(args[0]).toFile()).get("points"),
        new TypeReference<>() {
        });
    RoutePath draft = new RoutePath(points, List.of(), 25.0);
    double[] lengths = Geometry.lengths(draft);
    double total = lengths[lengths.length - 1];
    int middle = 1;
    while (middle < lengths.length - 2 && lengths[middle] < total * .48)
      middle++;
    RoutePath route = Geometry.validate(new RoutePath(points,
        List.of(new RouteStop(1L, 0), new RouteStop(2L, middle), new RouteStop(3L, points.size() - 1)), 25.0));
    long now = System.currentTimeMillis();
    Session a = new Session(), b = new Session();
    a.route = route;
    b.route = route;
    List<Frame> frames = new ArrayList<>();
    Motion motionA = new Motion(15), motionB = new Motion(175);
    double[] drift = { 3, 6, 12, 18, 52, 68, 88, 75, 40, 18, 8, 0 };
    for (int i = 0; i < 34; i++) {
      long timestamp = now + i * 10000L;
      motionA.advance(i, i < 5 ? 45 : i < 10 ? 25 : 35, lengths[middle], total);
      motionB.advance(i, i < 8 ? 30 : 24, lengths[middle], total);
      a.update(snapshot("preview-a", 1L, "51B-10001", now, motionA.stop(), motionA.moving()));
      b.update(snapshot("preview-b", 2L, "51B-10002", now, motionB.stop(), motionB.moving()));
      List<Double> rawA = pointAt(route, lengths, motionA.progress, i < drift.length ? drift[i] : 0),
          rawB = pointAt(route, lengths, motionB.progress, i % 2 == 0 ? 5 : -4);
      if (motionA.completed < 0)
        Geometry.apply(a, new Point("preview-a-" + i, rawA.get(0), rawA.get(1), 5.0, timestamp));
      if (motionB.completed < 0 && (i < 7 || i >= 19))
        Geometry.apply(b, new Point("preview-b-" + i, rawB.get(0), rawB.get(1), 5.0, timestamp));
      frames.add(new Frame(Instant.ofEpochMilli(timestamp).toString(),
          List.of(Geometry.view(a, timestamp, false), Geometry.view(b, timestamp, false)),
          List.of(motionA.times(1L, now), motionB.times(2L, now))));
    }
    json.writeValue(Path.of(args[1]).toFile(),
        new Preview(points, Geometry.mapStops(a), route.defaultSpeedKph(), frames));
    System.out.println(
        "Generated " + frames.size() + " frames, " + Math.round(total) + " m using Geometry.apply and Geometry.view.");
  }
}
