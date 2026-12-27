package vn.seatchain.tracking;

import static vn.seatchain.tracking.Models.*;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.Parameter;
import java.util.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class TrackingController {
    private final TrackingService service;
    private final byte[] key;

    public TrackingController(TrackingService service, @Value("${tracking.internal-key}") String key) {
        if (key.length() < 32)
            throw new IllegalArgumentException("TRACKING_INTERNAL_KEY cần ít nhất 32 ký tự.");
        this.service = service;
        this.key = key.getBytes(StandardCharsets.UTF_8);
    }

    private void internal(String value) {
        if (value == null || !MessageDigest.isEqual(value.getBytes(StandardCharsets.UTF_8), key))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Không có quyền truy cập.");
    }

    @SecurityRequirement(name = "internalKey")
    @PostMapping("/v1/trips/{id}/invalidate")
    public Object invalidate(@PathVariable long id, @RequestHeader("X-Internal-Key") String key) {
        internal(key);
        service.invalidateTrip(id);
        return Map.of("ok", true);
    }

    @GetMapping("/health")
    public Object health() {
        return Map.of("status", "ok");
    }

    @SecurityRequirement(name = "gpsToken")
    @PostMapping("/v1/points")
    public Accepted points(
            @Parameter(hidden = true) @RequestHeader(value = "X-Tracking-Token", required = false) String token,
            @RequestBody(required = false) Batch batch) {
        return service.ingest(token, batch);
    }

    @SecurityRequirement(name = "internalKey")
    @GetMapping("/v1/live")
    public Object live(
            @Parameter(hidden = true) @RequestHeader(value = "X-Internal-Key", required = false) String key) {
        internal(key);
        return service.live();
    }

    @SecurityRequirement(name = "internalKey")
    @PostMapping("/v1/live")
    public Object live(@Parameter(hidden = true) @RequestHeader(value = "X-Internal-Key", required = false) String key,
            @RequestBody List<TripState> states) {
        internal(key);
        return service.live(states);
    }

    @SecurityRequirement(name = "internalKey")
    @GetMapping("/v1/routes/{id}")
    public Object route(@PathVariable long id,
            @Parameter(hidden = true) @RequestHeader(value = "X-Internal-Key", required = false) String key) {
        internal(key);
        var result = service.route(id);
        return result == null ? com.fasterxml.jackson.databind.node.NullNode.instance : result;
    }

    @SecurityRequirement(name = "internalKey")
    @PutMapping("/v1/routes/{id}")
    public Object route(@PathVariable long id,
            @Parameter(hidden = true) @RequestHeader(value = "X-Internal-Key", required = false) String key,
            @RequestBody RoutePath path) {
        internal(key);
        return service.saveRoute(id, path);
    }

    @SecurityRequirement(name = "internalKey")
    @GetMapping("/v1/trips/{id}")
    public Object trip(@PathVariable long id,
            @Parameter(hidden = true) @RequestHeader(value = "X-Internal-Key", required = false) String key,
            @RequestParam(required = false) Boolean inTransit,
            @RequestParam(required = false) Integer currentStopPosition) {
        internal(key);
        var result = service.trip(id, false, inTransit, currentStopPosition);
        return result == null ? com.fasterxml.jackson.databind.node.NullNode.instance : result;
    }

    @SecurityRequirement(name = "internalKey")
    @GetMapping("/v1/trips/{id}/path")
    public Object path(@PathVariable long id,
            @Parameter(hidden = true) @RequestHeader(value = "X-Internal-Key", required = false) String key,
            @RequestParam(required = false) Boolean inTransit,
            @RequestParam(required = false) Integer currentStopPosition) {
        internal(key);
        var result = service.trip(id, true, inTransit, currentStopPosition);
        return result == null ? com.fasterxml.jackson.databind.node.NullNode.instance : result;
    }

    @SecurityRequirement(name = "internalKey")
    @GetMapping("/v1/journeys")
    public Journeys journeys(
            @Parameter(hidden = true) @RequestHeader(value = "X-Internal-Key", required = false) String key,
            @RequestParam java.time.LocalDate from, @RequestParam java.time.LocalDate to,
            @RequestParam(defaultValue = "0") int page) {
        internal(key);
        return service.journeys(from, to, page);
    }

    @SecurityRequirement(name = "internalKey")
    @PostMapping("/v1/journeys/metrics")
    public List<Metrics> journeyMetrics(
            @Parameter(hidden = true) @RequestHeader(value = "X-Internal-Key", required = false) String key,
            @RequestBody List<Long> ids) {
        internal(key);
        return service.metricsForTrips(ids);
    }

    @SecurityRequirement(name = "internalKey")
    @GetMapping("/v1/trips/{id}/history")
    public History history(@PathVariable long id,
            @Parameter(hidden = true) @RequestHeader(value = "X-Internal-Key", required = false) String key) {
        internal(key);
        return service.history(id);
    }

}
