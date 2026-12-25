package io.github.wwt1733.relay;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class Access extends OncePerRequestFilter {

    private final String operator;
    private final String worker;
    private final boolean openLocal;
    private static final Set<String> LOOP = Set.of("127.0.0.1", "::1", "[::1]", "localhost");

    public Access(
        @Value("${relay.api-key}") String operator,
        @Value("${relay.worker-key}") String worker,
        @Value("${server.address}") String host
    ) {
        this.operator = operator;
        this.worker = worker;
        this.openLocal = LOOP.contains(host) && operator.isEmpty() && worker.isEmpty();
        if (
            !openLocal && (operator.length() < 24 || worker.length() < 24 || operator.equals(worker))
        ) throw new IllegalStateException("Configure separate API_KEY and WORKER_KEY (24+ characters each)");
    }

    private boolean allow(String provided, String expected) {
        return (
            provided != null &&
            MessageDigest.isEqual(
                provided.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8)
            )
        );
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain next)
        throws IOException, ServletException
    {
        String path = req.getRequestURI();
        res.setHeader(
            "Content-Security-Policy",
            "default-src 'self'; frame-ancestors 'none'; base-uri 'self'; object-src 'none'; style-src 'self' 'unsafe-inline'"
        );
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("Referrer-Policy", "no-referrer");
        if (openLocal && !LOOP.contains(req.getServerName())) {
            res.setStatus(403);
            return;
        }
        if (
            !path.equals("/") &&
            !path.equals("/index.html") &&
            !path.startsWith("/assets/") &&
            !path.equals("/actuator/health")
        ) {
            String token = req.getHeader("X-API-Key");
            res.setHeader("Cache-Control", "no-store");
            if (!openLocal && !allow(token, path.startsWith("/api/worker/") ? worker : operator)) {
                res.setStatus(401);
                return;
            }
            if (token == null && !req.getMethod().equals("GET")) {
                res.setStatus(403);
                return;
            }
        }
        next.doFilter(req, res);
    }
}
