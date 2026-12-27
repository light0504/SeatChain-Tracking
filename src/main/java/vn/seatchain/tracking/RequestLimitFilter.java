package vn.seatchain.tracking;

import java.io.*;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class RequestLimitFilter extends OncePerRequestFilter {
    private static final int MAX = 512000;
    private final ObjectMapper json;

    public RequestLimitFilter(ObjectMapper json) {
        this.json = json;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        res.setHeader("Cache-Control", "no-store");
        if (!"POST".equals(req.getMethod()) && !"PUT".equals(req.getMethod())) {
            chain.doFilter(req, res);
            return;
        }
        if (req.getContentLengthLong() > MAX) {
            tooLarge(res);
            return;
        }
        byte[] bytes = req.getInputStream().readNBytes(MAX + 1);
        if (bytes.length > MAX) {
            tooLarge(res);
            return;
        }
        chain.doFilter(new HttpServletRequestWrapper(req) {
            @Override
            public ServletInputStream getInputStream() {
                var input = new ByteArrayInputStream(bytes);
                return new ServletInputStream() {
                    public int read() {
                        return input.read();
                    }

                    public boolean isFinished() {
                        return input.available() == 0;
                    }

                    public boolean isReady() {
                        return true;
                    }

                    public void setReadListener(ReadListener listener) {
                        throw new UnsupportedOperationException();
                    }
                };
            }

            @Override
            public BufferedReader getReader() {
                return new BufferedReader(
                        new InputStreamReader(getInputStream(), java.nio.charset.StandardCharsets.UTF_8));
            }
        }, res);
    }

    private void tooLarge(HttpServletResponse res) throws IOException {
        res.setStatus(413);
        res.setContentType("application/json");
        json.writeValue(res.getOutputStream(), Map.of("message", "Dữ liệu quá lớn."));
    }
}
