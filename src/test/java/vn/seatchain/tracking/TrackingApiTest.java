package vn.seatchain.tracking;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static vn.seatchain.tracking.Models.*;
import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.*;
import org.springframework.web.server.ResponseStatusException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.*;

@SpringBootTest(properties = { "spring.datasource.url=jdbc:h2:mem:tracking;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.config.import=",
        "tracking.internal-key=kkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkk" })
@AutoConfigureMockMvc
class TrackingApiTest {
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    TrackingStore store;
    @Autowired
    TrackingService service;
    @MockBean
    CapstoneClient capstone;
    private final String key = "k".repeat(32);
    private String token;

    @BeforeEach
    void setup() {
        jdbc.update("DELETE FROM tracking_trip_metrics");
        jdbc.update("DELETE FROM tracking_points");
        jdbc.update("DELETE FROM tracking_snapshots");
        jdbc.update("DELETE FROM tracking_routes");
        token = UUID.randomUUID().toString();
        when(capstone.inspect(anyString())).thenReturn(GeometryTest.snapshot());
        store.saveRoute(2, GeometryTest.route());
    }

    private Batch batch() {
        return new Batch(List.of(GeometryTest.point("point-001", 106.005, System.currentTimeMillis())));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder upload(Batch b)
            throws Exception {
        return post("/v1/points").header("X-Tracking-Token", token).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(b));
    }

    @Test
    void uploadsReuseActiveSessionUntilAuthenticatedTripChange() throws Exception {
        Snapshot live = GeometryTest.snapshot();
        when(capstone.inspect(token)).thenReturn(new Snapshot(live.sessionId(), live.tripId(), live.routeId(),
                live.routeName(), live.vehicle(), live.expiresAt(), live.currentStopPosition(), live.inTransit(),
                live.stops(), true, null, true));
        service.ingest(token, batch());
        service.ingest(token, batch());
        mvc.perform(post("/v1/trips/1/invalidate").header("X-Internal-Key", "wrong"))
                .andExpect(status().isUnauthorized());
        service.ingest(token, batch());
        verify(capstone, times(1)).inspect(token);
        mvc.perform(post("/v1/trips/1/invalidate").header("X-Internal-Key", key))
                .andExpect(status().isOk());
        service.ingest(token, batch());
        verify(capstone, times(2)).inspect(token);
    }

    @Test
    void healthAndAuthentication() throws Exception {
        mvc.perform(get("/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ok"));
        mvc.perform(get("/v1/live")).andExpect(status().isUnauthorized());
        mvc.perform(
                post("/v1/points").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(batch())))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void wireContractAndReplay() throws Exception {
        Batch b = batch();
        mvc.perform(upload(b)).andExpect(status().isOk()).andExpect(jsonPath("$.ack[0]").value("point-001"))
                .andExpect(jsonPath("$.latest.tripId").value(1)).andExpect(jsonPath("$.latest.geometry").isEmpty());
        mvc.perform(upload(b)).andExpect(status().isOk());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM tracking_points", Integer.class));
        mvc.perform(get("/v1/live").header("X-Internal-Key", key)).andExpect(jsonPath("$[0].tripId").value(1))
                .andExpect(jsonPath("$[0].geometry").isEmpty());
        mvc.perform(get("/v1/trips/1/path").header("X-Internal-Key", key))
                .andExpect(jsonPath("$.geometry.length()").value(3));
        assertFalse(json.writeValueAsString(store.trip(1)).contains(token));
    }

    @Test
    void absentDataIsJsonNullForMainBeGateway() throws Exception {
        mvc.perform(get("/v1/trips/999").header("X-Internal-Key", key)).andExpect(status().isOk())
                .andExpect(content().string("null"));
        mvc.perform(get("/v1/routes/999").header("X-Internal-Key", key)).andExpect(content().string("null"));
    }

    @Test
    void validatesPointAndNumericTypes() throws Exception {
        mvc.perform(upload(new Batch(List.of(new Point("point-001", 100.0, 106.0, 5.0, System.currentTimeMillis())))))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/v1/points").header("X-Tracking-Token", token).contentType(MediaType.APPLICATION_JSON)
                .content(json
                        .writeValueAsString(Map.of("points", List.of(Map.of("id", "point-001", "timestamp", 1.5))))))
                .andExpect(status().isBadRequest());
        mvc.perform(upload(new Batch(List.of()))).andExpect(status().isBadRequest());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM tracking_points", Integer.class));
    }

    @Test
    void closedTripAndBackendOutage() throws Exception {
        when(capstone.inspect(anyString()))
                .thenThrow(new ResponseStatusException(HttpStatus.GONE, "Phiên GPS đã kết thúc."));
        mvc.perform(upload(batch())).andExpect(status().isGone());
        doThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Máy chủ chưa phản hồi.")).when(capstone)
                .inspect(anyString());
        mvc.perform(upload(batch())).andExpect(status().isServiceUnavailable());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM tracking_points", Integer.class));
    }

    @Test
    void routeValidationDoesNotOverwrite() throws Exception {
        mvc.perform(put("/v1/routes/2").header("X-Internal-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("points", List.of())))).andExpect(status().isBadRequest());
        assertEquals(3, store.route(2).points().size());
        mvc.perform(put("/v1/routes/2").header("X-Internal-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(GeometryTest.route()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultSpeedKph").value(25));
    }

    @Test
    void excessiveBodyRejected() throws Exception {
        mvc.perform(post("/v1/points").contentType(MediaType.APPLICATION_JSON).content("x".repeat(512001)))
                .andExpect(status().isPayloadTooLarge());
    }

    @Test
    void throttle() throws Exception {
        Batch b = batch();
        for (int i = 0; i < 30; i++)
            mvc.perform(upload(b)).andExpect(status().isOk());
        mvc.perform(upload(b)).andExpect(status().isTooManyRequests());
    }

    @Test
    void snapshotSurvivesNewStoreInstance() {
        service.ingest(token, batch());
        TrackingStore other = new TrackingStore(jdbc, json,
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        assertNotNull(other.trip(1).latest);
        assertEquals(3, other.trip(1).route.points().size());
    }

    @Test
    void parallelReplaysRemainIdempotent() throws Exception {
        Batch b = batch();
        var pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Accepted>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++)
                futures.add(pool.submit(() -> service.ingest(token, b)));
            for (var f : futures)
                assertEquals(1, f.get(15, TimeUnit.SECONDS).ack().size());
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM tracking_points", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM tracking_snapshots", Integer.class));
    }

    @Test
    void transactionRollbackDoesNotLeavePartialPoints() {
        assertThrows(RuntimeException.class, () -> store.locked("session-1", () -> {
            store.point("session-1", batch().points().get(0));
            throw new IllegalStateException();
        }));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM tracking_points", Integer.class));
    }

    @Test
    void routeChangesDoNotRetimeExistingSession() {
        service.ingest(token, batch());
        RoutePath old = store.session("session-1").route;
        store.saveRoute(2, new RoutePath(old.points(), old.stops(), 50.0));
        service.ingest(token,
                new Batch(List.of(GeometryTest.point("point-002", 106.006, System.currentTimeMillis() + 1000))));
        assertEquals(25.0, store.session("session-1").route.defaultSpeedKph());
    }

    @Test
    void retentionPrunesOnlyExpiredTelemetry() {
        long old = System.currentTimeMillis() - 8 * 86400000L;
        Session s = new Session();
        s.update(GeometryTest.snapshot());
        store.locked(s.sessionId, () -> {
            store.save(s, old);
            store.point(s.sessionId, GeometryTest.point("point-001", 106, old));
            return true;
        });
        store.prune(7);
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM tracking_points", Integer.class));
        assertNull(store.trip(1));
        assertNotNull(store.route(2));
    }

    @Test
    void swaggerUiAndSchemaAvailableWithoutExposingKeys() throws Exception {
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Swagger UI")));
        var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        var doc = json.readTree(result.getResponse().getContentAsString());
        assertTrue(doc.path("paths").has("/v1/points"));
        assertTrue(doc.path("paths").has("/v1/live"));
        assertEquals("gpsToken",
                doc.path("paths").path("/v1/points").path("post").path("security").get(0).fieldNames().next());
        assertEquals("internalKey",
                doc.path("paths").path("/v1/live").path("get").path("security").get(0).fieldNames().next());
        assertEquals("X-Tracking-Token",
                doc.path("components").path("securitySchemes").path("gpsToken").path("name").asText());
        assertEquals("X-Internal-Key",
                doc.path("components").path("securitySchemes").path("internalKey").path("name").asText());
        assertFalse(result.getResponse().getContentAsString().contains(key));
        mvc.perform(get("/swagger-ui/swagger-ui.css")).andExpect(status().isOk());
    }

    @Test
    void immutableRouteIsStoredOnceOutsideUpdatingPayload() {
        service.ingest(token, batch());
        String body = jdbc.queryForObject("SELECT body FROM tracking_snapshots WHERE session_id='session-1'",
                String.class);
        assertFalse(body.contains("\"route\":"));
        assertNotNull(jdbc.queryForObject("SELECT route_body FROM tracking_snapshots WHERE session_id='session-1'",
                String.class));
    }

    @Test
    void historyRemainsCompactAndMetricsDoNotDuplicateReplay() throws Exception {
        Batch b = batch();
        service.ingest(token, b);
        service.ingest(token, b);
        assertEquals(1, store.history(1).summary().sampleCount());
        assertTrue(store.history(1).detailAvailable());
        mvc.perform(get("/v1/trips/1/history").header("X-Internal-Key", key)).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.tripId").value(1));
        mvc.perform(get("/v1/trips/1/history")).andExpect(status().isUnauthorized());
    }

    @Test
    void historyExposesEndpointTimesAndRouteStopsWithoutChangingRawCoordinates() {
        long now = System.currentTimeMillis();
        service.ingest(token, new Batch(List.of(GeometryTest.point("point-001", 106, now - 60000),
                GeometryTest.point("point-002", 106.005, now))));
        History history = store.history(1);
        assertEquals(List.of(10.0, 106.0), history.segments().get(0).get(0));
        assertEquals(
                List.of(new TraceEndpoint(0, true, java.time.Instant.ofEpochMilli(now - 60000).toString()),
                        new TraceEndpoint(0, false, java.time.Instant.ofEpochMilli(now).toString())),
                history.traceEndpoints());
        assertEquals(List.of(new MapStop("A", 0, 1L), new MapStop("B", 1, 2L), new MapStop("C", 2, 3L)),
                history.routeStops());
        assertEquals(List.of(List.of(now - 60000, now)), history.sampleTimes());
    }

    @Test
    void headingAndDisplaySurviveSeparateUploads() throws Exception {
        long now = System.currentTimeMillis();
        service.ingest(token, new Batch(List.of(GeometryTest.point("first-001", 106.001, now - 20000))));
        service.ingest(token, new Batch(List.of(GeometryTest.point("east-0001", 106.0013, now - 10000))));
        mvc.perform(get("/v1/trips/1").header("X-Internal-Key", key)).andExpect(status().isOk())
                .andExpect(jsonPath("$.position.headingDegrees").value(90.0))
                .andExpect(jsonPath("$.position.display.matchedToRoute").value(true));
        assertEquals(90.0, store.session("session-1").headingDegrees);
    }

    @Test
    void metricsSurviveRawRetention() {
        long old = System.currentTimeMillis() - 8 * 86400000L;
        Session s = GeometryTest.session();
        store.locked("trip-1", () -> {
            Point p = GeometryTest.point("point-001", 106, old);
            store.point(s.sessionId, p);
            store.save(s, old);
            store.metrics(s, List.of(p), 100, old);
            return true;
        });
        store.prune(7);
        assertEquals(100, store.history(1).summary().distanceMeters());
        assertFalse(store.history(1).detailAvailable());
    }

    @Test
    void journeyDatePagingUsesSchoolDayAndRejectsLargeRanges() throws Exception {
        service.ingest(token, batch());
        String date = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).toString();
        mvc.perform(get("/v1/journeys").header("X-Internal-Key", key).param("from", date).param("to", date))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].sampleCount").value(1));
        mvc.perform(
                get("/v1/journeys").header("X-Internal-Key", key).param("from", "2026-01-01").param("to", "2026-12-31"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void reorderedBacklogDoesNotMoveLiveMarkerBackwards() {
        long now = System.currentTimeMillis();
        service.ingest(token, new Batch(List.of(GeometryTest.point("latest-001", 106.01, now))));
        service.ingest(token, new Batch(List.of(GeometryTest.point("backlog-01", 106, now - 60000),
                GeometryTest.point("latest-002", 106.011, now + 10000))));
        assertEquals(106.011, store.session("session-1").latest.longitude());
        assertEquals(3, store.history(1).summary().sampleCount());
    }

    @Test
    void legacyTelemetryBackfillIsIdempotent() throws Exception {
        Session old = GeometryTest.session();
        old.distanceMeters = 123;
        Point point = GeometryTest.point("point-001", 106, System.currentTimeMillis());
        jdbc.update("INSERT INTO tracking_snapshots(session_id,trip_id,body,updated_at) VALUES (?,?,?,?)",
                old.sessionId, old.tripId, json.writeValueAsString(old), System.currentTimeMillis());
        store.point(old.sessionId, point);
        try (var connection = jdbc.getDataSource().getConnection()) {
            var context = mock(org.flywaydb.core.api.migration.Context.class);
            when(context.getConnection()).thenReturn(connection);
            var migration = new db.migration.V4__Backfill_gps_metrics();
            migration.migrate(context);
            migration.migrate(context);
        }
        assertEquals(123, store.history(1).summary().distanceMeters());
        assertEquals(1, store.history(1).summary().sampleCount());
    }

    @Test
    void lateUploadOnlyKeepsSamplesBeforeTripEnd() throws Exception {
        long now = System.currentTimeMillis();
        Snapshot live = GeometryTest.snapshot();
        Snapshot archive = new Snapshot(live.sessionId(), live.tripId(), live.routeId(), live.routeName(),
                live.vehicle(), live.expiresAt(), 2, false, live.stops(), false,
                java.time.Instant.ofEpochMilli(now - 10000).toString());
        when(capstone.inspect(anyString())).thenReturn(archive);
        Batch b = new Batch(List.of(GeometryTest.point("before-001", 106, now - 20000),
                GeometryTest.point("after-0001", 106.01, now)));
        var response = mvc.perform(upload(b)).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.ack.length()").value(2)).andReturn();
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM tracking_points", Integer.class));
        assertEquals(now - 20000, store.session("session-1").latest.timestamp());
    }

    @Test
    void routesDoNotRequireOrReturnEstimatedDwell() throws Exception {
        String route = "{\"points\":[[10,106],[10,106.01],[10,106.02]],\"stops\":[{\"stopId\":1,\"pointIndex\":0},{\"stopId\":2,\"pointIndex\":1},{\"stopId\":3,\"pointIndex\":2}],\"defaultSpeedKph\":25}";
        mvc.perform(put("/v1/routes/2").header("X-Internal-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content(route)).andExpect(status().isOk())
                .andExpect(jsonPath("$.stops[0].dwellSeconds").doesNotExist());
        String legacy = route.replace("\"pointIndex\":1", "\"pointIndex\":1,\"dwellSeconds\":600");
        jdbc.update("UPDATE tracking_routes SET body=? WHERE route_id=2", legacy);
        mvc.perform(get("/v1/routes/2").header("X-Internal-Key", key)).andExpect(status().isOk())
                .andExpect(jsonPath("$.stops[1].dwellSeconds").doesNotExist());
    }

    @Test
    void currentDriverStateOverridesGpsSnapshotWithoutWaitingForAnotherFix() throws Exception {
        service.ingest(token, batch());
        var stopped = List.of(new TripState(1L, "session-1", 1, false));
        mvc.perform(post("/v1/live").header("X-Internal-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(stopped))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].inTransit").value(false)).andExpect(jsonPath("$[0].etas").isEmpty());
        mvc.perform(get("/v1/trips/1").param("inTransit", "false").param("currentStopPosition", "1")
                .header("X-Internal-Key", key)).andExpect(jsonPath("$.etas").isEmpty())
                .andExpect(jsonPath("$.currentStopPosition").value(1));
        mvc.perform(get("/v1/trips/1").param("inTransit", "true").param("currentStopPosition", "1")
                .header("X-Internal-Key", key)).andExpect(jsonPath("$.inTransit").value(true))
                .andExpect(jsonPath("$.etas.length()").value(1)).andExpect(jsonPath("$.etas[0].stopId").value(3));
        assertTrue(store.trip(1).inTransit);
        assertEquals(0, store.trip(1).currentStopPosition);
    }

    @Test
    void liveOperationalContextIsAuthenticatedAndSessionBound() throws Exception {
        service.ingest(token, batch());
        String body = json.writeValueAsString(List.of(new TripState(1L, "replaced", 0, true)));
        mvc.perform(post("/v1/live").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(
                post("/v1/live").header("X-Internal-Key", key).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        mvc.perform(get("/v1/trips/1").param("inTransit", "true").header("X-Internal-Key", key))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/v1/trips/1").param("inTransit", "true").param("currentStopPosition", "100")
                .header("X-Internal-Key", key)).andExpect(status().isBadRequest());
    }

    @Test
    void activeQueryKeepsLastFixEvenWhenSessionHasNotUploadedForADay() {
        long old = System.currentTimeMillis() - 2 * 86400000L;
        Session s = GeometryTest.session();
        Geometry.apply(s, GeometryTest.point("older-001", 106.005, old));
        store.locked("trip-1", () -> {
            store.save(s, old);
            return true;
        });
        var result = service.live(List.of(new TripState(1L, s.sessionId, 0, false)));
        assertEquals(1, result.size());
        assertTrue(result.get(0).stale());
        assertEquals(java.time.Instant.ofEpochMilli(old).toString(), result.get(0).position().recordedAt());
        assertTrue(result.get(0).etas().isEmpty());
    }

    @Test
    void batchedJourneyMetricsReturnsOnlyRequestedTrips() throws Exception {
        service.ingest(token, batch());
        mvc.perform(post("/v1/journeys/metrics").header("X-Internal-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("[1,999]")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].tripId").value(1));
    }
}
