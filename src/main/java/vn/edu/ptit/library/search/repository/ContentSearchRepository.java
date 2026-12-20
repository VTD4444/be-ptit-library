package vn.edu.ptit.library.search.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Truy vấn phục vụ tìm kiếm nội dung trên search_document_chunks.
 * Tìm kiếm TF-IDF + định vị chạy ở Python Worker; ở đây chỉ lọc tài liệu, lấy thông tin hiển thị và Full-Text Search dự phòng.
 * SQL dựng động vì các bộ lọc đều là tuỳ chọn.
 */
@Repository
@RequiredArgsConstructor
public class ContentSearchRepository {

    private static final String CHUNK_COLUMNS = """
            c.id AS chunk_id, c.document_id, c.page_number, c.page_end, c.printed_page_label,
            c.chapter, c.section, c.chunk_text, d.title, d.doc_type, d.language, d.publication_year""";

    private static final RowMapper<ChunkRow> CHUNK_ROW_MAPPER = (rs, rowNum) -> new ChunkRow(
            rs.getObject("chunk_id", UUID.class),
            rs.getObject("document_id", UUID.class),
            rs.getString("title"),
            rs.getString("doc_type"),
            rs.getString("language"),
            rs.getObject("publication_year", Integer.class),
            rs.getObject("page_number", Integer.class),
            rs.getObject("page_end", Integer.class),
            rs.getString("printed_page_label"),
            rs.getString("chapter"),
            rs.getString("section"),
            rs.getString("chunk_text"));

    private final NamedParameterJdbcTemplate jdbcTemplate;

    /** Bộ lọc tài liệu; trường null = không lọc theo trường đó. */
    public record DocumentFilter(
            String language,
            String docType,
            Long departmentId,
            String authorName,
            Integer publicationYear) {

        public DocumentFilter(String language, String docType, Long departmentId) {
            this(language, docType, departmentId, null, null);
        }

        public boolean isEmpty() {
            return language == null
                    && docType == null
                    && departmentId == null
                    && authorName == null
                    && publicationYear == null;
        }
    }

    /** Một chunk kèm thông tin tài liệu chứa nó. */
    public record ChunkRow(
            UUID chunkId,
            UUID documentId,
            String title,
            String docType,
            String language,
            Integer publicationYear,
            Integer pageNumber,
            Integer pageEnd,
            String printedPageLabel,
            String chapter,
            String section,
            String chunkText) {
    }

    public record ScoredChunk(ChunkRow chunk, double score) {
    }

    public record DocumentSummary(String title, String docType, String language, Integer publicationYear) {
    }

    /**
     * ID các tài liệu có bản số hiện hành thoả mãn bộ lọc (ngôn ngữ, dạng tài liệu, ngành học, tác giả, năm).
     */
    public List<UUID> findDocumentIds(DocumentFilter filter) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        String sql = "SELECT d.id FROM public.documents d WHERE d.deleted_at IS NULL"
                + " AND EXISTS (SELECT 1 FROM public.digital_copies dc WHERE dc.document_id = d.id AND dc.is_current = true)"
                + documentFilterSql(filter, params);
        return jdbcTemplate.queryForList(sql, params, UUID.class);
    }

    /**
     * Thông tin hiển thị của các tài liệu; bỏ qua tài liệu đã xoá hoặc bản số không còn là bản hiện hành.
     */
    public Map<UUID, DocumentSummary> findDocumentSummaries(Collection<UUID> documentIds, Collection<UUID> digitalCopyIds) {
        if (documentIds.isEmpty()) {
            return Map.of();
        }
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("documentIds", documentIds)
                .addValue("copyIds", digitalCopyIds);
        Map<UUID, DocumentSummary> result = new HashMap<>();
        jdbcTemplate.query("""
                SELECT d.id, d.title, d.doc_type, d.language, d.publication_year
                FROM public.documents d
                WHERE d.id IN (:documentIds) AND d.deleted_at IS NULL
                  AND EXISTS (SELECT 1 FROM public.digital_copies dc
                              WHERE dc.document_id = d.id AND dc.is_current = true AND dc.id IN (:copyIds))
                """, params, rs -> {
            UUID id = rs.getObject("id", UUID.class);
            result.put(id, new DocumentSummary(rs.getString("title"), rs.getString("doc_type"),
                    rs.getString("language"), rs.getObject("publication_year", Integer.class)));
        });
        return result;
    }

    /**
     * Full-Text Search dự phòng khi Python Worker không sẵn sàng. Điểm ts_rank_cd chuẩn hoá 32 nằm trong [0, 1).
     */
    public List<ScoredChunk> searchFullText(String tsQuery, Long configId, UUID documentId, DocumentFilter filter,
                                            boolean bestChunkPerDocument, int limit) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tsq", tsQuery)
                .addValue("limit", limit);
        // Điều kiện WHERE: khớp tsquery, đúng cấu hình chỉ mục đang bật, (tuỳ chọn) một tài liệu, bộ lọc
        StringBuilder where = new StringBuilder(" AND c.fts_tokens @@ to_tsquery('simple', :tsq)");
        if (configId != null) {
            where.append(" AND c.search_config_id = :configId");
            params.addValue("configId", configId);
        } else {
            where.append(" AND c.search_config_id IS NULL");
        }
        if (documentId != null) {
            where.append(" AND c.document_id = :documentId");
            params.addValue("documentId", documentId);
        }
        where.append(documentFilterSql(filter, params));

        String ranked = """
                SELECT %s, ts_rank_cd(c.fts_tokens, to_tsquery('simple', :tsq), 32) AS score
                FROM public.search_document_chunks c
                JOIN public.documents d ON d.id = c.document_id AND d.deleted_at IS NULL
                JOIN public.digital_copies dc ON dc.id = c.digital_copy_id AND dc.is_current = true
                WHERE 1 = 1%s
                """.formatted(CHUNK_COLUMNS, where);
        // bestChunkPerDocument: mỗi tài liệu chỉ giữ chunk điểm cao nhất (DISTINCT ON), rồi xếp lại theo điểm
        String sql = bestChunkPerDocument
                ? "SELECT * FROM (SELECT DISTINCT ON (r.document_id) * FROM (" + ranked + ") r"
                  + " ORDER BY r.document_id, r.score DESC) b ORDER BY b.score DESC LIMIT :limit"
                : "SELECT * FROM (" + ranked + ") r ORDER BY r.score DESC LIMIT :limit";

        return jdbcTemplate.query(sql, params,
                (rs, rowNum) -> new ScoredChunk(CHUNK_ROW_MAPPER.mapRow(rs, rowNum), rs.getDouble("score")));
    }

    /** Phần SQL " AND ..." của bộ lọc tài liệu (bảng documents đặt bí danh d); thêm tham số vào params. */
    private static String documentFilterSql(DocumentFilter filter, MapSqlParameterSource params) {
        if (filter == null) {
            return "";
        }
        StringBuilder sql = new StringBuilder();
        if (filter.language() != null) {
            sql.append(" AND lower(d.language) = lower(:language)");
            params.addValue("language", filter.language());
        }
        if (filter.docType() != null) {
            sql.append(" AND lower(d.doc_type) = lower(:docType)");
            params.addValue("docType", filter.docType());
        }
        if (filter.departmentId() != null) {
            sql.append(" AND EXISTS (SELECT 1 FROM public.document_departments dd"
                    + " WHERE dd.document_id = d.id AND dd.department_id = :departmentId)");
            params.addValue("departmentId", filter.departmentId());
        }
        if (filter.authorName() != null) {
            sql.append(" AND EXISTS (SELECT 1 FROM public.document_authors da"
                    + " JOIN public.authors a ON a.id = da.author_id"
                    + " WHERE da.document_id = d.id AND lower(a.name) LIKE lower(:authorNamePattern))");
            params.addValue("authorNamePattern", "%" + filter.authorName().trim() + "%");
        }
        if (filter.publicationYear() != null) {
            sql.append(" AND d.publication_year = :publicationYear");
            params.addValue("publicationYear", filter.publicationYear());
        }
        return sql.toString();
    }
}
