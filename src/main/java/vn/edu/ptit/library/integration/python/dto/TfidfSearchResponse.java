package vn.edu.ptit.library.integration.python.dto;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import vn.edu.ptit.library.search.dto.TextLocationDto;

import java.util.List;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class TfidfSearchResponse {

    private boolean booleanQuery;
    // Chế độ worker thực sự đã dùng: TFIDF | VECTOR | HYBRID
    private String searchMode;
    // Sắp xếp theo điểm giảm dần
    private List<Passage> passages;
    private int indexedChunks;

    /**
     * Đoạn văn bản thống nhất: các chunk gối nhau cùng khớp được gộp lại thành một khoảng từ [wordStart, wordEnd).
     */
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Passage {
        private UUID documentId;
        private UUID digitalCopyId;
        private List<UUID> chunkIds;
        // Điểm cao nhất trong các chunk của đoạn, trong [0, 1]: cosine (tfidf, vector) hoặc RRF đã chuẩn hoá (hybrid)
        private double score;
        private Integer wordStart;
        private Integer wordEnd;
        private Integer pageStart;
        private Integer pageEnd;
        private String chapter;
        private String section;
        // Văn bản thuần (chưa escape) quanh vùng khớp
        private String snippet;
        private List<TextLocationDto> locations;
        // Các âm tiết thực sự khớp trong văn bản, dùng để bọc <mark> cho trích đoạn
        private List<String> highlightTerms;
    }
}
