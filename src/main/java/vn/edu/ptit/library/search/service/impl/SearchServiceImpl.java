package vn.edu.ptit.library.search.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import vn.edu.ptit.library.catalog.entity.PhysicalCopy;
import vn.edu.ptit.library.catalog.repository.DocumentRepository;
import vn.edu.ptit.library.catalog.repository.PhysicalCopyRepository;
import vn.edu.ptit.library.common.exception.AppException;
import vn.edu.ptit.library.common.exception.ErrorCode;
import vn.edu.ptit.library.common.util.SecurityUtils;
import vn.edu.ptit.library.indexing.service.IndexingJobService;
import vn.edu.ptit.library.integration.python.PythonWorkerClient;
import vn.edu.ptit.library.integration.python.dto.TfidfSearchRequest;
import vn.edu.ptit.library.integration.python.dto.TfidfSearchResponse;
import vn.edu.ptit.library.search.dto.ContentSearchRequest;
import vn.edu.ptit.library.search.dto.ContentSearchResultDto;
import vn.edu.ptit.library.search.dto.DocumentMatchesResponse;
import vn.edu.ptit.library.search.dto.SmartSearchRequest;
import vn.edu.ptit.library.search.dto.SmartSearchResponse;
import vn.edu.ptit.library.search.dto.TextLocationDto;
import vn.edu.ptit.library.search.entity.SearchVectorConfig;
import vn.edu.ptit.library.search.repository.ContentSearchRepository;
import vn.edu.ptit.library.search.repository.ContentSearchRepository.DocumentFilter;
import vn.edu.ptit.library.search.repository.ContentSearchRepository.DocumentSummary;
import vn.edu.ptit.library.search.repository.ContentSearchRepository.ScoredChunk;
import vn.edu.ptit.library.search.repository.SearchVectorConfigRepository;
import vn.edu.ptit.library.search.service.SearchService;
import vn.edu.ptit.library.search.util.SearchTextUtils;
import vn.edu.ptit.library.user.entity.User;
import vn.edu.ptit.library.user.repository.UserRepository;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

@Slf4j
@Service
@RequiredArgsConstructor
public class SearchServiceImpl implements SearchService {

    private static final String MODE_TFIDF = "TFIDF";
    private static final String MODE_KEYWORD_ONLY = "KEYWORD_ONLY";
    private static final Set<String> WORKER_SEARCH_MODES = Set.of("tfidf", "vector", "hybrid");
    // Trích đoạn Python trả về đã được cắt quanh vùng khớp; ở đây chỉ escape + bọc <mark>
    private static final int SNIPPET_MAX_CHARS = 1000;
    private static final int FALLBACK_SNIPPET_CHARS = 300;
    private static final int MAX_MATCHES_PER_DOCUMENT = 50;
    private static final int MAX_LOCATIONS_PER_RESULT = 5;
    private static final int MAX_LOCATIONS_PER_MATCH = 50;

    private final SearchVectorConfigRepository configRepository;
    private final PhysicalCopyRepository physicalCopyRepository;
    private final PythonWorkerClient pythonWorkerClient;
    private final IndexingJobService indexingJobService;
    private final UserRepository userRepository;
    private final ContentSearchRepository contentSearchRepository;
    private final DocumentRepository documentRepository;
    private final Executor taskExecutor;

    // Ngưỡng cosine TF-IDF tối thiểu để coi là khớp
    @Value("${app.search.min-score:0.05}")
    private double minScore;

    /**
     * Một đoạn văn bản khớp: từ Python Worker (các chunk gối nhau đã gộp, có vị trí chính xác)
     * hoặc từ Full-Text Search dự phòng (một chunk, chỉ biết trang).
     */
    private record Passage(UUID documentId, DocumentSummary document, UUID digitalCopyId, List<UUID> chunkIds,
                           double score, Integer pageStart, Integer pageEnd, String chapter, String section,
                           Integer wordStart, Integer wordEnd, String snippet, List<String> highlightTerms,
                           List<TextLocationDto> locations) {
    }

    /** Kết quả xếp hạng: các đoạn khớp, chế độ thực sự đã dùng, truy vấn có phải Boolean không. */
    private record Ranking(List<Passage> passages, String mode, boolean booleanQuery) {
    }

    @Override
    public List<ContentSearchResultDto> searchContent(ContentSearchRequest request) {
        String query = SearchTextUtils.normalize(request.getQuery());
        // bestPerDocument = true: mỗi tài liệu chỉ lấy đoạn khớp nhất, tránh nhiều thẻ cùng một tài liệu
        List<Passage> results = rank(query, SearchTextUtils.extractTerms(query), null, null, true,
                request.getLimit(), MAX_LOCATIONS_PER_RESULT, request.getSearchMode()).passages();

        // Tính maxScore để ghi nhận lịch sử và phát hiện truy vấn không kết quả (Mục 2.4 & 2.5)
        logSearch(request.getQuery(), results.isEmpty() ? 0.0 : results.get(0).score(), results.size());

        return results.stream().map(this::toContentResult).toList();
    }

    /** Kết quả tìm kiếm nội dung kèm số bản giấy còn mượn được và vị trí kệ của bản đầu tiên. */
    private ContentSearchResultDto toContentResult(Passage passage) {
        List<PhysicalCopy> copies = physicalCopyRepository.findAvailableBorrowableCopiesByDocumentId(passage.documentId());
        String shelfLocation = copies.isEmpty() ? null : copies.get(0).getShelfLocation();

        return ContentSearchResultDto.builder()
                .documentId(passage.documentId())
                .documentTitle(passage.document().title())
                .chunkId(passage.chunkIds().isEmpty() ? null : passage.chunkIds().get(0))
                .chunkText(passage.snippet())
                .pageNumber(passage.pageStart())
                .chapter(passage.chapter())
                .section(passage.section())
                .relevanceScore(passage.score())
                .availablePhysicalCopies(copies.size())
                .shelfLocation(shelfLocation)
                .build();
    }

    @Override
    public SmartSearchResponse smartSearch(SmartSearchRequest request) {
        String query = SearchTextUtils.normalize(request.getQuery());
        if (query.isEmpty()) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Câu truy vấn không được để trống");
        }
        List<String> terms = SearchTextUtils.extractTerms(query);
        // Bộ lọc theo thuộc tính tài liệu (trường trống = không lọc)
        DocumentFilter filter = new DocumentFilter(
                blankToNull(request.getLanguage()),
                blankToNull(request.getDocType()),
                request.getDepartmentId(),
                blankToNull(request.getAuthorName()),
                request.getPublicationYear());

        Ranking ranking = rank(query, terms, null, filter, true, request.getLimit(), MAX_LOCATIONS_PER_RESULT,
                request.getSearchMode());
        List<Passage> hits = ranking.passages();
        logSearch(query, hits.isEmpty() ? 0.0 : hits.get(0).score(), hits.size());

        return SmartSearchResponse.builder()
                .query(query)
                .searchMode(ranking.mode())
                .booleanQuery(ranking.booleanQuery())
                .highlightTerms(terms)
                .results(hits.stream().map(hit -> toSmartItem(hit, terms)).toList())
                .build();
    }

    private static SmartSearchResponse.Item toSmartItem(Passage hit, List<String> terms) {
        return SmartSearchResponse.Item.builder()
                .documentId(hit.documentId())
                .title(hit.document().title())
                .docType(hit.document().docType())
                .language(hit.document().language())
                .publicationYear(hit.document().publicationYear())
                .matchScore(toPercent(hit.score()))
                .snippet(snippetHtml(hit, terms))
                .digitalCopyId(hit.digitalCopyId())
                .chunkIds(hit.chunkIds())
                .pageNumber(hit.pageStart())
                .pageEnd(hit.pageEnd())
                .chapter(hit.chapter())
                .section(hit.section())
                .locations(hit.locations())
                .build();
    }

    @Override
    public DocumentMatchesResponse findMatches(UUID documentId, String rawQuery, int limit, String searchMode) {
        String query = SearchTextUtils.normalize(rawQuery);
        if (query.isEmpty()) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Nội dung tìm kiếm không được để trống");
        }
        if (!documentRepository.existsById(documentId)) {
            throw new AppException(ErrorCode.DOCUMENT_NOT_FOUND);
        }
        List<String> terms = SearchTextUtils.extractTerms(query);
        // Trong một tài liệu: lấy mọi đoạn khớp (không gộp theo tài liệu), số đoạn kẹp trong [1, 50]
        int matchLimit = Math.max(1, Math.min(limit, MAX_MATCHES_PER_DOCUMENT));
        Ranking ranking = rank(query, terms, documentId, null, false, matchLimit, MAX_LOCATIONS_PER_MATCH, searchMode);

        return DocumentMatchesResponse.builder()
                .documentId(documentId)
                .query(query)
                .searchMode(ranking.mode())
                .booleanQuery(ranking.booleanQuery())
                .highlightTerms(terms)
                .matches(ranking.passages().stream().map(hit -> toMatch(hit, terms)).toList())
                .build();
    }

    private static DocumentMatchesResponse.Match toMatch(Passage hit, List<String> terms) {
        return DocumentMatchesResponse.Match.builder()
                .chunkIds(hit.chunkIds())
                .matchScore(toPercent(hit.score()))
                .pageNumber(hit.pageStart())
                .pageEnd(hit.pageEnd())
                .chapter(hit.chapter())
                .section(hit.section())
                .wordStart(hit.wordStart())
                .wordEnd(hit.wordEnd())
                .snippet(snippetHtml(hit, terms))
                .locations(hit.locations())
                .build();
    }

    /**
     * Tìm trên Python Worker (Boolean + TF-IDF/vector/hybrid + gộp chunk + định vị); Worker lỗi thì dự phòng Full-Text Search.
     */
    private Ranking rank(String query, List<String> terms, UUID documentId, DocumentFilter filter,
                         boolean bestPerDocument, int limit, int maxLocations, String rawSearchMode) {
        String searchMode = normalizeSearchMode(rawSearchMode);

        // Phạm vi tìm: một tài liệu, các tài liệu qua bộ lọc, hoặc null = toàn kho
        Collection<UUID> allowedDocuments = null;
        if (documentId != null) {
            allowedDocuments = List.of(documentId);
        } else if (filter != null && !filter.isEmpty()) {
            allowedDocuments = contentSearchRepository.findDocumentIds(filter);
            if (allowedDocuments.isEmpty()) {
                return new Ranking(List.of(), MODE_TFIDF, false);
            }
        }

        TfidfSearchResponse response;
        try {
            response = pythonWorkerClient.searchTfidf(TfidfSearchRequest.builder()
                    .query(query)
                    .limit(limit)
                    .bestPerDocument(bestPerDocument)
                    .documentIds(allowedDocuments)
                    .minScore(minScore)
                    .maxLocations(maxLocations)
                    .searchMode(searchMode)
                    .build());
        } catch (Exception ex) {
            log.warn("Khong tim kiem duoc tren Python Worker, du phong Full-Text Search: {}", ex.getMessage());
            return rankByFullText(terms, documentId, filter, bestPerDocument, limit);
        }

        // Worker trả rỗng/thiếu trường: coi như không có đoạn nào, chế độ TFIDF
        List<TfidfSearchResponse.Passage> passages = response != null && response.getPassages() != null
                ? response.getPassages() : List.of();
        String mode = response != null && response.getSearchMode() != null ? response.getSearchMode() : MODE_TFIDF;
        return new Ranking(toPassagesWithRetry(passages), mode, response != null && response.isBooleanQuery());
    }

    /** null khi không chỉ định (Worker tự chọn chế độ mặc định); chỉ nhận tfidf / vector / hybrid. */
    private static String normalizeSearchMode(String raw) {
        String mode = blankToNull(raw);
        if (mode == null) {
            return null;
        }
        mode = mode.toLowerCase(Locale.ROOT);
        if (!WORKER_SEARCH_MODES.contains(mode)) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "searchMode chỉ nhận tfidf, vector hoặc hybrid");
        }
        return mode;
    }

    /**
     * Worker đã trả kết quả nên lỗi ở đây là lỗi DB, không dự phòng sang Full-Text Search (sẽ mất vị trí highlight).
     * Kết nối hỏng đã bị pool loại bỏ nên thử lại một lần sẽ lấy kết nối mới.
     */
    private List<Passage> toPassagesWithRetry(List<TfidfSearchResponse.Passage> passages) {
        try {
            return toPassages(passages);
        } catch (DataAccessException ex) {
            log.warn("Loi DB khi doc thong tin tai lieu, thu lai mot lan: {}", ex.getMostSpecificCause().getMessage());
            return toPassages(passages);
        }
    }

    /** Dự phòng khi Worker lỗi: Full-Text Search của PostgreSQL trên các chunk (chỉ biết trang). */
    private Ranking rankByFullText(List<String> terms, UUID documentId, DocumentFilter filter,
                                   boolean bestPerDocument, int limit) {
        String tsQuery = SearchTextUtils.toTsQuery(terms);
        if (tsQuery == null) {
            return new Ranking(List.of(), MODE_KEYWORD_ONLY, false);
        }
        Long configId = configRepository.findByIsActiveTrue().map(SearchVectorConfig::getId).orElse(null);
        List<ScoredChunk> chunks = contentSearchRepository.searchFullText(
                tsQuery, configId, documentId, filter, bestPerDocument, limit);
        return new Ranking(chunks.stream().map(SearchServiceImpl::fromChunk).toList(), MODE_KEYWORD_ONLY, false);
    }

    private List<Passage> toPassages(List<TfidfSearchResponse.Passage> passages) {
        // Chỉ giữ đoạn của tài liệu chưa bị xoá và bản số vẫn là bản hiện hành (mô hình có thể cũ hơn DB)
        Map<UUID, DocumentSummary> documents = contentSearchRepository.findDocumentSummaries(
                passages.stream().map(TfidfSearchResponse.Passage::getDocumentId).distinct().toList(),
                passages.stream().map(TfidfSearchResponse.Passage::getDigitalCopyId).distinct().toList());
        return passages.stream()
                .filter(p -> documents.containsKey(p.getDocumentId()))
                .map(p -> new Passage(p.getDocumentId(), documents.get(p.getDocumentId()), p.getDigitalCopyId(),
                        nullToEmpty(p.getChunkIds()), p.getScore(), p.getPageStart(), p.getPageEnd(),
                        p.getChapter(), p.getSection(), p.getWordStart(), p.getWordEnd(), p.getSnippet(),
                        nullToEmpty(p.getHighlightTerms()), nullToEmpty(p.getLocations())))
                .toList();
    }

    /** Chunk từ Full-Text Search -> Passage (không có bản số, vị trí từ và vùng highlight). */
    private static Passage fromChunk(ScoredChunk hit) {
        var chunk = hit.chunk();
        var document = new DocumentSummary(chunk.title(), chunk.docType(), chunk.language(), chunk.publicationYear());
        return new Passage(chunk.documentId(), document, null, List.of(chunk.chunkId()), hit.score(),
                chunk.pageNumber(), chunk.pageEnd(), chunk.chapter(), chunk.section(),
                null, null, chunk.chunkText(), List.of(), List.of());
    }

    private static String snippetHtml(Passage passage, List<String> queryTerms) {
        // Ưu tiên âm tiết thực sự khớp do Python định vị (đã qua tách từ, đồng nghĩa); dự phòng là từ của truy vấn
        List<String> terms = passage.highlightTerms().isEmpty() ? queryTerms : passage.highlightTerms();
        int maxChars = passage.wordStart() != null ? SNIPPET_MAX_CHARS : FALLBACK_SNIPPET_CHARS;
        return SearchTextUtils.buildSnippet(passage.snippet(), terms, maxChars);
    }

    /**
     * Ghi nhật ký tìm kiếm ở luồng nền: người dùng không phải chờ thêm 2 lượt đi về DB (tra khoa + ghi job).
     * SecurityContext không sang được luồng khác nên lấy id người dùng trước.
     */
    private void logSearch(String query, Double maxScore, int resultCount) {
        UUID currentUserId = SecurityUtils.getCurrentUserDetails().map(u -> u.getId()).orElse(null);
        try {
            taskExecutor.execute(() -> {
                Long departmentId = null;
                if (currentUserId != null) {
                    departmentId = userRepository.findById(currentUserId)
                            .map(User::getDepartment)
                            .map(d -> d.getId())
                            .orElse(null);
                }
                indexingJobService.enqueueSearchLogJob(currentUserId, departmentId, query, maxScore, resultCount);
            });
        } catch (RejectedExecutionException ex) {
            // Hàng đợi đầy: bỏ qua một bản ghi nhật ký, không làm hỏng kết quả tìm kiếm
            log.warn("Bo qua ghi nhat ky tim kiem vi hang doi luong nen day: {}", ex.getMessage());
        }
    }

    private static <T> List<T> nullToEmpty(List<T> list) {
        return list != null ? list : List.of();
    }

    /** Điểm [0, 1] -> phần trăm, làm tròn 1 chữ số thập phân. */
    private static double toPercent(double score) {
        return Math.round(Math.min(1.0, Math.max(0.0, score)) * 1000) / 10.0;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
