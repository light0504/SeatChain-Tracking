package vn.seatchain.tracking;

import static vn.seatchain.tracking.Models.*;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import java.util.*;

class GeometryTest {
    static RoutePath route() {
        return Geometry.validate(new RoutePath(
                List.of(List.of(10.0, 106.0), List.of(10.0, 106.01), List.of(10.0, 106.02)),
                List.of(new RouteStop(1L, 0, 60.0), new RouteStop(2L, 1, 30.0), new RouteStop(3L, 2, 0.0)), 25.0));
    }

    static Snapshot snapshot() {
        return new Snapshot("session-1", 1L, 2L, "A-B-C", "51A", java.time.Instant.now().plusSeconds(3600).toString(),
                0, true, List.of(new Stop(1L, "A", 0), new Stop(2L, "B", 1), new Stop(3L, "C", 2)));
    }

    static Session session() {
        Session s = new Session();
        s.update(snapshot());
        s.route = route();
        return s;
    }

    static Point point(String id, double lon, long time) {
        return new Point(id, 10.0, lon, 5.0, time);
    }

    @Test
    void routeValidation() {
        var r = route();
        assertThrows(Exception.class, () -> Geometry
                .validate(new RoutePath(List.of(List.of(91.0, 106.0), List.of(10.0, 106.0)), r.stops(), 25.0)));
        assertThrows(Exception.class, () -> Geometry.validate(
                new RoutePath(r.points(), List.of(new RouteStop(1L, 1, 0.0), new RouteStop(2L, 0, 0.0)), 25.0)));
        assertThrows(Exception.class, () -> Geometry.validate(new RoutePath(r.points(), r.stops(), 0.0)));
        assertThrows(Exception.class, () -> Geometry
                .validate(new RoutePath(List.of(List.of(10.0, 106.0), List.of(11.0, 107.0)), r.stops(), 25.0)));
    }

    @Test
    void projectsOnRoute() {
        var m = Geometry.match(route(), List.of(10.0, 106.005), null);
        assertNotNull(m);
        assertTrue(m.progress() > 500 && m.progress() < 600);
        assertNull(Geometry.match(route(), List.of(11.0, 106.0), null));
        assertNull(Geometry.match(route(), List.of(10.0, 106.0), 2000.0));
    }

    @Test
    void rejectsJumpsAndOldSamples() {
        Session s = session();
        long now = System.currentTimeMillis();
        assertTrue(Geometry.apply(s, point("point-01", 106, now)));
        assertFalse(Geometry.apply(s, point("point-02", 106.02, now + 1000)));
        assertFalse(Geometry.apply(s, point("point-03", 106, now - 1)));
        assertEquals(now, s.latest.timestamp());
    }

    @Test
    void etaUsesRecentSpeedAndSkipsDepartedStop() {
        Session s = session();
        long now = System.currentTimeMillis();
        Geometry.apply(s, point("point-01", 106, now - 60000));
        Geometry.apply(s, point("point-02", 106.005, now));
        View v = Geometry.view(s, now, false);
        assertEquals(2, v.etas().size());
        assertEquals("B", v.etas().get(0).name());
        assertEquals("RECENT_SPEED", v.etas().get(0).basis());
        assertTrue(v.etas().get(1).seconds() > v.etas().get(0).seconds());
        assertTrue(v.geometry().isEmpty());
        assertEquals(3, Geometry.view(s, now, true).geometry().size());
        assertTrue(Geometry.view(s, now + 91000, false).etas().isEmpty());
    }

    @Test
    void noRouteDoesNotInventEta() {
        Session s = session();
        s.route = null;
        long now = System.currentTimeMillis();
        Geometry.apply(s, point("point-01", 106, now));
        assertNotNull(Geometry.view(s, now, false).position());
        assertTrue(Geometry.view(s, now, false).etas().isEmpty());
    }

    @Test
    void offRouteSuppressesEta() {
        Session s = session();
        Geometry.apply(s, new Point("point-001", 11.0, 106.0, 5.0, System.currentTimeMillis()));
        assertTrue(Geometry.view(s, System.currentTimeMillis(), false).offRoute());
        assertTrue(Geometry.view(s, System.currentTimeMillis(), false).etas().isEmpty());
    }

    @Test
    void offRouteFixDoesNotEraseLastMatchedProgress() {
        Session s = session();
        long now = System.currentTimeMillis();
        Geometry.apply(s, point("point-01", 106.009, now));
        double anchor = s.lastProgress;
        Geometry.apply(s, new Point("point-02", 10.003, 106.009, 5.0, now + 60000));
        assertTrue(s.latest.offRoute());
        assertEquals(anchor, s.lastProgress);
        Geometry.apply(s, point("point-03", 106.011, now + 120000));
        assertFalse(s.latest.offRoute());
        assertTrue(s.lastProgress >= anchor);
    }

    @Test
    void matchingCannotSkipAheadAtAnImpossibleRoadSpeed() {
        assertNull(Geometry.match(route(), List.of(10.0, 106.019), 500.0, 250));
    }

    @Test
    void signalGapResetsVelocityWindow() {
        Session s = session();
        long now = System.currentTimeMillis();
        Geometry.apply(s, point("point-01", 106, now - 200000));
        Geometry.apply(s, point("point-02", 106.01, now));
        View view = Geometry.view(s, now, false);
        assertTrue(view.gapDetected());
        assertEquals("CONFIGURED_SPEED", view.etas().get(0).basis());
    }

    @Test
    void jitterCannotReduceRecordedDistance() {
        Session s = session();
        long now = System.currentTimeMillis();
        Geometry.apply(s, point("point-01", 106, now));
        Geometry.apply(s, point("point-02", 106.006, now + 60000));
        double distance = s.distanceMeters;
        Geometry.apply(s, point("point-03", 106.0055, now + 70000));
        assertEquals(distance, s.distanceMeters);
    }

    @Test
    void stationaryBusDoesNotDisplayConfiguredDrivingSpeed() {
        Session s = session();
        long now = System.currentTimeMillis();
        Geometry.apply(s, point("point-01", 106, now - 60000));
        Geometry.apply(s, point("point-02", 106, now));
        assertEquals(0.0, Geometry.view(s, now, false).speedKph());
        assertEquals("CONFIGURED_SPEED", Geometry.view(s, now, false).etas().get(0).basis());
    }

    @Test
    void noDwellIsAddedToRemainingDrivingTime() {
        Session s = session();
        long now = System.currentTimeMillis();
        Geometry.apply(s, point("point-01", 106, now));
        View view = Geometry.view(s, now, false);
        double[] lens = Geometry.lengths(s.route);
        assertEquals(2, view.etas().size());
        assertEquals(Math.round(lens[2] / (25.0 / 3.6)), view.etas().get(1).seconds());
    }

    @Test
    void gpsMovementNeverStartsTripWhileDriverIsStopped() {
        Session s = session();
        s.inTransit = false;
        long now = System.currentTimeMillis();
        Geometry.apply(s, point("point-01", 106, now - 60000));
        Geometry.apply(s, point("point-02", 106.005, now));
        View stopped = Geometry.view(s, now, false);
        assertFalse(stopped.inTransit());
        assertTrue(stopped.etas().isEmpty());
        View departed = Geometry.view(s, now, false, true, 0);
        assertTrue(departed.inTransit());
        assertEquals(2, departed.etas().size());
        assertFalse(s.inTransit);
    }

    @Test
    void arrivingAtAStopSuppressesEtasAndLeavingUsesDrivingTimeOnly() {
        Session s = session();
        long now = System.currentTimeMillis();
        Geometry.apply(s, point("point-01", 106.01, now));
        assertTrue(Geometry.view(s, now, false, false, 1).etas().isEmpty());
        View departure = Geometry.view(s, now, false, true, 1);
        assertEquals(1, departure.etas().size());
        assertEquals(3L, departure.etas().get(0).stopId());
    }

    @Test
    void changingOperationalStateResetsDrivingSpeedWindow() {
        Session s = session();
        long now = System.currentTimeMillis();
        Geometry.apply(s, point("point-01", 106, now));
        assertFalse(s.samples.isEmpty());
        s.update(new Snapshot("session-1", 1L, 2L, "A-B-C", "51A", s.expiresAt, 1, false, s.stops));
        assertTrue(s.samples.isEmpty());
    }

    @Test
    void displaySnapsSmallDriftButSeparatesSustainedDeviationAndRejoins() {
        Session s = session();
        long now = System.currentTimeMillis();
        Geometry.apply(s, new Point("near-0001", 10.0001, 106.001, 5.0, now));
        assertTrue(s.display.matchedToRoute());
        assertEquals(10.0, s.display.latitude());
        Geometry.apply(s, new Point("noisy-001", 10.0008, 106.0012, 5.0, now + 10000));
        assertTrue(s.display.matchedToRoute());
        assertEquals(10.0, s.display.latitude());
        Geometry.apply(s, new Point("near-0002", 10.0001, 106.0014, 5.0, now + 20000));
        assertTrue(s.display.matchedToRoute());
        assertEquals(90.0, s.headingDegrees);
        Geometry.apply(s, new Point("outside-1", 10.0006, 106.0016, 5.0, now + 30000));
        assertTrue(s.display.matchedToRoute());
        Geometry.apply(s, new Point("outside-2", 10.0008, 106.0018, 5.0, now + 40000));
        assertFalse(s.display.matchedToRoute());
        assertEquals(10.0008, s.display.latitude());
        Geometry.apply(s, new Point("return-01", 10.0001, 106.002, 5.0, now + 50000));
        assertFalse(s.display.matchedToRoute());
        Geometry.apply(s, new Point("return-02", 10.0001, 106.0022, 5.0, now + 60000));
        assertTrue(s.display.matchedToRoute());
        assertEquals(10.0, s.display.latitude());
        assertEquals(10.0001, s.latest.latitude());
    }

    @Test
    void vehicleHeadingFollowsMovementInBothDirectionsAndRejectsStationaryJitter() {
        Session s = session();
        long now = System.currentTimeMillis();
        Geometry.apply(s, point("first-001", 106.001, now));
        assertNull(s.headingDegrees);
        Geometry.apply(s, point("east-0001", 106.0013, now + 10000));
        assertEquals(90.0, s.headingDegrees);
        Geometry.apply(s, point("jitter-01", 106.00129, now + 20000));
        assertEquals(90.0, s.headingDegrees);
        Geometry.apply(s, point("west-0001", 106.001, now + 30000));
        assertEquals(270.0, s.headingDegrees);
        Position position = Geometry.view(s, now + 30000, false).position();
        assertEquals(270.0, position.headingDegrees());
        assertTrue(position.display().matchedToRoute());
        Geometry.apply(s, point("gap-00001", 106.001, now + 150000));
        assertNull(s.headingDegrees);
    }
}
