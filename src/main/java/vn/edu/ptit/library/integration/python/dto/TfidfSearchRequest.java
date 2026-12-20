package vn.edu.ptit.library.integration.python.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.Collection;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TfidfSearchRequest {

    // Câu hỏi / đoạn văn, hoặc truy vấn Boolean: AND, OR, NOT, "cụm từ", ( )
    private String query;
    private int limit;

    // true: mỗi tài liệu chỉ lấy đoạn khớp nhất; false: tất cả đoạn khớp (vị trí trong một tài liệu)
    private boolean bestPerDocument;

    // null => tìm trên toàn kho; có giá trị => chỉ tìm trong những tài liệu này
    private Collection<UUID> documentIds;

    private double minScore;
    private int maxLocations;

    // tfidf | vector | hybrid; null => dùng SEARCH_MODE của worker
    private String searchMode;
}
