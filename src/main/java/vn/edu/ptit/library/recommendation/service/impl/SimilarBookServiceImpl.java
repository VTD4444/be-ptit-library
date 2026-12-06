package vn.edu.ptit.library.recommendation.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import vn.edu.ptit.library.catalog.entity.Document;
import vn.edu.ptit.library.catalog.entity.DocumentAuthor;
import vn.edu.ptit.library.catalog.repository.DigitalCopyRepository;
import vn.edu.ptit.library.catalog.repository.DocumentAuthorRepository;
import vn.edu.ptit.library.catalog.repository.DocumentRepository;
import vn.edu.ptit.library.catalog.repository.PhysicalCopyRepository;
import vn.edu.ptit.library.common.exception.AppException;
import vn.edu.ptit.library.common.exception.ErrorCode;
import vn.edu.ptit.library.config.CacheConfig;
import vn.edu.ptit.library.integration.python.PythonWorkerClient;
import vn.edu.ptit.library.integration.python.dto.SimilarRebuildRequest;
import vn.edu.ptit.library.integration.python.dto.SimilarRebuildResponse;
import vn.edu.ptit.library.recommendation.dto.SimilarDocumentDto;
import vn.edu.ptit.library.recommendation.service.SimilarBookService;
import vn.edu.ptit.library.search.entity.DocumentSimilarity;
import vn.edu.ptit.library.search.repository.DocumentSimilarityRepository;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class SimilarBookServiceImpl implements SimilarBookService {

    private static final int MIN_LIMIT = 1;
    private static final int MAX_LIMIT = 20;
    private static final String COVER_URL_KEY = "coverUrl";

    private final DocumentRepository documentRepository;
    private final DocumentSimilarityRepository documentSimilarityRepository;
    private final DocumentAuthorRepository documentAuthorRepository;
    private final PhysicalCopyRepository physicalCopyRepository;
    private final DigitalCopyRepository digitalCopyRepository;
    private final PythonWorkerClient pythonWorkerClient;

    @Value("${app.recommendation.similar-min-score:0.05}")
    private double minScore;

    @Value("${app.recommendation.similar-model-version:tfidf-v1}")
    private String modelVersion;

    @Value("${app.recommendation.similar-top-k:20}")
    private int topK;

    @Override
    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.SIMILAR_BOOKS, key = "#documentId.toString() + ':' + #limit")
    public List<SimilarDocumentDto> getSimilarBooks(UUID documentId, int limit) {
        if (!documentRepository.existsById(documentId)) {
            throw new AppException(ErrorCode.DOCUMENT_NOT_FOUND, "Không tìm thấy tài liệu với id: " + documentId);
        }

        int safeLimit = Math.max(MIN_LIMIT, Math.min(limit, MAX_LIMIT));
        List<DocumentSimilarity> rows = documentSimilarityRepository.findSimilarDocuments(
                documentId, modelVersion, minScore, PageRequest.of(0, safeLimit));
        if (rows.isEmpty()) {
            return List.of();
        }

        List<UUID> targetIds = rows.stream()
                .map(row -> row.getDocumentB().getId())
                .distinct()
                .toList();

        // Batch-load tac gia, so ban giay va ban so de tranh N+1 (co dinh 3 truy van thay vi 4*N)
        Map<UUID, List<String>> authorsByDoc = new HashMap<>();
        for (DocumentAuthor da : documentAuthorRepository.findByDocumentIdInWithAuthor(targetIds)) {
            if (da.getAuthor() != null && da.getAuthor().getName() != null) {
                authorsByDoc.computeIfAbsent(da.getId().getDocumentId(), k -> new ArrayList<>())
                        .add(da.getAuthor().getName());
            }
        }

        Map<UUID, long[]> copiesByDoc = new HashMap<>();
        for (Object[] countRow : physicalCopyRepository.countCopiesByDocumentIds(targetIds)) {
            UUID docId = (UUID) countRow[0];
            long total = countRow[1] != null ? ((Number) countRow[1]).longValue() : 0L;
            long available = countRow[2] != null ? ((Number) countRow[2]).longValue() : 0L;
            copiesByDoc.put(docId, new long[]{total, available});
        }

        Set<UUID> docsWithDigital = new HashSet<>(
                digitalCopyRepository.findDocumentIdsWithCurrentDigitalCopy(targetIds));

        return rows.stream()
                .map(similarity -> {
                    Document target = similarity.getDocumentB();
                    UUID targetId = target.getId();
                    long[] counts = copiesByDoc.getOrDefault(targetId, new long[]{0L, 0L});
                    return SimilarDocumentDto.builder()
                            .documentId(targetId)
                            .title(target.getTitle())
                            .authors(authorsByDoc.getOrDefault(targetId, List.of()))
                            .coverUrl(resolveCoverUrl(target))
                            .abstractText(target.getAbstractText())
                            .docType(target.getDocType())
                            .classificationNumber(target.getClassificationNumber())
                            .publicationYear(target.getPublicationYear())
                            .totalPhysicalCopies(counts[0])
                            .availablePhysicalCopies(counts[1])
                            .hasDigitalCopy(docsWithDigital.contains(targetId))
                            .similarityScore(similarity.getSimScore() != null ? similarity.getSimScore() : 0.0)
                            .modelVersion(similarity.getId() != null ? similarity.getId().getModelVersion() : modelVersion)
                            .source(similarity.getSource())
                            .build();
                })
                .toList();
    }

    @Override
    @CacheEvict(cacheNames = CacheConfig.SIMILAR_BOOKS, allEntries = true)
    public SimilarRebuildResponse rebuildSimilarBooks() {
        SimilarRebuildRequest request = SimilarRebuildRequest.builder()
                .modelVersion(modelVersion)
                .minScore(minScore)
                .topK(topK)
                .build();
        return pythonWorkerClient.rebuildSimilarBooks(request);
    }

    private String resolveCoverUrl(Document doc) {
        if (StringUtils.hasText(doc.getCoverUrl())) {
            return doc.getCoverUrl();
        }
        if (doc.getMetadata() == null) {
            return null;
        }
        Object cover = doc.getMetadata().get(COVER_URL_KEY);
        return cover != null ? cover.toString() : null;
    }
}
