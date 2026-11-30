package vn.edu.ptit.library.recommendation.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import vn.edu.ptit.library.recommendation.entity.InteractionLog;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface InteractionLogRepository extends JpaRepository<InteractionLog, UUID> {

    boolean existsByUserIdAndDocumentIdAndEventTypeAndCreatedAtAfter(
            UUID userId,
            UUID documentId,
            String eventType,
            OffsetDateTime after
    );

    Optional<InteractionLog> findFirstByUserIdAndDocumentIdAndEventTypeOrderByCreatedAtDesc(
            UUID userId,
            UUID documentId,
            String eventType
    );

    @Modifying
    void deleteByUserIdAndDocumentIdAndEventType(UUID userId, UUID documentId, String eventType);

    @Query("SELECT DISTINCT il.document.id FROM InteractionLog il WHERE il.user.id = :userId AND il.implicitWeight >= :minWeight")
    List<UUID> findPositiveDocumentIdsByUserId(@Param("userId") UUID userId, @Param("minWeight") double minWeight);

    /**
     * Tinh diem pho bien suy giam theo thoi gian trong cua so ngay gan nhat,
     * uu tien tai lieu cung nganh (department_id), loc chi lay sach con kha dung va loai sach user dang muon.
     */
    @Query(value = """
            WITH pop_scores AS (
                SELECT
                    il.document_id,
                    SUM(
                        il.implicit_weight
                        / POWER(1.0 + GREATEST(EXTRACT(EPOCH FROM (CAST(:nowTs AS timestamptz) - il.created_at)) / 86400.0, 0.0), :gamma)
                    ) AS pop_score
                FROM public.interaction_logs il
                WHERE il.created_at >= CAST(:sinceTs AS timestamptz)
                GROUP BY il.document_id
            )
            SELECT
                d.id::text AS document_id,
                COALESCE(ps.pop_score, 0.0) AS pop_score,
                CASE
                    WHEN CAST(:departmentId AS bigint) IS NOT NULL AND EXISTS (
                        SELECT 1 FROM public.document_departments dd
                        WHERE dd.document_id = d.id AND dd.department_id = CAST(:departmentId AS bigint)
                    ) THEN 1
                    ELSE 0
                END AS same_dept
            FROM public.documents d
            LEFT JOIN pop_scores ps ON ps.document_id = d.id
            WHERE d.deleted_at IS NULL
              AND (
                  EXISTS (
                      SELECT 1 FROM public.physical_copies pc
                      WHERE pc.document_id = d.id AND pc.deleted_at IS NULL AND pc.status = 'AVAILABLE'
                  )
                  OR EXISTS (
                      SELECT 1 FROM public.digital_copies dc
                      WHERE dc.document_id = d.id AND dc.is_current = true AND dc.processing_status = 'INDEXED'
                  )
              )
              AND NOT EXISTS (
                  SELECT 1 FROM public.circulation c
                  JOIN public.physical_copies pc2 ON pc2.id = c.physical_copy_id
                  WHERE c.user_id = CAST(:userId AS uuid)
                    AND c.return_date IS NULL
                    AND pc2.document_id = d.id
              )
            ORDER BY
                same_dept DESC,
                pop_score DESC,
                d.publication_year DESC NULLS LAST,
                d.created_at DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<Object[]> findPopularFallbackDocuments(
            @Param("userId") UUID userId,
            @Param("departmentId") Long departmentId,
            @Param("sinceTs") OffsetDateTime sinceTs,
            @Param("nowTs") OffsetDateTime nowTs,
            @Param("gamma") double gamma,
            @Param("limit") int limit
    );
}
