package vn.edu.ptit.library.circulation.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.edu.ptit.library.circulation.dto.BorrowRequestDto;
import vn.edu.ptit.library.circulation.dto.BorrowResponseDto;
import vn.edu.ptit.library.circulation.dto.CirculationHistoryItemDto;
import vn.edu.ptit.library.circulation.dto.CopyLookupDto;
import vn.edu.ptit.library.circulation.dto.RenewRequestDto;
import vn.edu.ptit.library.circulation.dto.RenewResponseDto;
import vn.edu.ptit.library.circulation.dto.ReturnRequestDto;
import vn.edu.ptit.library.circulation.dto.ReturnResponseDto;
import vn.edu.ptit.library.circulation.service.CirculationService;
import vn.edu.ptit.library.common.dto.ApiResponse;
import vn.edu.ptit.library.common.dto.PageResponse;
import vn.edu.ptit.library.common.dto.PaginationRequest;

import java.time.LocalDate;
import java.util.UUID;

@RestController
@RequestMapping("/api/circulation")
@RequiredArgsConstructor
@Tag(name = "Circulation", description = "Nghiep vu luu thong tai quay: Muon sach, Tra sach, Gia han")
public class CirculationController {

    private final CirculationService circulationService;

    @GetMapping("/copies/{barcode}")
    @PreAuthorize("hasAnyRole('LIBRARIAN', 'ADMIN')")
    @Operation(
            summary = "Tra cuu ban sach theo ma vach tai quay (Librarian, Admin)",
            description = "Tra ve nhan de, tac gia, trang thai ban sach, luot muon dang mo (kem so ngay qua han, "
                    + "phi du kien) va luot dat truoc dang giu ban sach (neu co)."
    )
    public ApiResponse<CopyLookupDto> lookupCopy(@PathVariable("barcode") String barcode) {
        return ApiResponse.success(circulationService.lookupCopy(barcode));
    }

    @PostMapping("/borrow")
    @PreAuthorize("hasAnyRole('LIBRARIAN', 'ADMIN')")
    @Operation(
            summary = "Cho muon sach tai quay (Librarian, Admin)",
            description = "Truyen ma ban doc (userCode) va danh sach ma vach sach (barcodes). "
                    + "Tra ve trang thai muon, han tra cho tung cuon va canh bao neu muon qua so luong quy dinh."
    )
    public ApiResponse<BorrowResponseDto> borrowBooks(@Valid @RequestBody BorrowRequestDto request) {
        return ApiResponse.success("Lap phieu muon sach thanh cong", circulationService.borrowBooks(request));
    }

    @PostMapping("/return")
    @PreAuthorize("hasAnyRole('LIBRARIAN', 'ADMIN')")
    @Operation(
            summary = "Nhan tra sach tai quay (Librarian, Admin)",
            description = "Truyen ma vach cuon sach (barcode) va tinh trang sach luc tra (NORMAL, DAMAGED, LOST). "
                    + "Tra ve so ngay qua han, phi phat phat sinh va trang thai sach duoc cap nhat."
    )
    public ApiResponse<ReturnResponseDto> returnBook(@Valid @RequestBody ReturnRequestDto request) {
        return ApiResponse.success("Ghi nhan tra sach thanh cong", circulationService.returnBook(request));
    }

    @PostMapping("/renew")
    @PreAuthorize("hasAnyRole('READER', 'LIBRARIAN', 'ADMIN')")
    @Operation(
            summary = "Gia han tai lieu dang muon (Reader, Librarian, Admin)",
            description = "Truyen ma vach cua sach (barcode) hoac ID luot muon (circulationId). "
                    + "Tra ve han tra moi va trang thai gia han (SUCCESS hoac EXCEEDED_MAX_RENEWALS)."
    )
    public ApiResponse<RenewResponseDto> renewLoan(@Valid @RequestBody RenewRequestDto request) {
        RenewResponseDto response = circulationService.renewLoan(request);
        return ApiResponse.success(response.getMessage(), response);
    }

    @GetMapping("/users/{userId}/history")
    @PreAuthorize("hasAnyRole('LIBRARIAN', 'ADMIN')")
    @Operation(
            summary = "Xem lich su muon tra cua mot ban doc (Librarian, Admin)",
            description = "Tra ve danh sach tai lieu dang muon, qua han hoac da tra cua ban doc theo userId."
    )
    public ApiResponse<PageResponse<CirculationHistoryItemDto>> getUserCirculationHistory(
            @PathVariable("userId") UUID userId,
            @RequestParam(value = "status", required = false) String status,
            @Valid @ModelAttribute PaginationRequest request) {
        return ApiResponse.success(circulationService.getUserCirculationHistory(userId, status, request));
    }

    @GetMapping("/records")
    @PreAuthorize("hasAnyRole('LIBRARIAN', 'ADMIN')")
    @Operation(
            summary = "Tra cuu toan bo luot muon, tra, gia han trong he thong (Librarian, Admin)",
            description = "Ho tro tim theo nhan de, ma vach, ma/ten/email ban doc; loc theo trang thai (BORROWING, OVERDUE, RETURNED, RETURNED_ON_TIME, RETURNED_LATE, RENEWED) va khoang ngay."
    )
    public ApiResponse<PageResponse<CirculationHistoryItemDto>> searchCirculationRecords(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "fromDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(value = "toDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @Valid @ModelAttribute PaginationRequest request) {
        return ApiResponse.success(circulationService.searchCirculationRecords(keyword, status, fromDate, toDate, request));
    }
}
