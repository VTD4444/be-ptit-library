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
public class SmartSearchResponse {

    private String query;

    // TFIDF: TF-IDF + cosine trên Python Worker; KEYWORD_ONLY: Worker không sẵn sàng, dự phòng Full-Text Search
    private String searchMode;
    // Truy vấn có dùng toán tử Boolean (AND, OR, NOT, "cụm từ") để lọc tài liệu
    private boolean booleanQuery;
    private List<String> highlightTerms;
    private List<Item> results;

    @Getter
    @Setter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Item {
        private UUID documentId;
        private String title;
        private String docType;
        private String language;
        private Integer publicationYear;

        // Điểm khớp nội dung (%) = độ tương đồng cosine x 100, làm tròn 1 chữ số thập phân
        private double matchScore;

        // Trích đoạn chứa ngữ cảnh khớp nhất (HTML đã escape, từ khoá bọc trong <mark>)
        private String snippet;

        // Đoạn khớp nhất (các chunk gối nhau đã được gộp) và vị trí của nó
        private UUID digitalCopyId;
        private List<UUID> chunkIds;
        private Integer pageNumber;
        private Integer pageEnd;
        private String chapter;
        private String section;
        private List<TextLocationDto> locations;
    }
}
