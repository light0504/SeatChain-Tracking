package vn.seatchain.tracking;

import static vn.seatchain.tracking.Models.*;
import static org.junit.jupiter.api.Assertions.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import com.sun.net.httpserver.HttpServer;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:tracking-http;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.config.import=",
        "tracking.internal-key=kkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkk" })
class TrackingHttpFlowTest {
    static HttpServer capstone;
    static final AtomicBoolean closed = new AtomicBoolean();
    static final ObjectMapper json = new ObjectMapper();

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) throws Exception {
        capstone = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        capstone.createContext("/api/tracking/session", exchange -> {
            boolean permitted = "flow-token".equals(exchange.getRequestHeaders().getFirst("X-Tracking-Token"));
            int code = !permitted ? 401 : closed.get() ? 410 : 200;
            byte[] body = json.writeValueAsBytes(
                    code == 200 ? Map.of("data", GeometryTest.snapshot()) : Map.of("message", "Phiên GPS đã đóng."));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        capstone.start();
        registry.add("tracking.capstone-api-url", () -> "http://127.0.0.1:" + capstone.getAddress().getPort() + "/api");
    }

    @AfterAll
    static void stop() {
        if (capstone != null)
            capstone.stop(0);
    }

    @LocalServerPort
    int port;
    final HttpClient client = HttpClient.newHttpClient();

    HttpResponse<String> call(String method, String path, String header, String token, Object body) throws Exception {
        return client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header(header, token)
                        .header("Content-Type", "application/json")
                        .method(method,
                                body == null ? HttpRequest.BodyPublishers.noBody()
                                        : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void routeUploadLiveEtaBacklogHistoryAndTripTerminationOverHttp() throws Exception {
        String key = "k".repeat(32);
        assertEquals(200, call("PUT", "/v1/routes/2", "X-Internal-Key", key, GeometryTest.route()).statusCode());
        long now = System.currentTimeMillis();
        Batch batch = new Batch(List.of(GeometryTest.point("http-0001", 106, now - 60000),
                GeometryTest.point("http-0002", 106.005, now)));
        var uploaded = call("POST", "/v1/points", "X-Tracking-Token", "flow-token", batch);
        assertEquals(200, uploaded.statusCode());
        var payload = json.readTree(uploaded.body());
        assertEquals(2, payload.path("ack").size());
        assertTrue(payload.path("latest").path("routeConfigured").asBoolean());
        assertFalse(payload.path("latest").path("etas").isEmpty());
        assertEquals(200, call("POST", "/v1/points", "X-Tracking-Token", "flow-token", batch).statusCode());
        var history = json.readTree(call("GET", "/v1/trips/1/history", "X-Internal-Key", key, null).body());
        assertEquals(2, history.path("summary").path("sampleCount").asInt());
        assertTrue(history.path("detailAvailable").asBoolean());
        var live = json.readTree(call("GET", "/v1/live", "X-Internal-Key", key, null).body());
        assertEquals(1, live.size());
        assertTrue(live.get(0).path("geometry").isEmpty());
        var path = json.readTree(call("GET", "/v1/trips/1/path", "X-Internal-Key", key, null).body());
        assertEquals(3, path.path("geometry").size());
        assertEquals(401, call("GET", "/v1/live", "X-Internal-Key", "wrong", null).statusCode());
        closed.set(true);
        assertEquals(410, call("POST", "/v1/points", "X-Tracking-Token", "flow-token", batch).statusCode());
    }
}
