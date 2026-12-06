package vn.edu.ptit.library.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import vn.edu.ptit.library.common.dto.ApiResponse;

import java.io.IOException;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bo gioi han luu luong cuc bo tren RAM (Fixed Window + gioi han bo nho) nham chong spam F5 / brute-force
 * ma khong can Redis. Khi da dang nhap se tinh han muc theo userId (tranh khoa nham ca mang Wi-Fi truong).
 */
@Slf4j
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private static final long WINDOW_MS = 60_000L;
    private static final int MAX_TRACKED_KEYS = 10_000;

    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final int searchPerMinute;
    private final int authPerMinute;
    private final int generalPerMinute;
    private final Clock clock;

    private final ConcurrentHashMap<String, WindowCounter> counters = new ConcurrentHashMap<>();
    private final AtomicInteger cleanupTick = new AtomicInteger(0);

    @Autowired
    public RateLimitFilter(
            ObjectMapper objectMapper,
            @Value("${app.rate-limit.enabled:true}") boolean enabled,
            @Value("${app.rate-limit.search-per-minute:60}") int searchPerMinute,
            @Value("${app.rate-limit.auth-per-minute:20}") int authPerMinute,
            @Value("${app.rate-limit.general-per-minute:300}") int generalPerMinute) {
        this(objectMapper, enabled, searchPerMinute, authPerMinute, generalPerMinute, Clock.systemUTC());
    }

    public RateLimitFilter(
            ObjectMapper objectMapper,
            boolean enabled,
            int searchPerMinute,
            int authPerMinute,
            int generalPerMinute,
            Clock clock) {
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.searchPerMinute = Math.max(1, searchPerMinute);
        this.authPerMinute = Math.max(1, authPerMinute);
        this.generalPerMinute = Math.max(1, generalPerMinute);
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!enabled) {
            return true;
        }
        String method = request.getMethod();
        if ("OPTIONS".equalsIgnoreCase(method)) {
            return true;
        }
        String path = request.getRequestURI();
        return path == null
                || !path.startsWith("/api/")
                || path.startsWith("/actuator/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        String path = request.getRequestURI();
        BucketRule rule = resolveRule(path, request.getMethod());
        String clientKey = resolveClientKey(request, rule.keyByIpOnly());
        String bucketKey = rule.name() + ":" + clientKey;

        long now = clock.millis();
        evictStaleIfNeeded(now);

        WindowCounter counter = counters.compute(bucketKey, (k, existing) -> {
            if (existing == null || now - existing.windowStartMs >= WINDOW_MS) {
                return new WindowCounter(now, 1);
            }
            existing.count++;
            return existing;
        });

        int remaining = Math.max(0, rule.limit() - counter.count);
        response.setHeader("X-RateLimit-Limit", String.valueOf(rule.limit()));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(remaining));

        if (counter.count > rule.limit()) {
            long retryAfterSeconds = Math.max(1L, (WINDOW_MS - (now - counter.windowStartMs) + 999L) / 1000L);
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding("UTF-8");

            log.warn("Vuot nguong rate limit [{}] cho {} ({}/{})", rule.name(), clientKey, counter.count, rule.limit());

            ApiResponse<Void> body = ApiResponse.error(
                    HttpStatus.TOO_MANY_REQUESTS.value(),
                    "Bạn gửi quá nhiều yêu cầu trong thời gian ngắn. Vui lòng thử lại sau " + retryAfterSeconds + " giây."
            );
            objectMapper.writeValue(response.getWriter(), body);
            return;
        }

        filterChain.doFilter(request, response);
    }

    private BucketRule resolveRule(String path, String method) {
        if ("POST".equalsIgnoreCase(method)
                && ("/api/auth/login".equals(path) || "/api/auth/register".equals(path))) {
            return new BucketRule("AUTH", authPerMinute, true);
        }
        if (path.startsWith("/api/search/")) {
            return new BucketRule("SEARCH", searchPerMinute, false);
        }
        return new BucketRule("GENERAL", generalPerMinute, false);
    }

    private String resolveClientKey(HttpServletRequest request, boolean keyByIpOnly) {
        if (!keyByIpOnly) {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof CustomUserDetails details) {
                return "u:" + details.getId();
            }
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (StringUtils.hasText(forwarded)) {
            int comma = forwarded.indexOf(',');
            return "ip:" + (comma >= 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        return "ip:" + (request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown");
    }

    private void evictStaleIfNeeded(long now) {
        if (counters.size() <= MAX_TRACKED_KEYS && (cleanupTick.incrementAndGet() & 255) != 0) {
            return;
        }
        for (Map.Entry<String, WindowCounter> entry : counters.entrySet()) {
            if (now - entry.getValue().windowStartMs >= WINDOW_MS) {
                counters.remove(entry.getKey(), entry.getValue());
            }
        }
        if (counters.size() > MAX_TRACKED_KEYS) {
            counters.clear();
        }
    }

    private record BucketRule(String name, int limit, boolean keyByIpOnly) {
    }

    private static final class WindowCounter {
        final long windowStartMs;
        int count;

        WindowCounter(long windowStartMs, int count) {
            this.windowStartMs = windowStartMs;
            this.count = count;
        }
    }
}
