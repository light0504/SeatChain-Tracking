package vn.seatchain.tracking;

import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.web.server.ResponseStatusException;

class CapstoneClientTest {
    private HttpServer server;
    private CapstoneClient client;
    private int status;
    private String body;

    @BeforeEach
    void setup() throws Exception {
        ObjectMapper json = new ObjectMapper();
        status = 200;
        body = json.writeValueAsString(Map.of("data", GeometryTest.snapshot()));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/tracking/session", exchange -> {
            if (!"gps-token".equals(exchange.getRequestHeaders().getFirst("X-Tracking-Token")))
                exchange.sendResponseHeaders(401, -1);
            else {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
            exchange.close();
        });
        server.start();
        client = new CapstoneClient("http://127.0.0.1:" + server.getAddress().getPort() + "/api", json);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void readsMainBeEnvelopeWithoutLoginJwt() {
        var s = client.inspect("gps-token");
        assertEquals(1L, s.tripId());
        assertEquals(3, s.stops().size());
    }

    @Test
    void invalidClosedAndForbiddenTokensBecomeGone() {
        for (int code : new int[] { 401, 403, 410 }) {
            status = code;
            ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> client.inspect("gps-token"));
            assertEquals(410, e.getStatusCode().value());
        }
    }

    @Test
    void malformedAndUnavailableMainBeRemainRetryable() {
        status = 500;
        assertEquals(503,
                assertThrows(ResponseStatusException.class, () -> client.inspect("gps-token")).getStatusCode().value());
        status = 200;
        body = "{}";
        assertEquals(503,
                assertThrows(ResponseStatusException.class, () -> client.inspect("gps-token")).getStatusCode().value());
    }

    @Test
    void additiveMainBeFieldsRemainCompatible() throws Exception {
        var json = new ObjectMapper();
        var envelope = json.createObjectNode();
        var data = json.valueToTree(GeometryTest.snapshot());
        ((com.fasterxml.jackson.databind.node.ObjectNode) data).put("serverTime", java.time.Instant.now().toString());
        envelope.set("data", data);
        body = json.writeValueAsString(envelope);
        assertEquals(1L, client.inspect("gps-token").tripId());
    }

}
