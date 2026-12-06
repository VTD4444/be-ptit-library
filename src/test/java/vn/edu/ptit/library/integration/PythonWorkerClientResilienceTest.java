package vn.edu.ptit.library.integration;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import vn.edu.ptit.library.common.exception.AppException;
import vn.edu.ptit.library.common.exception.ErrorCode;
import vn.edu.ptit.library.integration.python.PythonWorkerClient;
import vn.edu.ptit.library.integration.python.dto.TfidfSearchRequest;
import vn.edu.ptit.library.integration.python.dto.TfidfSearchResponse;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PythonWorkerClientResilienceTest {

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

    @Test
    void circuitBreaker_opensAfterThresholdAndRecoversInHalfOpen() {
        RestClient background = mock(RestClient.class);
        RestClient interactive = mock(RestClient.class);
        RestClient.RequestBodyUriSpec uriSpec = mock(RestClient.RequestBodyUriSpec.class);
        RestClient.RequestBodySpec bodySpec = mock(RestClient.RequestBodySpec.class);
        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);

        when(interactive.post()).thenReturn(uriSpec);
        when(uriSpec.uri(anyString())).thenReturn(bodySpec);
        when(bodySpec.contentType(any())).thenReturn(bodySpec);
        when(bodySpec.body(any(Object.class))).thenReturn(bodySpec);
        when(bodySpec.retrieve()).thenReturn(responseSpec);

        TfidfSearchResponse okResponse = new TfidfSearchResponse();
        okResponse.setPassages(List.of());
        when(responseSpec.body(TfidfSearchResponse.class))
                .thenThrow(new ResourceAccessException("Read timed out"))
                .thenThrow(new ResourceAccessException("Read timed out"))
                .thenReturn(okResponse);

        MutableClock clock = new MutableClock();
        PythonWorkerClient client = new PythonWorkerClient(
                background, interactive, 4, 50L, 2, 10_000L, clock);

        TfidfSearchRequest req = TfidfSearchRequest.builder().query("mang may tinh").limit(10).build();

        // 2 loi lien tiep -> mo mach
        assertThrows(AppException.class, () -> client.searchTfidf(req));
        assertFalse(client.isCircuitOpen());
        assertThrows(AppException.class, () -> client.searchTfidf(req));
        assertTrue(client.isCircuitOpen());

        // Trong thoi gian mo mach: tu choi nhanh khong goi sang interactive RestClient
        AppException fastFail = assertThrows(AppException.class, () -> client.searchTfidf(req));
        assertEquals(ErrorCode.PYTHON_WORKER_ERROR, fastFail.getErrorCode());
        verify(interactive, times(2)).post();

        // Sau 10 giay: cho phep tham do HALF_OPEN -> thanh cong va dong lai mach
        clock.advanceMillis(10_500L);
        TfidfSearchResponse recovered = client.searchTfidf(req);
        assertNotNull(recovered);
        assertFalse(client.isCircuitOpen());
        verify(interactive, times(3)).post();
    }

    @Test
    void bulkhead_rejectsExcessConcurrentInteractiveRequestsFast() throws Exception {
        RestClient background = mock(RestClient.class);
        RestClient interactive = mock(RestClient.class);
        RestClient.RequestBodyUriSpec uriSpec = mock(RestClient.RequestBodyUriSpec.class);
        RestClient.RequestBodySpec bodySpec = mock(RestClient.RequestBodySpec.class);
        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        when(interactive.post()).thenReturn(uriSpec);
        when(uriSpec.uri(anyString())).thenReturn(bodySpec);
        when(bodySpec.contentType(any())).thenReturn(bodySpec);
        when(bodySpec.body(any(Object.class))).thenReturn(bodySpec);
        when(bodySpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.body(TfidfSearchResponse.class)).thenAnswer(inv -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return new TfidfSearchResponse();
        });

        PythonWorkerClient client = new PythonWorkerClient(
                background, interactive, 1, 30L, 5, 10_000L, Clock.systemUTC());
        TfidfSearchRequest req = TfidfSearchRequest.builder().query("csdl").limit(5).build();

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<TfidfSearchResponse> inFlight = pool.submit(() -> client.searchTfidf(req));
            assertTrue(entered.await(2, TimeUnit.SECONDS));

            // Slot duy nhat dang ban -> request thu 2 fail-fast do day bulkhead
            AppException rejected = assertThrows(AppException.class, () -> client.searchTfidf(req));
            assertEquals(ErrorCode.PYTHON_WORKER_ERROR, rejected.getErrorCode());

            release.countDown();
            assertNotNull(inFlight.get(3, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }
}
