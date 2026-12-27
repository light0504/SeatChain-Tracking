package vn.seatchain.tracking;

import static vn.seatchain.tracking.Models.*;
import java.net.*;
import java.net.http.*;
import java.time.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Component
public class CapstoneClient {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final String base;
    private final ObjectMapper json;

    public CapstoneClient(@Value("${tracking.capstone-api-url}") String base, ObjectMapper json) {
        this.base = base.replaceAll("/$", "");
        this.json = json;
    }

    public Snapshot inspect(String token) {
        try {
            var req = HttpRequest.newBuilder(URI.create(base + "/tracking/upload-session"))
                    .timeout(Duration.ofSeconds(8)).header("X-Tracking-Token", token).GET().build();
            var response = client.send(req, HttpResponse.BodyHandlers.ofString());
            if (java.util.Set.of(401, 403, 404).contains(response.statusCode())) {
                req = HttpRequest.newBuilder(URI.create(base + "/tracking/session")).timeout(Duration.ofSeconds(8))
                        .header("X-Tracking-Token", token).GET().build();
                response = client.send(req, HttpResponse.BodyHandlers.ofString());
            }
            if (response.statusCode() != 200) {
                boolean closed = java.util.Set.of(401, 403, 410).contains(response.statusCode());
                throw new ResponseStatusException(closed ? HttpStatus.GONE : HttpStatus.SERVICE_UNAVAILABLE,
                        "Phiên GPS đã đóng hoặc chưa thể xác thực.");
            }
            var snapshot = json.treeToValue(json.readTree(response.body()).path("data"), Snapshot.class);
            if (snapshot == null || snapshot.sessionId() == null || snapshot.sessionId().isBlank()
                    || snapshot.sessionId().length() > 64 || snapshot.tripId() == null || snapshot.tripId() < 1
                    || snapshot.tripId() > 9007199254740991L || snapshot.routeId() == null
                    || snapshot.expiresAt() == null || !Instant.now().isBefore(Instant.parse(snapshot.expiresAt())))
                throw new IllegalArgumentException();
            if (Boolean.FALSE.equals(snapshot.active()) && (snapshot.acceptUntil() == null
                    || Instant.parse(snapshot.acceptUntil()).isAfter(Instant.now().plusSeconds(30))))
                throw new IllegalArgumentException();
            return snapshot;
        } catch (ResponseStatusException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chưa thể xác thực phiên GPS.");
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chưa thể xác thực phiên GPS.");
        }
    }
}
