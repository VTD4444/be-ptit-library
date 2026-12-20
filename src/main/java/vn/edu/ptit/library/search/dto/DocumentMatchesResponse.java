package vn.edu.ptit.library.search.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DocumentMatchesResponse {

    private UUID documentId;
    private String query;
    private String searchMode;
    private boolean booleanQuery;
    private List<String> highlightTerms;
    private List<Match> matches;

    /**
     * Một đoạn khớp: các chunk gối nhau (overlap) đã được gộp thành một khoảng từ thống nhất,
     * nên mỗi vị trí chỉ xuất hiện một lần dù nằm trong vùng gối của hai chunk.
     */
    @Getter
    @Setter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Match {
        private List<UUID> chunkIds;
        private double matchScore;
        private Integer pageNumber;
        private Integer pageEnd;
        private String chapter;
        private String section;
        // Khoảng từ [wordStart, wordEnd) của đoạn trong dòng từ chuẩn của bản số
        private Integer wordStart;
        private Integer wordEnd;
        private String snippet;

        // Vị trí chính xác từng từ/cụm từ khớp (trang, đoạn, câu, toạ độ) để highlight khi đọc
        private List<TextLocationDto> locations;
    }
}
