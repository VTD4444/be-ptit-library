package vn.edu.ptit.library.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RateLimitFilterTest {

    private static final class MutableClock extends Clock {
        private final AtomicLong millis = new AtomicLong(1_700_000_000_000L);

        void advanceMillis(long delta) {
            millis.addAndGet(delta);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }

        @Override
        public long millis() {
            return millis.get();
        }
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private ObjectMapper mapper() {
        ObjectMapper om = new ObjectMapper();
        om.registerModule(new JavaTimeModule());
        return om;
    }

    @Test
    void searchEndpoint_blocksAfterQuotaAndResetsAfterOneMinute() throws Exception {
        MutableClock clock = new MutableClock();
        RateLimitFilter filter = new RateLimitFilter(mapper(), true, 2, 5, 10, clock);

        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/search/smart");
            req.setRemoteAddr("10.0.0.1");
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertEquals(200, res.getStatus());
        }

        MockHttpServletRequest blockedReq = new MockHttpServletRequest("POST", "/api/search/smart");
        blockedReq.setRemoteAddr("10.0.0.1");
        MockHttpServletResponse blockedRes = new MockHttpServletResponse();
        filter.doFilter(blockedReq, blockedRes, new MockFilterChain());

        assertEquals(429, blockedRes.getStatus());
        assertNotNull(blockedRes.getHeader("Retry-After"));
        assertTrue(blockedRes.getContentAsString().contains("429"));

        // Sang phut tiep theo -> reset han muc
        clock.advanceMillis(61_000L);
        MockHttpServletRequest nextReq = new MockHttpServletRequest("POST", "/api/search/smart");
        nextReq.setRemoteAddr("10.0.0.1");
        MockHttpServletResponse nextRes = new MockHttpServletResponse();
        filter.doFilter(nextReq, nextRes, new MockFilterChain());
        assertEquals(200, nextRes.getStatus());
    }

    @Test
    void authenticatedUsersOnSameCampusIp_haveIndependentQuotas() throws Exception {
        MutableClock clock = new MutableClock();
        RateLimitFilter filter = new RateLimitFilter(mapper(), true, 1, 5, 10, clock);

        // User 1 dung het han muc search
        CustomUserDetails u1 = CustomUserDetails.builder()
                .id(UUID.randomUUID()).userCode("B22DCCN001").role("READER").status("ACTIVE").build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(u1, null, u1.getAuthorities()));

        MockHttpServletRequest r1 = new MockHttpServletRequest("POST", "/api/search/smart");
        r1.setRemoteAddr("192.168.1.10");
        MockHttpServletResponse res1 = new MockHttpServletResponse();
        filter.doFilter(r1, res1, new MockFilterChain());
        assertEquals(200, res1.getStatus());

        MockHttpServletRequest r1Blocked = new MockHttpServletRequest("POST", "/api/search/smart");
        r1Blocked.setRemoteAddr("192.168.1.10");
        MockHttpServletResponse res1Blocked = new MockHttpServletResponse();
        filter.doFilter(r1Blocked, res1Blocked, new MockFilterChain());
        assertEquals(429, res1Blocked.getStatus());

        // User 2 cung IP Wi-Fi truong nhung van co han muc rieng
        CustomUserDetails u2 = CustomUserDetails.builder()
                .id(UUID.randomUUID()).userCode("B22DCCN002").role("READER").status("ACTIVE").build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(u2, null, u2.getAuthorities()));

        MockHttpServletRequest r2 = new MockHttpServletRequest("POST", "/api/search/smart");
        r2.setRemoteAddr("192.168.1.10");
        MockHttpServletResponse res2 = new MockHttpServletResponse();
        filter.doFilter(r2, res2, new MockFilterChain());
        assertEquals(200, res2.getStatus());
    }
}
