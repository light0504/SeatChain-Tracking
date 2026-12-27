package vn.seatchain.tracking;

import java.util.*;

public final class Models {
    private Models() {
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record RouteStop(Long stopId, Integer pointIndex) {
        // Legacy callers may still supply dwell; it is ignored, never used or returned.
        public RouteStop(Long stopId, Integer pointIndex, Double ignoredDwellSeconds) {
            this(stopId, pointIndex);
        }
    }

    public record RoutePath(List<List<Double>> points, List<RouteStop> stops, Double defaultSpeedKph) {
    }

    public record Point(String id, Double latitude, Double longitude, Double accuracy, Long timestamp) {
    }

    public record Batch(List<Point> points) {
    }

    public record Stop(Long stopId, String name, int position) {
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record Snapshot(String sessionId, Long tripId, Long routeId, String routeName, String vehicle,
            String expiresAt, int currentStopPosition, boolean inTransit, List<Stop> stops, Boolean active,
            String acceptUntil, boolean refreshOnChange) {
        public Snapshot(String sessionId, Long tripId, Long routeId, String routeName, String vehicle, String expiresAt,
                int currentStopPosition, boolean inTransit, List<Stop> stops, Boolean active, String acceptUntil) {
            this(sessionId, tripId, routeId, routeName, vehicle, expiresAt, currentStopPosition, inTransit, stops,
                    active, acceptUntil, false);
        }
        public Snapshot(String sessionId, Long tripId, Long routeId, String routeName, String vehicle, String expiresAt,
                int currentStopPosition, boolean inTransit, List<Stop> stops) {
            this(sessionId, tripId, routeId, routeName, vehicle, expiresAt, currentStopPosition, inTransit, stops, true,
                    null);
        }
    }

    public record Sample(long timestamp, double progress) {
    }

    public record Latest(double latitude, double longitude, double accuracy, long timestamp, Double progress,
            boolean offRoute) {
    }

    public record DisplayFix(double latitude, double longitude, boolean matchedToRoute) {
    }

    public record HeadingAnchor(double latitude, double longitude, double accuracy, long timestamp) {
    }

    public record Position(double latitude, double longitude, double accuracy, String recordedAt, Double headingDegrees,
            DisplayFix display) {
    }

    public record Eta(Long stopId, String name, long remainingMeters, long seconds, String arrivalAt, String basis) {
    }

    public record MapStop(String name, int pointIndex, Long stopId) {
    }

    public record TraceEndpoint(int segmentIndex, boolean start, String recordedAt) {
    }

    public record View(String sessionId, Long tripId, Long routeId, String routeName, String vehicle, Position position,
            boolean stale, boolean offRoute, long distanceMeters, Double speedKph, List<Eta> etas,
            List<List<Double>> geometry, boolean routeConfigured, boolean gapDetected, String serverTime,
            int currentStopPosition, boolean inTransit, List<MapStop> routeStops) {
    }

    public record TripState(Long tripId, String sessionId, int currentStopPosition, boolean inTransit) {
    }

    public record Metrics(Long tripId, Long routeId, String routeName, String vehicle, String firstRecordedAt,
            String lastRecordedAt, long distanceMeters, long sampleCount, boolean gapDetected) {
    }

    public record Journeys(List<Metrics> items, int page, int totalPages, long totalElements) {
    }

    public record History(Metrics summary, List<List<List<Double>>> segments, List<List<Double>> geometry,
            boolean detailAvailable, List<TraceEndpoint> traceEndpoints, List<MapStop> routeStops,
            List<List<Long>> sampleTimes) {
    }

    public record Accepted(List<String> ack, View latest, String expiresAt, boolean active) {
    }

    public static class Session {
        public String sessionId;
        public Long tripId, routeId;
        public String routeName, vehicle, expiresAt;
        public int currentStopPosition;
        public boolean inTransit;
        public List<Stop> stops = List.of();
        public RoutePath route;
        public Latest latest;
        public double distanceMeters;
        public Double lastProgress;
        public Long lastMatchedAt;
        public boolean gapDetected;
        public DisplayFix display;
        public HeadingAnchor headingAnchor;
        public Double headingDegrees;
        public int outsideSamples, insideSamples;
        @com.fasterxml.jackson.annotation.JsonIgnore
        public boolean routeStored;
        public List<Sample> samples = new ArrayList<>();

        public void update(Snapshot s) {
            if (inTransit != s.inTransit() || currentStopPosition != s.currentStopPosition())
                samples.clear();
            sessionId = s.sessionId();
            tripId = s.tripId();
            routeId = s.routeId();
            routeName = s.routeName();
            vehicle = s.vehicle();
            expiresAt = s.expiresAt();
            currentStopPosition = s.currentStopPosition();
            inTransit = s.inTransit();
            stops = s.stops() == null ? List.of() : s.stops();
        }
    }
}
