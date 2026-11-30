package vn.edu.ptit.library.recommendation.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import vn.edu.ptit.library.recommendation.repository.InteractionLogRepository;
import vn.edu.ptit.library.user.entity.Department;
import vn.edu.ptit.library.user.entity.User;
import vn.edu.ptit.library.user.repository.UserRepository;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Fallback goi y theo do pho bien suy giam thoi gian (Score_Pop) khi ban doc chua co du lieu EASE.
 */
@Service
@RequiredArgsConstructor
public class PopularFallbackService {

    public static final String POPULAR_MODEL_VERSION = "popular-v1";
    private static final int POPULAR_WINDOW_DAYS = 30;
    private static final double TIME_DECAY_GAMMA = 0.5;

    private final InteractionLogRepository interactionLogRepository;
    private final UserRepository userRepository;

    public List<FallbackEntry> getPopularFallback(UUID userId, int limit) {
        if (userId == null || limit <= 0) {
            return List.of();
        }

        User user = userRepository.findById(userId).orElse(null);
        Department dept = user != null ? user.getDepartment() : null;
        Long departmentId = dept != null ? dept.getId() : null;
        String departmentName = (dept != null && StringUtils.hasText(dept.getName())) ? dept.getName().trim() : null;

        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime since = now.minusDays(POPULAR_WINDOW_DAYS);
        List<Object[]> rows = interactionLogRepository.findPopularFallbackDocuments(
                userId, departmentId, since, now, TIME_DECAY_GAMMA, limit);

        if (rows == null || rows.isEmpty()) {
            return List.of();
        }

        List<FallbackEntry> entries = new ArrayList<>(rows.size());
        int rank = 1;
        for (Object[] row : rows) {
            UUID docId = UUID.fromString(row[0].toString());
            double rawScore = row[1] != null ? ((Number) row[1]).doubleValue() : 0.0;
            double roundedScore = Math.round(rawScore * 10000.0) / 10000.0;
            boolean sameDept = row[2] != null && ((Number) row[2]).intValue() == 1;

            entries.add(new FallbackEntry(
                    docId,
                    roundedScore,
                    rank++,
                    buildReason(sameDept, rawScore > 0.0, departmentName),
                    POPULAR_MODEL_VERSION
            ));
        }
        return entries;
    }

    private String buildReason(boolean sameDept, boolean hasRecentScore, String departmentName) {
        if (sameDept && StringUtils.hasText(departmentName)) {
            return hasRecentScore
                    ? "Tài liệu phổ biến thuộc ngành " + departmentName
                    : "Tài liệu gợi ý thuộc ngành " + departmentName;
        }
        return hasRecentScore
                ? "Tài liệu được nhiều bạn đọc quan tâm gần đây"
                : "Tài liệu mới cập nhật trong thư viện";
    }

    public record FallbackEntry(
            UUID documentId,
            Double score,
            Integer rank,
            String reason,
            String modelVersion
    ) {
    }
}
