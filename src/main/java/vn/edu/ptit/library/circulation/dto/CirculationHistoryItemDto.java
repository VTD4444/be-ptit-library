package vn.edu.ptit.library.circulation.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CirculationHistoryItemDto {

    private Long circulationId;
    private UUID documentId;
    private String documentTitle;
    private String barcode;
    private String callNumber;
    private String shelfLocation;
    private UUID userId;
    private String userCode;
    private String userFullName;
    private String userEmail;
    private OffsetDateTime borrowDate;
    private OffsetDateTime dueDate;
    private OffsetDateTime returnDate;
    private String borrowNote;
    private String returnNote;
    private int renewalsCount;
    private String status;
    private long fineAmount;
    private List<FineItemDto> fines;
}
