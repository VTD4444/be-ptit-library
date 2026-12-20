package vn.edu.ptit.library.circulation.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Một lượt đặt trước của bạn đọc đang đăng nhập (GET /api/users/me/holds).
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MyHoldItemDto {

    private Long holdId;
    private UUID documentId;
    private String documentTitle;
    private String docType;
    private Integer publicationYear;
    private String coverUrl;

    /** WAITING, READY_FOR_PICKUP, FULFILLED, EXPIRED, CANCELLED. */
    private String status;
    /** Vị trí trong hàng chờ; chỉ có ý nghĩa khi status = WAITING. */
    private Integer queuePosition;
    private OffsetDateTime requestDate;
    /** Ngày dự kiến có sách (chỉ tính cho WAITING). */
    private OffsetDateTime estimatedAvailableDate;

    /** Thời điểm sách được giữ cho bạn đọc và hạn cuối đến nhận (READY_FOR_PICKUP). */
    private OffsetDateTime readyDate;
    private OffsetDateTime pickupDeadline;
    /** Bản sách đang được giữ (READY_FOR_PICKUP). */
    private String barcode;
    private String callNumber;
    private String shelfLocation;

    private String cancelReason;
}
