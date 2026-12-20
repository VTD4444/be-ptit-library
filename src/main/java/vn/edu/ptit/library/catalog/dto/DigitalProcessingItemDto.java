package vn.edu.ptit.library.catalog.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Một bản số PDF kèm tiến trình bóc tách gần nhất (GET /api/admin/digital-copies).
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DigitalProcessingItemDto {

    private UUID digitalCopyId;
    private UUID documentId;
    private String documentTitle;
    private String fileName;
    private Long fileSize;
    private String version;
    private Boolean isCurrent;
    private Integer pageCount;
    private Double extractionQuality;
    /** PENDING, PROCESSING, INDEXED, LOW_QUALITY, FAILED */
    private String processingStatus;
    private OffsetDateTime uploadedAt;
    private String uploadedBy;

    /** Tiến trình bóc tách gần nhất (null nếu bản số được nạp ngoài hệ thống hàng đợi). */
    private Long jobId;
    private String jobStatus;
    private Integer attempts;
    private String errorMessage;
    private OffsetDateTime startedAt;
    private OffsetDateTime finishedAt;
}
