package vn.edu.ptit.library.integration.python;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import vn.edu.ptit.library.common.exception.AppException;
import vn.edu.ptit.library.common.exception.ErrorCode;
import vn.edu.ptit.library.integration.python.dto.EasePredictRequest;
import vn.edu.ptit.library.integration.python.dto.EasePredictResponse;
import vn.edu.ptit.library.integration.python.dto.EaseRebuildRequest;
import vn.edu.ptit.library.integration.python.dto.EaseRebuildResponse;
import vn.edu.ptit.library.integration.python.dto.PdfIndexRequest;
import vn.edu.ptit.library.integration.python.dto.SimilarRebuildRequest;
import vn.edu.ptit.library.integration.python.dto.SimilarRebuildResponse;
import vn.edu.ptit.library.integration.python.dto.TfidfSearchRequest;
import vn.edu.ptit.library.integration.python.dto.TfidfSearchResponse;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

@Slf4j
@Component
public class PythonWorkerClient {

    private final RestClient backgroundRestClient;
    private final RestClient interactiveRestClient;
    private final Semaphore interactiveBulkhead;
    private final long bulkheadAcquireTimeoutMs;
    private final int circuitFailureThreshold;
    private final long circuitOpenDurationMs;
    private final Clock clock;

    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private final AtomicLong circuitOpenUntilEpochMs = new AtomicLong(0L);
    private final AtomicBoolean halfOpenProbeInFlight = new AtomicBoolean(false);

    @Autowired
    public PythonWorkerClient(
            @Qualifier("pythonWorkerRestClient") RestClient backgroundRestClient,
            @Qualifier("pythonWorkerInteractiveRestClient") RestClient interactiveRestClient,
            @Value("${app.python-worker.max-concurrent-interactive:16}") int maxConcurrentInteractive,
            @Value("${app.python-worker.bulkhead-acquire-timeout-ms:150}") long bulkheadAcquireTimeoutMs,
            @Value("${app.python-worker.circuit-failure-threshold:5}") int circuitFailureThreshold,
            @Value("${app.python-worker.circuit-open-seconds:15}") long circuitOpenSeconds) {
        this(backgroundRestClient, interactiveRestClient, maxConcurrentInteractive,
                bulkheadAcquireTimeoutMs, circuitFailureThreshold, circuitOpenSeconds * 1000L, Clock.systemUTC());
    }

    public PythonWorkerClient(
            RestClient backgroundRestClient,
            RestClient interactiveRestClient,
            int maxConcurrentInteractive,
            long bulkheadAcquireTimeoutMs,
            int circuitFailureThreshold,
            long circuitOpenDurationMs,
            Clock clock) {
        this.backgroundRestClient = backgroundRestClient;
        this.interactiveRestClient = interactiveRestClient;
        this.interactiveBulkhead = new Semaphore(Math.max(1, maxConcurrentInteractive), true);
        this.bulkheadAcquireTimeoutMs = Math.max(10L, bulkheadAcquireTimeoutMs);
        this.circuitFailureThreshold = Math.max(1, circuitFailureThreshold);
        this.circuitOpenDurationMs = Math.max(1000L, circuitOpenDurationMs);
        this.clock = clock;
    }

    public boolean requestPdfIndexing(PdfIndexRequest request) {
        try {
            backgroundRestClient.post()
                    .uri("/api/extract-index")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (RestClientException ex) {
            log.error("Loi khi goi sang Python Worker boc tach PDF: {}", ex.getMessage());
            throw new AppException(ErrorCode.PYTHON_WORKER_ERROR, "Không thể kết nối tới dịch vụ bóc tách PDF: " + ex.getMessage());
        }
    }

    /**
     * Tim kiem tren Python Worker: loc Boolean (inverted file) + xep hang TF-IDF/vector/hybrid,
     * co Bulkhead + Circuit Breaker + timeout ngan de nhanh chong chuyen sang tsvector du phong khi qua tai.
     */
    public TfidfSearchResponse searchTfidf(TfidfSearchRequest request) {
        return executeInteractive("tim kiem noi dung", () -> interactiveRestClient.post()
                .uri("/api/search")
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(TfidfSearchResponse.class));
    }

    /**
     * Yeu cau Python Worker tinh lai ma tran do tuong dong noi dung (TF-IDF Weighted) va luu vao DB.
     */
    public SimilarRebuildResponse rebuildSimilarBooks(SimilarRebuildRequest request) {
        try {
            return backgroundRestClient.post()
                    .uri("/api/recommendations/similar/rebuild")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(SimilarRebuildResponse.class);
        } catch (RestClientException ex) {
            log.error("Loi khi tinh lai sach tuong tu tren Python Worker: {}", ex.getMessage());
            throw new AppException(ErrorCode.PYTHON_WORKER_ERROR,
                    "Không thể tính toán sách tương tự trên Python Worker: " + ex.getMessage());
        }
    }

    /**
     * Yeu cau Python Worker huan luyen lai ma tran EASE va luu snapshot vao recommendations_cache.
     */
    public EaseRebuildResponse rebuildPersonalEase(EaseRebuildRequest request) {
        try {
            return backgroundRestClient.post()
                    .uri("/api/recommendations/me/rebuild")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(EaseRebuildResponse.class);
        } catch (RestClientException ex) {
            log.error("Loi khi huan luyen lai EASE tren Python Worker: {}", ex.getMessage());
            throw new AppException(ErrorCode.PYTHON_WORKER_ERROR,
                    "Không thể huấn luyện mô hình gợi ý cá nhân hóa trên Python Worker: " + ex.getMessage());
        }
    }

    /**
     * Goi Python Worker cham diem Online Scoring cho 1 ban doc dua tren ma tran B trong RAM.
     */
    public EasePredictResponse predictPersonalEase(EasePredictRequest request) {
        return executeInteractive("goi y ca nhan hoa", () -> interactiveRestClient.post()
                .uri("/api/recommendations/me/predict")
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(EasePredictResponse.class));
    }

    public boolean isWorkerHealthy() {
        try {
            Map<?, ?> response = interactiveRestClient.get()
                    .uri("/health")
                    .retrieve()
                    .body(Map.class);
            boolean ok = response != null && "ok".equalsIgnoreCase(String.valueOf(response.get("status")));
            if (ok) {
                recordSuccess();
            }
            return ok;
        } catch (Exception ex) {
            log.warn("Python AI Worker hien khong san sang: {}", ex.getMessage());
            return false;
        }
    }

    public boolean isCircuitOpen() {
        return clock.millis() < circuitOpenUntilEpochMs.get();
    }

    private <T> T executeInteractive(String operationName, Supplier<T> call) {
        long now = clock.millis();
        long openUntil = circuitOpenUntilEpochMs.get();
        boolean isHalfOpenProbe = false;

        if (openUntil > 0L) {
            if (now < openUntil) {
                throw new AppException(ErrorCode.PYTHON_WORKER_ERROR,
                        "Dịch vụ AI tạm mở mạch bảo vệ (circuit open), chuyển nhanh sang chế độ dự phòng");
            }
            // Het thoi gian mo mach: cho phep dung 1 luong tham do (HALF_OPEN)
            if (!halfOpenProbeInFlight.compareAndSet(false, true)) {
                throw new AppException(ErrorCode.PYTHON_WORKER_ERROR,
                        "Dịch vụ AI đang kiểm tra khôi phục (half-open), chuyển nhanh sang chế độ dự phòng");
            }
            isHalfOpenProbe = true;
        }

        boolean acquired = false;
        try {
            acquired = interactiveBulkhead.tryAcquire(bulkheadAcquireTimeoutMs, TimeUnit.MILLISECONDS);
            if (!acquired) {
                log.warn("Python Worker dang day luong tuong tac (bulkhead full) khi {}", operationName);
                throw new AppException(ErrorCode.PYTHON_WORKER_ERROR,
                        "Dịch vụ AI đang quá tải đồng thời, chuyển sang chế độ dự phòng");
            }

            T result = call.get();
            recordSuccess();
            return result;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AppException(ErrorCode.PYTHON_WORKER_ERROR, "Luồng gọi dịch vụ AI bị gián đoạn");
        } catch (RestClientException ex) {
            recordFailure(operationName, ex.getMessage(), isHalfOpenProbe);
            throw new AppException(ErrorCode.PYTHON_WORKER_ERROR,
                    "Không thể thực hiện " + operationName + " trên Python Worker: " + ex.getMessage());
        } finally {
            if (acquired) {
                interactiveBulkhead.release();
            }
            if (isHalfOpenProbe) {
                halfOpenProbeInFlight.set(false);
            }
        }
    }

    private void recordSuccess() {
        if (circuitOpenUntilEpochMs.getAndSet(0L) > 0L) {
            log.info("Python Worker da khoi phuc, dong mach bao ve (circuit CLOSED)");
        }
        consecutiveFailures.set(0);
    }

    private void recordFailure(String operationName, String detail, boolean isHalfOpenProbe) {
        if (isHalfOpenProbe) {
            long until = clock.millis() + circuitOpenDurationMs;
            circuitOpenUntilEpochMs.set(until);
            log.warn("Tham do HALF_OPEN that bai khi {}, tiep tuc mo mach bao ve trong {} ms: {}",
                    operationName, circuitOpenDurationMs, detail);
            return;
        }

        int failures = consecutiveFailures.incrementAndGet();
        if (failures >= circuitFailureThreshold) {
            long until = clock.millis() + circuitOpenDurationMs;
            circuitOpenUntilEpochMs.set(until);
            log.warn("Python Worker loi {} lan lien tiep khi {} -> mo mach bao ve trong {} ms: {}",
                    failures, operationName, circuitOpenDurationMs, detail);
        } else {
            log.warn("Loi khi {} tren Python Worker ({}/{}): {}",
                    operationName, failures, circuitFailureThreshold, detail);
        }
    }
}
