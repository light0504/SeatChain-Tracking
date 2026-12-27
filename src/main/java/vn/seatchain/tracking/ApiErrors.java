package vn.seatchain.tracking;

import java.util.Map;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.converter.HttpMessageNotReadableException;

@RestControllerAdvice
public class ApiErrors {
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<?> status(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode()).header("Cache-Control", "no-store")
                .body(Map.of("message", e.getReason() == null ? "Không thể xử lý dữ liệu GPS." : e.getReason()));
    }

    @ExceptionHandler({ HttpMessageNotReadableException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class })
    public ResponseEntity<?> invalid(Exception e) {
        return ResponseEntity.badRequest().body(Map.of("message", "Dữ liệu không hợp lệ."));
    }

    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    public ResponseEntity<?> missing(Exception e) {
        return ResponseEntity.status(404).body(Map.of("message", "Không tìm thấy API."));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> unexpected(Exception e) {
        return ResponseEntity.status(503).body(Map.of("message", "Không thể xử lý dữ liệu GPS."));
    }
}
