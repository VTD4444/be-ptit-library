package vn.edu.ptit.library.circulation;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import vn.edu.ptit.library.catalog.entity.Document;
import vn.edu.ptit.library.catalog.entity.PhysicalCopy;
import vn.edu.ptit.library.catalog.repository.DocumentRepository;
import vn.edu.ptit.library.catalog.repository.PhysicalCopyRepository;
import vn.edu.ptit.library.circulation.dto.BorrowRequestDto;
import vn.edu.ptit.library.circulation.dto.BorrowResponseDto;
import vn.edu.ptit.library.circulation.dto.FinePaymentResponseDto;
import vn.edu.ptit.library.circulation.dto.HoldRequestDto;
import vn.edu.ptit.library.circulation.dto.HoldResponseDto;
import vn.edu.ptit.library.circulation.dto.RenewRequestDto;
import vn.edu.ptit.library.circulation.dto.RenewResponseDto;
import vn.edu.ptit.library.circulation.dto.ReturnFineRequestDto;
import vn.edu.ptit.library.circulation.dto.ReturnRequestDto;
import vn.edu.ptit.library.circulation.dto.ReturnResponseDto;
import vn.edu.ptit.library.circulation.entity.Circulation;
import vn.edu.ptit.library.circulation.entity.CirculationFine;
import vn.edu.ptit.library.circulation.entity.HoldQueue;
import vn.edu.ptit.library.circulation.entity.LoanPolicy;
import vn.edu.ptit.library.circulation.entity.PenaltyType;
import vn.edu.ptit.library.circulation.repository.CirculationFineRepository;
import vn.edu.ptit.library.circulation.repository.CirculationRepository;
import vn.edu.ptit.library.circulation.repository.HoldQueueRepository;
import vn.edu.ptit.library.circulation.repository.LoanPolicyRepository;
import vn.edu.ptit.library.circulation.repository.PenaltyTypeRepository;
import vn.edu.ptit.library.circulation.service.impl.CirculationServiceImpl;
import vn.edu.ptit.library.common.enums.BookReturnCondition;
import vn.edu.ptit.library.common.enums.FineStatus;
import vn.edu.ptit.library.common.enums.HoldStatus;
import vn.edu.ptit.library.common.enums.PhysicalCopyStatus;
import vn.edu.ptit.library.security.CustomUserDetails;
import vn.edu.ptit.library.user.entity.User;
import vn.edu.ptit.library.user.repository.UserRepository;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import vn.edu.ptit.library.common.exception.AppException;
import vn.edu.ptit.library.common.exception.ErrorCode;

@ExtendWith(MockitoExtension.class)
class CirculationServiceTest {

    @Mock
    private CirculationRepository circulationRepository;
    @Mock
    private PhysicalCopyRepository physicalCopyRepository;
    @Mock
    private DocumentRepository documentRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private LoanPolicyRepository loanPolicyRepository;
    @Mock
    private HoldQueueRepository holdQueueRepository;
    @Mock
    private CirculationFineRepository circulationFineRepository;
    @Mock
    private PenaltyTypeRepository penaltyTypeRepository;
    @Mock
    private vn.edu.ptit.library.catalog.repository.DocumentAuthorRepository documentAuthorRepository;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private vn.edu.ptit.library.notification.service.NotificationService notificationService;

    @InjectMocks
    private CirculationServiceImpl circulationService;

    private User reader;
    private User librarian;
    private Document document;
    private PhysicalCopy copy1;
    private LoanPolicy readerPolicy;

    @BeforeEach
    void setUp() {
        reader = User.builder()
                .id(UUID.randomUUID())
                .userCode("B21DCCN001")
                .email("reader@stu.ptit.edu.vn")
                .fullName("Nguyen Van A")
                .role("READER")
                .userType("STUDENT")
                .status("ACTIVE")
                .build();

        librarian = User.builder()
                .id(UUID.randomUUID())
                .userCode("LIB001")
                .email("librarian@ptit.edu.vn")
                .fullName("Tran Thi Thu")
                .role("LIBRARIAN")
                .userType("STAFF")
                .status("ACTIVE")
                .build();

        document = Document.builder()
                .id(UUID.randomUUID())
                .title("Cau truc du lieu va Giai thuat")
                .docType("TEXTBOOK")
                .build();

        copy1 = PhysicalCopy.builder()
                .id(UUID.randomUUID())
                .barcode("893524480001")
                .document(document)
                .status(PhysicalCopyStatus.AVAILABLE.name())
                .build();

        readerPolicy = LoanPolicy.builder()
                .id(1L)
                .userType("STUDENT")
                .docType("TEXTBOOK")
                .maxLoans(2)
                .loanDays(14)
                .maxRenewals(1)
                .holdExpiryDays(3)
                .build();

        CustomUserDetails userDetails = CustomUserDetails.builder()
                .id(librarian.getId())
                .userCode(librarian.getUserCode())
                .email(librarian.getEmail())
                .password("hashed_pwd")
                .role(librarian.getRole())
                .status(librarian.getStatus())
                .build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(userDetails, null, userDetails.getAuthorities())
        );
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void borrowBooks_shouldRejectWhenExceedingMaxLoans() {
        when(userRepository.findByUserCode("B21DCCN001")).thenReturn(Optional.of(reader));
        when(userRepository.findById(librarian.getId())).thenReturn(Optional.of(librarian));
        when(circulationFineRepository.findByUserIdAndStatusOrderByCreatedAtDesc(reader.getId(), FineStatus.UNPAID.name()))
                .thenReturn(Collections.emptyList());
        when(circulationRepository.countByUserIdAndReturnDateIsNull(reader.getId())).thenReturn(2L);
        when(physicalCopyRepository.findDocumentIdByBarcode("893524480001")).thenReturn(Optional.of(document.getId()));
        when(documentRepository.findByIdForUpdate(document.getId())).thenReturn(Optional.of(document));
        when(physicalCopyRepository.findByBarcodeForUpdate("893524480001")).thenReturn(Optional.of(copy1));
        when(holdQueueRepository.findByUserIdAndDocumentIdAndStatus(
                reader.getId(), document.getId(), HoldStatus.WAITING.name())).thenReturn(Optional.empty());
        when(loanPolicyRepository.findByUserTypeAndDocType("STUDENT", "TEXTBOOK"))
                .thenReturn(Optional.of(readerPolicy));

        BorrowRequestDto request = BorrowRequestDto.builder()
                .userCode("B21DCCN001")
                .barcodes(List.of("893524480001"))
                .build();

        AppException ex = assertThrows(AppException.class, () -> circulationService.borrowBooks(request));
        assertEquals(ErrorCode.LOAN_LIMIT_EXCEEDED, ex.getErrorCode());
        verify(circulationRepository, never()).save(any(Circulation.class));
    }

    @Test
    void borrowBooks_shouldRejectWhenReaderHasUnpaidFines() {
        when(userRepository.findByUserCode("B21DCCN001")).thenReturn(Optional.of(reader));
        when(circulationFineRepository.findByUserIdAndStatusOrderByCreatedAtDesc(reader.getId(), FineStatus.UNPAID.name()))
                .thenReturn(List.of(CirculationFine.builder().fineAmount(10000L).status(FineStatus.UNPAID.name()).build()));

        BorrowRequestDto request = BorrowRequestDto.builder()
                .userCode("B21DCCN001")
                .barcodes(List.of("893524480001"))
                .build();

        AppException ex = assertThrows(AppException.class, () -> circulationService.borrowBooks(request));
        assertEquals(ErrorCode.UNPAID_FINES, ex.getErrorCode());
        verify(circulationRepository, never()).save(any(Circulation.class));
    }

    @Test
    void borrowBooks_withoutLoanPolicy_shouldRejectWithClearError() {
        when(userRepository.findByUserCode("B21DCCN001")).thenReturn(Optional.of(reader));
        when(userRepository.findById(librarian.getId())).thenReturn(Optional.of(librarian));
        when(circulationFineRepository.findByUserIdAndStatusOrderByCreatedAtDesc(reader.getId(), FineStatus.UNPAID.name()))
                .thenReturn(Collections.emptyList());
        when(circulationRepository.countByUserIdAndReturnDateIsNull(reader.getId())).thenReturn(0L);
        when(physicalCopyRepository.findDocumentIdByBarcode("893524480001")).thenReturn(Optional.of(document.getId()));
        when(documentRepository.findByIdForUpdate(document.getId())).thenReturn(Optional.of(document));
        when(physicalCopyRepository.findByBarcodeForUpdate("893524480001")).thenReturn(Optional.of(copy1));
        when(holdQueueRepository.findByUserIdAndDocumentIdAndStatus(
                reader.getId(), document.getId(), HoldStatus.WAITING.name())).thenReturn(Optional.empty());
        when(loanPolicyRepository.findByUserTypeAndDocType("STUDENT", "TEXTBOOK")).thenReturn(Optional.empty());

        BorrowRequestDto request = BorrowRequestDto.builder()
                .userCode("B21DCCN001")
                .barcodes(List.of("893524480001"))
                .build();

        AppException ex = org.junit.jupiter.api.Assertions.assertThrows(AppException.class,
                () -> circulationService.borrowBooks(request));
        assertEquals(ErrorCode.LOAN_POLICY_NOT_CONFIGURED, ex.getErrorCode());
        verify(circulationRepository, never()).save(any(Circulation.class));
    }

    @Test
    void returnBook_whenOverdueAndNormalAndHasWaitingHold_shouldGenerateFineAndReserveCopy() {
        copy1.setStatus(PhysicalCopyStatus.BORROWED.name());
        Circulation activeLoan = Circulation.builder()
                .id(200L)
                .user(reader)
                .physicalCopy(copy1)
                .borrowDate(OffsetDateTime.now().minusDays(20))
                .dueDate(OffsetDateTime.now().minusDays(5))
                .build();

        HoldQueue waitingHold = HoldQueue.builder()
                .id(50L)
                .user(reader)
                .document(document)
                .queuePosition(1)
                .status(HoldStatus.WAITING.name())
                .build();

        PenaltyType overduePenalty = PenaltyType.builder()
                .id(1L)
                .code("OVERDUE")
                .name("Phat tra sach qua han")
                .unitName("Ngay")
                .unitPrice(5000L)
                .build();

        when(physicalCopyRepository.findDocumentIdByBarcode("893524480001")).thenReturn(Optional.of(document.getId()));
        when(physicalCopyRepository.findByBarcodeForUpdate("893524480001")).thenReturn(Optional.of(copy1));
        when(circulationRepository.findByPhysicalCopyIdAndReturnDateIsNull(copy1.getId()))
                .thenReturn(Optional.of(activeLoan));
        when(penaltyTypeRepository.findByCode("OVERDUE")).thenReturn(Optional.of(overduePenalty));
        when(circulationFineRepository.save(any(CirculationFine.class))).thenAnswer(inv -> {
            CirculationFine fine = inv.getArgument(0);
            fine.setId(300L);
            return fine;
        });
        when(holdQueueRepository.findFirstByDocumentIdAndStatusOrderByQueuePositionAsc(
                document.getId(), HoldStatus.WAITING.name())).thenReturn(Optional.of(waitingHold));
        when(loanPolicyRepository.findByUserTypeAndDocType("STUDENT", "TEXTBOOK"))
                .thenReturn(Optional.of(readerPolicy));

        ReturnRequestDto request = ReturnRequestDto.builder()
                .barcode("893524480001")
                .condition(BookReturnCondition.NORMAL)
                .build();

        ReturnResponseDto response = circulationService.returnBook(request);

        assertTrue(response.getOverdueDays() >= 5);
        assertTrue(response.getTotalFineAmount() >= 25000L);
        assertEquals(1, response.getGeneratedFines().size());
        assertEquals(PhysicalCopyStatus.RESERVED.name(), response.getUpdatedCopyStatus());
        assertEquals("B21DCCN001", response.getAssignedHoldUserCode());
        assertEquals(HoldStatus.READY_FOR_PICKUP.name(), waitingHold.getStatus());
    }

    @Test
    void renewLoan_whenMaxRenewalsReached_shouldReturnExceededStatus() {
        Circulation activeLoan = Circulation.builder()
                .id(201L)
                .user(reader)
                .physicalCopy(copy1)
                .borrowDate(OffsetDateTime.now().minusDays(10))
                .dueDate(OffsetDateTime.now().plusDays(4))
                .renewalsCount(1)
                .build();

        when(circulationRepository.findById(201L)).thenReturn(Optional.of(activeLoan));
        when(holdQueueRepository.countByDocumentIdAndStatus(document.getId(), HoldStatus.WAITING.name()))
                .thenReturn(0L);
        when(physicalCopyRepository.countByDocumentIdAndStatusAndIsBorrowableTrue(document.getId(), PhysicalCopyStatus.AVAILABLE.name()))
                .thenReturn(0L);
        when(loanPolicyRepository.findByUserTypeAndDocType("STUDENT", "TEXTBOOK"))
                .thenReturn(Optional.of(readerPolicy));

        RenewRequestDto request = RenewRequestDto.builder()
                .circulationId(201L)
                .build();

        RenewResponseDto response = circulationService.renewLoan(request);

        assertEquals("EXCEEDED_MAX_RENEWALS", response.getRenewalStatus());
        assertEquals(1, response.getRenewalsCount());
    }

    @Test
    void placeHold_whenAllCopiesBusy_shouldCreateWaitingHoldWithEstimatedDate() {
        CustomUserDetails readerDetails = CustomUserDetails.builder()
                .id(reader.getId())
                .userCode(reader.getUserCode())
                .email(reader.getEmail())
                .password("hashed_pwd")
                .role(reader.getRole())
                .status(reader.getStatus())
                .build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(readerDetails, null, readerDetails.getAuthorities())
        );

        copy1.setStatus(PhysicalCopyStatus.BORROWED.name());
        OffsetDateTime dueDate = OffsetDateTime.now().plusDays(6);
        Circulation activeLoan = Circulation.builder()
                .id(202L)
                .user(librarian)
                .physicalCopy(copy1)
                .dueDate(dueDate)
                .build();

        when(userRepository.findById(reader.getId())).thenReturn(Optional.of(reader));
        when(documentRepository.findByIdForUpdate(document.getId())).thenReturn(Optional.of(document));
        when(physicalCopyRepository.countByDocumentIdAndIsBorrowableTrue(document.getId()))
                .thenReturn(1L);
        when(physicalCopyRepository.findAvailableBorrowableCopiesForUpdate(document.getId()))
                .thenReturn(Collections.emptyList());
        when(circulationRepository.isUserCurrentlyBorrowingDocument(reader.getId(), document.getId()))
                .thenReturn(false);
        when(holdQueueRepository.findActiveHoldByUserAndDocument(reader.getId(), document.getId()))
                .thenReturn(Optional.empty());
        when(holdQueueRepository.getNextQueuePosition(document.getId())).thenReturn(1);
        when(circulationRepository.findActiveLoansByDocumentIdOrderByDueDateAsc(document.getId()))
                .thenReturn(List.of(activeLoan));
        when(holdQueueRepository.save(any(HoldQueue.class))).thenAnswer(inv -> {
            HoldQueue hold = inv.getArgument(0);
            hold.setId(77L);
            return hold;
        });

        HoldRequestDto request = HoldRequestDto.builder()
                .documentId(document.getId())
                .build();

        HoldResponseDto response = circulationService.placeHold(request);

        assertEquals(77L, response.getHoldId());
        assertEquals(1, response.getQueuePosition());
        assertEquals(HoldStatus.WAITING.name(), response.getStatus());
        assertNotNull(response.getEstimatedAvailableDate());
    }

    @Test
    void payFine_whenUnpaid_shouldMarkAsPaid() {
        PenaltyType penalty = PenaltyType.builder()
                .id(1L)
                .code("OVERDUE")
                .name("Phat tra sach qua han")
                .unitPrice(5000L)
                .build();

        Circulation loan = Circulation.builder()
                .id(205L)
                .user(reader)
                .physicalCopy(copy1)
                .build();

        CirculationFine fine = CirculationFine.builder()
                .id(900L)
                .circulation(loan)
                .penaltyType(penalty)
                .fineAmount(15000L)
                .status(FineStatus.UNPAID.name())
                .build();

        when(circulationFineRepository.findById(900L)).thenReturn(Optional.of(fine));
        when(circulationFineRepository.save(any(CirculationFine.class))).thenAnswer(inv -> inv.getArgument(0));

        FinePaymentResponseDto response = circulationService.payFine(900L, "Thu tien mat tai quay");

        assertEquals(FineStatus.PAID.name(), response.getStatus());
        assertEquals(15000L, response.getFineAmount());
        assertTrue(response.getNote().contains("Thu tien mat tai quay"));
    }

    private void loginAsReader() {
        CustomUserDetails readerDetails = CustomUserDetails.builder()
                .id(reader.getId())
                .userCode(reader.getUserCode())
                .email(reader.getEmail())
                .password("hashed_pwd")
                .role(reader.getRole())
                .status(reader.getStatus())
                .build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(readerDetails, null, readerDetails.getAuthorities())
        );
    }

    @Test
    void getMyHolds_shouldMapReadyAndWaitingHoldsAndFilterActive() {
        loginAsReader();
        copy1.setStatus(PhysicalCopyStatus.RESERVED.name());
        copy1.setShelfLocation("Kho A - Ke 3");
        OffsetDateTime deadline = OffsetDateTime.now().plusDays(2);
        HoldQueue ready = HoldQueue.builder().id(1L).user(reader).document(document).physicalCopy(copy1)
                .status(HoldStatus.READY_FOR_PICKUP.name()).readyDate(OffsetDateTime.now()).pickupDeadline(deadline).build();
        HoldQueue waiting = HoldQueue.builder().id(2L).user(reader).document(document)
                .status(HoldStatus.WAITING.name()).queuePosition(2).requestDate(OffsetDateTime.now()).build();
        HoldQueue cancelled = HoldQueue.builder().id(3L).user(reader).document(document)
                .status(HoldStatus.CANCELLED.name()).cancelReason("Huy").build();

        when(holdQueueRepository.findAllByUserIdWithDetails(reader.getId()))
                .thenReturn(List.of(ready, waiting, cancelled));
        when(circulationRepository.findActiveLoansByDocumentIdOrderByDueDateAsc(document.getId()))
                .thenReturn(Collections.emptyList());

        var all = circulationService.getMyHolds(null);
        assertEquals(3, all.size());

        var active = circulationService.getMyHolds("active");
        assertEquals(2, active.size());
        var readyDto = active.get(0);
        assertEquals("893524480001", readyDto.getBarcode());
        assertEquals("Kho A - Ke 3", readyDto.getShelfLocation());
        assertEquals(deadline, readyDto.getPickupDeadline());
        assertEquals(null, readyDto.getQueuePosition());
        var waitingDto = active.get(1);
        assertEquals(2, waitingDto.getQueuePosition());
        assertNotNull(waitingDto.getEstimatedAvailableDate());
        assertEquals(null, waitingDto.getBarcode());

        assertEquals(1, circulationService.getMyHolds("CANCELLED").size());
    }

    @Test
    void expireOverduePickups_shouldExpireHoldAndPassCopyToNextWaiting() {
        copy1.setStatus(PhysicalCopyStatus.RESERVED.name());
        HoldQueue overdue = HoldQueue.builder().id(10L).user(reader).document(document).physicalCopy(copy1)
                .status(HoldStatus.READY_FOR_PICKUP.name()).pickupDeadline(OffsetDateTime.now().minusHours(1)).build();
        HoldQueue next = HoldQueue.builder().id(11L).user(librarian).document(document)
                .status(HoldStatus.WAITING.name()).queuePosition(1).build();

        when(holdQueueRepository.findReadyHoldsPastPickupDeadline(any(OffsetDateTime.class))).thenReturn(List.of(overdue));
        when(holdQueueRepository.findFirstByDocumentIdAndStatusOrderByQueuePositionAsc(document.getId(), HoldStatus.WAITING.name()))
                .thenReturn(Optional.of(next));

        assertEquals(1, circulationService.expireOverduePickups());

        assertEquals(HoldStatus.EXPIRED.name(), overdue.getStatus());
        assertEquals(HoldStatus.READY_FOR_PICKUP.name(), next.getStatus());
        assertEquals(copy1, next.getPhysicalCopy());
        assertNotNull(next.getPickupDeadline());
        assertEquals(PhysicalCopyStatus.RESERVED.name(), copy1.getStatus());
    }

    @Test
    void lookupCopy_shouldReturnOverdueLoanWithEstimatedFine() {
        copy1.setStatus(PhysicalCopyStatus.BORROWED.name());
        Circulation loan = Circulation.builder().id(400L).user(reader).physicalCopy(copy1)
                .borrowDate(OffsetDateTime.now().minusDays(20)).dueDate(OffsetDateTime.now().minusDays(4)).renewalsCount(1).build();
        PenaltyType overdue = PenaltyType.builder().id(1L).code("OVERDUE").unitPrice(5000L).build();

        when(physicalCopyRepository.findByBarcode("893524480001")).thenReturn(Optional.of(copy1));
        when(circulationRepository.findByPhysicalCopyIdAndReturnDateIsNull(copy1.getId())).thenReturn(Optional.of(loan));
        when(penaltyTypeRepository.findByCode("OVERDUE")).thenReturn(Optional.of(overdue));
        when(holdQueueRepository.findByPhysicalCopyIdAndStatus(copy1.getId(), HoldStatus.READY_FOR_PICKUP.name()))
                .thenReturn(Optional.empty());
        when(documentAuthorRepository.findByDocumentIdInWithAuthor(List.of(document.getId()))).thenReturn(Collections.emptyList());

        var dto = circulationService.lookupCopy(" 893524480001 ");

        assertEquals(document.getTitle(), dto.getDocumentTitle());
        assertEquals(PhysicalCopyStatus.BORROWED.name(), dto.getStatus());
        assertEquals(Boolean.TRUE, dto.getIsBorrowable());
        assertNotNull(dto.getActiveLoan());
        assertEquals("B21DCCN001", dto.getActiveLoan().getUserCode());
        assertEquals(4L, dto.getActiveLoan().getOverdueDays());
        assertEquals(20000L, dto.getActiveLoan().getEstimatedOverdueFine());
        assertEquals(null, dto.getReservedFor());
    }

    @Test
    void searchHoldsForStaff_shouldDefaultToActiveAndExposeReader() {
        HoldQueue waiting = HoldQueue.builder().id(21L).user(reader).document(document)
                .status(HoldStatus.WAITING.name()).queuePosition(1).build();
        when(holdQueueRepository.searchForStaff(any(), any(), any())).thenReturn(List.of(waiting));

        var items = circulationService.searchHoldsForStaff(null, "  Nguyen ");

        assertEquals(1, items.size());
        assertEquals("B21DCCN001", items.get(0).getUserCode());
        assertEquals(1, items.get(0).getQueuePosition());
        org.mockito.Mockito.verify(holdQueueRepository).searchForStaff(
                List.of(HoldStatus.WAITING.name(), HoldStatus.READY_FOR_PICKUP.name()), "%nguyen%",
                org.springframework.data.domain.PageRequest.of(0, 500));
    }

    @Test
    void expireOverduePickups_withoutWaitingReaders_shouldReturnCopyToShelf() {
        copy1.setStatus(PhysicalCopyStatus.RESERVED.name());
        HoldQueue overdue = HoldQueue.builder().id(12L).user(reader).document(document).physicalCopy(copy1)
                .status(HoldStatus.READY_FOR_PICKUP.name()).pickupDeadline(OffsetDateTime.now().minusDays(1)).build();

        when(holdQueueRepository.findReadyHoldsPastPickupDeadline(any(OffsetDateTime.class))).thenReturn(List.of(overdue));
        when(holdQueueRepository.findFirstByDocumentIdAndStatusOrderByQueuePositionAsc(document.getId(), HoldStatus.WAITING.name()))
                .thenReturn(Optional.empty());

        assertEquals(1, circulationService.expireOverduePickups());

        assertEquals(HoldStatus.EXPIRED.name(), overdue.getStatus());
        assertEquals(PhysicalCopyStatus.AVAILABLE.name(), copy1.getStatus());
    }

    @Test
    void returnBook_withAdditionalFine_shouldCreateExtraFineAndIncludeInTotal() {
        copy1.setStatus(PhysicalCopyStatus.BORROWED.name());
        Circulation activeLoan = Circulation.builder()
                .id(250L)
                .user(reader)
                .physicalCopy(copy1)
                .borrowDate(OffsetDateTime.now().minusDays(5))
                .dueDate(OffsetDateTime.now().plusDays(9))
                .build();

        PenaltyType customPenalty = PenaltyType.builder()
                .id(9L)
                .code("STAINED")
                .name("Phat lam ban tai lieu")
                .unitName("Lan")
                .unitPrice(30000L)
                .build();

        when(physicalCopyRepository.findDocumentIdByBarcode("893524480001")).thenReturn(Optional.of(document.getId()));
        when(physicalCopyRepository.findByBarcodeForUpdate("893524480001")).thenReturn(Optional.of(copy1));
        when(circulationRepository.findByPhysicalCopyIdAndReturnDateIsNull(copy1.getId()))
                .thenReturn(Optional.of(activeLoan));
        when(penaltyTypeRepository.findById(9L)).thenReturn(Optional.of(customPenalty));
        when(circulationFineRepository.save(any(CirculationFine.class))).thenAnswer(inv -> {
            CirculationFine fine = inv.getArgument(0);
            fine.setId(350L);
            return fine;
        });
        when(holdQueueRepository.findFirstByDocumentIdAndStatusOrderByQueuePositionAsc(
                document.getId(), HoldStatus.WAITING.name())).thenReturn(Optional.empty());

        ReturnRequestDto request = ReturnRequestDto.builder()
                .barcode("893524480001")
                .condition(BookReturnCondition.NORMAL)
                .additionalPenaltyTypeId(9L)
                .additionalFineAmount(45000L)
                .additionalFineNote("Bia sach bi dinh ca phe")
                .build();

        ReturnResponseDto response = circulationService.returnBook(request);

        assertEquals(0L, response.getOverdueDays());
        assertEquals(45000L, response.getTotalFineAmount());
        assertEquals(1, response.getGeneratedFines().size());
        assertEquals("STAINED", response.getGeneratedFines().get(0).getPenaltyCode());
        assertEquals(45000L, response.getGeneratedFines().get(0).getFineAmount());
        assertEquals("Bia sach bi dinh ca phe", response.getGeneratedFines().get(0).getNote());
        assertEquals(PhysicalCopyStatus.AVAILABLE.name(), response.getUpdatedCopyStatus());
    }

    @Test
    void getUserCirculationHistory_shouldReturnHistoryPageForTargetReader() {
        Circulation activeLoan = Circulation.builder()
                .id(260L)
                .user(reader)
                .physicalCopy(copy1)
                .borrowDate(OffsetDateTime.now().minusDays(3))
                .dueDate(OffsetDateTime.now().plusDays(11))
                .renewalsCount(0)
                .build();

        when(userRepository.existsById(reader.getId())).thenReturn(true);
        when(circulationRepository.findByUserIdAndReturnDateIsNull(
                org.mockito.ArgumentMatchers.eq(reader.getId()), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(activeLoan)));
        when(circulationFineRepository.findByCirculationIdInWithDetails(List.of(260L))).thenReturn(Collections.emptyList());

        vn.edu.ptit.library.common.dto.PaginationRequest pagination =
                new vn.edu.ptit.library.common.dto.PaginationRequest();
        pagination.setPage(0);
        pagination.setSize(10);

        var result = circulationService.getUserCirculationHistory(reader.getId(), "BORROWING", pagination);

        assertEquals(1, result.getItems().size());
        assertEquals(260L, result.getItems().get(0).getCirculationId());
        assertEquals("BORROWING", result.getItems().get(0).getStatus());
        assertEquals("893524480001", result.getItems().get(0).getBarcode());
        assertEquals("B21DCCN001", result.getItems().get(0).getUserCode());
    }

    @Test
    void borrowBooks_shouldRejectTwoCopiesOfSameDocumentInOneRequest() {
        PhysicalCopy copy2 = PhysicalCopy.builder()
                .id(UUID.randomUUID())
                .barcode("893524480002")
                .document(document)
                .status(PhysicalCopyStatus.AVAILABLE.name())
                .build();

        when(userRepository.findByUserCode("B21DCCN001")).thenReturn(Optional.of(reader));
        when(userRepository.findById(librarian.getId())).thenReturn(Optional.of(librarian));
        when(circulationFineRepository.findByUserIdAndStatusOrderByCreatedAtDesc(reader.getId(), FineStatus.UNPAID.name()))
                .thenReturn(Collections.emptyList());
        when(circulationRepository.countByUserIdAndReturnDateIsNull(reader.getId())).thenReturn(0L);
        when(physicalCopyRepository.findDocumentIdByBarcode("893524480001")).thenReturn(Optional.of(document.getId()));
        when(physicalCopyRepository.findDocumentIdByBarcode("893524480002")).thenReturn(Optional.of(document.getId()));
        when(documentRepository.findByIdForUpdate(document.getId())).thenReturn(Optional.of(document));
        when(physicalCopyRepository.findByBarcodeForUpdate("893524480001")).thenReturn(Optional.of(copy1));
        when(physicalCopyRepository.findByBarcodeForUpdate("893524480002")).thenReturn(Optional.of(copy2));
        when(circulationRepository.isUserCurrentlyBorrowingDocument(reader.getId(), document.getId())).thenReturn(false);
        when(holdQueueRepository.findByUserIdAndDocumentIdAndStatus(
                reader.getId(), document.getId(), HoldStatus.WAITING.name())).thenReturn(Optional.empty());
        when(loanPolicyRepository.findByUserTypeAndDocType("STUDENT", "TEXTBOOK"))
                .thenReturn(Optional.of(readerPolicy));
        when(circulationRepository.save(any(Circulation.class))).thenAnswer(inv -> {
            Circulation c = inv.getArgument(0);
            c.setId(102L);
            return c;
        });

        BorrowRequestDto request = BorrowRequestDto.builder()
                .userCode("B21DCCN001")
                .barcodes(List.of("893524480001", "893524480002"))
                .build();

        vn.edu.ptit.library.common.exception.AppException ex = assertThrows(
                vn.edu.ptit.library.common.exception.AppException.class,
                () -> circulationService.borrowBooks(request));
        assertEquals(vn.edu.ptit.library.common.exception.ErrorCode.ALREADY_BORROWING_DOCUMENT, ex.getErrorCode());
    }

    @Test
    void borrowBooks_shouldRejectWhenReaderAlreadyBorrowingSameDocument() {
        when(userRepository.findByUserCode("B21DCCN001")).thenReturn(Optional.of(reader));
        when(userRepository.findById(librarian.getId())).thenReturn(Optional.of(librarian));
        when(circulationFineRepository.findByUserIdAndStatusOrderByCreatedAtDesc(reader.getId(), FineStatus.UNPAID.name()))
                .thenReturn(Collections.emptyList());
        when(circulationRepository.countByUserIdAndReturnDateIsNull(reader.getId())).thenReturn(1L);
        when(physicalCopyRepository.findDocumentIdByBarcode("893524480001")).thenReturn(Optional.of(document.getId()));
        when(documentRepository.findByIdForUpdate(document.getId())).thenReturn(Optional.of(document));
        when(physicalCopyRepository.findByBarcodeForUpdate("893524480001")).thenReturn(Optional.of(copy1));
        when(circulationRepository.isUserCurrentlyBorrowingDocument(reader.getId(), document.getId())).thenReturn(true);

        BorrowRequestDto request = BorrowRequestDto.builder()
                .userCode("B21DCCN001")
                .barcodes(List.of("893524480001"))
                .build();

        vn.edu.ptit.library.common.exception.AppException ex = assertThrows(
                vn.edu.ptit.library.common.exception.AppException.class,
                () -> circulationService.borrowBooks(request));
        assertEquals(vn.edu.ptit.library.common.exception.ErrorCode.ALREADY_BORROWING_DOCUMENT, ex.getErrorCode());
    }

    @Test
    void returnBook_withStructuredFines_shouldComputeQuantityTimesUnitPriceAndCustomFine() {
        copy1.setStatus(PhysicalCopyStatus.BORROWED.name());
        Circulation activeLoan = Circulation.builder()
                .id(270L)
                .user(reader)
                .physicalCopy(copy1)
                .borrowDate(OffsetDateTime.now().minusDays(4))
                .dueDate(OffsetDateTime.now().plusDays(10))
                .build();

        PenaltyType tornPage = PenaltyType.builder()
                .id(11L)
                .code("TORN_PAGE")
                .name("Rách trang")
                .unitName("Trang")
                .unitPrice(10000L)
                .build();
        PenaltyType other = PenaltyType.builder()
                .id(12L)
                .code("OTHER")
                .name("Phạt thêm tại quầy")
                .unitName("Lần")
                .unitPrice(0L)
                .build();

        when(physicalCopyRepository.findDocumentIdByBarcode("893524480001")).thenReturn(Optional.of(document.getId()));
        when(physicalCopyRepository.findByBarcodeForUpdate("893524480001")).thenReturn(Optional.of(copy1));
        when(circulationRepository.findByPhysicalCopyIdAndReturnDateIsNull(copy1.getId()))
                .thenReturn(Optional.of(activeLoan));
        when(penaltyTypeRepository.findById(11L)).thenReturn(Optional.of(tornPage));
        when(penaltyTypeRepository.findByCode("OTHER")).thenReturn(Optional.of(other));
        long[] nextId = {400L};
        when(circulationFineRepository.save(any(CirculationFine.class))).thenAnswer(inv -> {
            CirculationFine fine = inv.getArgument(0);
            fine.setId(++nextId[0]);
            return fine;
        });
        when(holdQueueRepository.findFirstByDocumentIdAndStatusOrderByQueuePositionAsc(
                document.getId(), HoldStatus.WAITING.name())).thenReturn(Optional.empty());

        ReturnRequestDto request = ReturnRequestDto.builder()
                .barcode("893524480001")
                .returnNote("Kiểm tra tại quầy")
                .fines(List.of(
                        ReturnFineRequestDto.builder().penaltyTypeId(11L).quantity(3).note("Rách 3 trang cuối").build(),
                        ReturnFineRequestDto.builder().customAmount(25000L).note("Làm bẩn bìa").build()
                ))
                .build();

        ReturnResponseDto response = circulationService.returnBook(request);

        assertEquals(55000L, response.getTotalFineAmount());
        assertEquals(2, response.getGeneratedFines().size());
        assertEquals(3, response.getGeneratedFines().get(0).getQuantity());
        assertEquals(30000L, response.getGeneratedFines().get(0).getFineAmount());
        assertEquals(25000L, response.getGeneratedFines().get(1).getFineAmount());
        assertEquals("Làm bẩn bìa", response.getGeneratedFines().get(1).getNote());
        assertEquals(PhysicalCopyStatus.AVAILABLE.name(), response.getUpdatedCopyStatus());
    }

    @Test
    void searchCirculationRecords_shouldReturnBorrowerInfoNotesAndFines() {
        Circulation returnedLoan = Circulation.builder()
                .id(280L)
                .user(reader)
                .physicalCopy(copy1)
                .borrowDate(OffsetDateTime.now().minusDays(10))
                .dueDate(OffsetDateTime.now().minusDays(2))
                .returnDate(OffsetDateTime.now().minusDays(1))
                .borrowNote("Mượn ôn thi")
                .returnNote("Trả hơi nhàu bìa")
                .renewalsCount(1)
                .build();

        PenaltyType overduePenalty = PenaltyType.builder()
                .id(1L).code("OVERDUE").name("Quá hạn").unitName("Ngày").unitPrice(5000L).build();
        CirculationFine fine = CirculationFine.builder()
                .id(501L).circulation(returnedLoan).penaltyType(overduePenalty)
                .quantity(1).fineAmount(5000L).status(FineStatus.PAID.name()).note("Trả muộn 1 ngày").build();

        when(circulationRepository.findAll(
                any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(returnedLoan)));
        when(circulationFineRepository.findByCirculationIdInWithDetails(List.of(280L)))
                .thenReturn(List.of(fine));

        vn.edu.ptit.library.common.dto.PaginationRequest pagination = new vn.edu.ptit.library.common.dto.PaginationRequest();
        pagination.setPage(0);
        pagination.setSize(10);

        var page = circulationService.searchCirculationRecords("B21DCCN001", "RETURNED", null, null, pagination);

        assertEquals(1, page.getItems().size());
        var item = page.getItems().get(0);
        assertEquals("Nguyen Van A", item.getUserFullName());
        assertEquals("RETURNED_LATE", item.getStatus());
        assertEquals("Trả hơi nhàu bìa", item.getReturnNote());
        assertEquals(1, item.getRenewalsCount());
        assertEquals(5000L, item.getFineAmount());
        assertEquals(1, item.getFines().size());
    }

    @Test
    void placeHold_whenBorrowableCopyAvailable_shouldReserveCopyImmediatelyWithPickupDeadline() {
        loginAsReader();
        copy1.setIsBorrowable(true);
        copy1.setShelfLocation("Tầng 2 - Phòng mượn");

        when(userRepository.findById(reader.getId())).thenReturn(Optional.of(reader));
        when(documentRepository.findByIdForUpdate(document.getId())).thenReturn(Optional.of(document));
        when(physicalCopyRepository.countByDocumentIdAndIsBorrowableTrue(document.getId())).thenReturn(1L);
        when(circulationRepository.isUserCurrentlyBorrowingDocument(reader.getId(), document.getId())).thenReturn(false);
        when(holdQueueRepository.findActiveHoldByUserAndDocument(reader.getId(), document.getId())).thenReturn(Optional.empty());
        when(physicalCopyRepository.findAvailableBorrowableCopiesForUpdate(document.getId())).thenReturn(List.of(copy1));
        when(loanPolicyRepository.findByUserTypeAndDocType("STUDENT", "TEXTBOOK")).thenReturn(Optional.of(readerPolicy));
        when(holdQueueRepository.save(any(HoldQueue.class))).thenAnswer(inv -> {
            HoldQueue hold = inv.getArgument(0);
            hold.setId(88L);
            return hold;
        });

        HoldResponseDto response = circulationService.placeHold(
                HoldRequestDto.builder().documentId(document.getId()).build());

        assertEquals(88L, response.getHoldId());
        assertEquals(HoldStatus.READY_FOR_PICKUP.name(), response.getStatus());
        assertEquals("893524480001", response.getBarcode());
        assertEquals("Tầng 2 - Phòng mượn", response.getShelfLocation());
        assertNotNull(response.getReadyDate());
        assertNotNull(response.getPickupDeadline());
        assertEquals(PhysicalCopyStatus.RESERVED.name(), copy1.getStatus());
    }

    @Test
    void placeHold_whenReaderHasUnpaidFines_shouldReject() {
        loginAsReader();
        when(userRepository.findById(reader.getId())).thenReturn(Optional.of(reader));
        when(circulationFineRepository.findByUserIdAndStatusOrderByCreatedAtDesc(reader.getId(), FineStatus.UNPAID.name()))
                .thenReturn(List.of(CirculationFine.builder().fineAmount(10000L).status(FineStatus.UNPAID.name()).build()));

        AppException ex = assertThrows(AppException.class,
                () -> circulationService.placeHold(HoldRequestDto.builder().documentId(document.getId()).build()));
        assertEquals(ErrorCode.UNPAID_FINES, ex.getErrorCode());
        verify(holdQueueRepository, never()).save(any(HoldQueue.class));
    }

    @Test
    void placeHold_whenOnlyReadingRoomCopiesExist_shouldRejectWithNoBorrowableCopies() {
        loginAsReader();
        when(userRepository.findById(reader.getId())).thenReturn(Optional.of(reader));
        when(documentRepository.findByIdForUpdate(document.getId())).thenReturn(Optional.of(document));
        when(physicalCopyRepository.countByDocumentIdAndIsBorrowableTrue(document.getId())).thenReturn(0L);

        vn.edu.ptit.library.common.exception.AppException ex = assertThrows(
                vn.edu.ptit.library.common.exception.AppException.class,
                () -> circulationService.placeHold(HoldRequestDto.builder().documentId(document.getId()).build()));
        assertEquals(vn.edu.ptit.library.common.exception.ErrorCode.NO_BORROWABLE_COPIES, ex.getErrorCode());
    }

    @Test
    void borrowBooks_shouldRejectReadingRoomOnlyCopy() {
        copy1.setIsBorrowable(false);
        when(userRepository.findByUserCode("B21DCCN001")).thenReturn(Optional.of(reader));
        when(userRepository.findById(librarian.getId())).thenReturn(Optional.of(librarian));
        when(circulationFineRepository.findByUserIdAndStatusOrderByCreatedAtDesc(reader.getId(), FineStatus.UNPAID.name()))
                .thenReturn(Collections.emptyList());
        when(circulationRepository.countByUserIdAndReturnDateIsNull(reader.getId())).thenReturn(0L);
        when(physicalCopyRepository.findDocumentIdByBarcode("893524480001")).thenReturn(Optional.of(document.getId()));
        when(documentRepository.findByIdForUpdate(document.getId())).thenReturn(Optional.of(document));
        when(physicalCopyRepository.findByBarcodeForUpdate("893524480001")).thenReturn(Optional.of(copy1));

        BorrowRequestDto request = BorrowRequestDto.builder()
                .userCode("B21DCCN001")
                .barcodes(List.of("893524480001"))
                .build();

        vn.edu.ptit.library.common.exception.AppException ex = assertThrows(
                vn.edu.ptit.library.common.exception.AppException.class,
                () -> circulationService.borrowBooks(request));
        assertEquals(vn.edu.ptit.library.common.exception.ErrorCode.COPY_NOT_BORROWABLE, ex.getErrorCode());
        assertEquals(PhysicalCopyStatus.AVAILABLE.name(), copy1.getStatus());
    }

    @Test
    void placeHold_concurrentOnLastBorrowableCopy_shouldReserveOnlyOnceAndQueueRemainingReaders() throws Exception {
        int threads = 5;
        java.util.concurrent.locks.ReentrantLock dbDocRowLock = new java.util.concurrent.locks.ReentrantLock();
        java.util.concurrent.atomic.AtomicInteger queueSeq = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicLong holdIdSeq = new java.util.concurrent.atomic.AtomicLong(100);
        java.util.Map<UUID, User> readers = new java.util.concurrent.ConcurrentHashMap<>();
        List<User> userList = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            User u = User.builder()
                    .id(UUID.randomUUID())
                    .userCode("B22DCCN00" + i)
                    .email("sv" + i + "@stu.ptit.edu.vn")
                    .fullName("Sinh vien " + i)
                    .role("READER")
                    .userType("STUDENT")
                    .status("ACTIVE")
                    .build();
            readers.put(u.getId(), u);
            userList.add(u);
        }

        copy1.setStatus(PhysicalCopyStatus.AVAILABLE.name());
        copy1.setIsBorrowable(true);

        when(userRepository.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(readers.get(inv.getArgument(0))));
        when(documentRepository.findByIdForUpdate(document.getId())).thenAnswer(inv -> Optional.of(document));
        when(physicalCopyRepository.countByDocumentIdAndIsBorrowableTrue(document.getId())).thenReturn(1L);
        when(circulationRepository.isUserCurrentlyBorrowingDocument(any(UUID.class), any(UUID.class))).thenReturn(false);
        when(holdQueueRepository.findActiveHoldByUserAndDocument(any(UUID.class), any(UUID.class))).thenReturn(Optional.empty());
        when(physicalCopyRepository.findAvailableBorrowableCopiesForUpdate(document.getId())).thenAnswer(inv ->
                PhysicalCopyStatus.AVAILABLE.name().equals(copy1.getStatus()) && copy1.isBorrowableCopy()
                        ? List.of(copy1)
                        : Collections.emptyList());
        when(loanPolicyRepository.findByUserTypeAndDocType("STUDENT", "TEXTBOOK")).thenReturn(Optional.of(readerPolicy));
        when(holdQueueRepository.getNextQueuePosition(document.getId())).thenAnswer(inv -> queueSeq.incrementAndGet());
        when(circulationRepository.findActiveLoansByDocumentIdOrderByDueDateAsc(document.getId())).thenReturn(Collections.emptyList());
        when(holdQueueRepository.save(any(HoldQueue.class))).thenAnswer(inv -> {
            HoldQueue h = inv.getArgument(0);
            h.setId(holdIdSeq.incrementAndGet());
            return h;
        });

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.concurrent.CountDownLatch startGate = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<HoldResponseDto>> futures = new java.util.ArrayList<>();

        for (User u : userList) {
            futures.add(pool.submit(() -> {
                CustomUserDetails details = CustomUserDetails.builder()
                        .id(u.getId()).userCode(u.getUserCode()).email(u.getEmail())
                        .password("x").role("READER").status("ACTIVE").build();
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(details, null, details.getAuthorities()));
                try {
                    startGate.await();
                    // Mo phong khoa giao dich SELECT ... FOR UPDATE cap hang tren Document trong PostgreSQL
                    dbDocRowLock.lock();
                    try {
                        return circulationService.placeHold(HoldRequestDto.builder().documentId(document.getId()).build());
                    } finally {
                        dbDocRowLock.unlock();
                    }
                } finally {
                    SecurityContextHolder.clearContext();
                }
            }));
        }

        startGate.countDown();
        List<HoldResponseDto> results = new java.util.ArrayList<>();
        for (var f : futures) {
            results.add(f.get(5, java.util.concurrent.TimeUnit.SECONDS));
        }
        pool.shutdownNow();

        long readyCount = results.stream().filter(r -> HoldStatus.READY_FOR_PICKUP.name().equals(r.getStatus())).count();
        long waitingCount = results.stream().filter(r -> HoldStatus.WAITING.name().equals(r.getStatus())).count();
        assertEquals(1L, readyCount);
        assertEquals(threads - 1L, waitingCount);
        assertEquals(PhysicalCopyStatus.RESERVED.name(), copy1.getStatus());
    }

    @Test
    void borrowBooks_concurrentOnLastBorrowableCopy_shouldAllowOnlyOneBorrower() throws Exception {
        int threads = 5;
        java.util.concurrent.locks.ReentrantLock dbDocRowLock = new java.util.concurrent.locks.ReentrantLock();
        java.util.concurrent.atomic.AtomicLong circIdSeq = new java.util.concurrent.atomic.AtomicLong(500);
        java.util.Map<String, User> readersByCode = new java.util.concurrent.ConcurrentHashMap<>();
        List<User> userList = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            User u = User.builder()
                    .id(UUID.randomUUID())
                    .userCode("B22DCCN10" + i)
                    .email("borrower" + i + "@stu.ptit.edu.vn")
                    .fullName("Ban doc " + i)
                    .role("READER")
                    .userType("STUDENT")
                    .status("ACTIVE")
                    .build();
            readersByCode.put(u.getUserCode(), u);
            userList.add(u);
        }

        copy1.setStatus(PhysicalCopyStatus.AVAILABLE.name());
        copy1.setIsBorrowable(true);

        when(userRepository.findByUserCode(any(String.class))).thenAnswer(inv -> Optional.ofNullable(readersByCode.get(inv.getArgument(0))));
        when(userRepository.findById(librarian.getId())).thenReturn(Optional.of(librarian));
        when(circulationFineRepository.findByUserIdAndStatusOrderByCreatedAtDesc(any(UUID.class), any(String.class)))
                .thenReturn(Collections.emptyList());
        when(circulationRepository.countByUserIdAndReturnDateIsNull(any(UUID.class))).thenReturn(0L);
        when(physicalCopyRepository.findDocumentIdByBarcode("893524480001")).thenReturn(Optional.of(document.getId()));
        when(documentRepository.findByIdForUpdate(document.getId())).thenReturn(Optional.of(document));
        when(physicalCopyRepository.findByBarcodeForUpdate("893524480001")).thenReturn(Optional.of(copy1));
        when(circulationRepository.isUserCurrentlyBorrowingDocument(any(UUID.class), any(UUID.class))).thenReturn(false);
        when(holdQueueRepository.findByUserIdAndDocumentIdAndStatus(any(UUID.class), any(UUID.class), any(String.class)))
                .thenReturn(Optional.empty());
        when(loanPolicyRepository.findByUserTypeAndDocType("STUDENT", "TEXTBOOK")).thenReturn(Optional.of(readerPolicy));
        when(circulationRepository.save(any(Circulation.class))).thenAnswer(inv -> {
            Circulation c = inv.getArgument(0);
            c.setId(circIdSeq.incrementAndGet());
            return c;
        });

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.concurrent.CountDownLatch startGate = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger successes = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger rejectedCopyNotAvailable = new java.util.concurrent.atomic.AtomicInteger();
        List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();

        for (User u : userList) {
            futures.add(pool.submit(() -> {
                CustomUserDetails staffDetails = CustomUserDetails.builder()
                        .id(librarian.getId()).userCode(librarian.getUserCode()).email(librarian.getEmail())
                        .password("x").role("LIBRARIAN").status("ACTIVE").build();
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(staffDetails, null, staffDetails.getAuthorities()));
                try {
                    startGate.await();
                    dbDocRowLock.lock();
                    try {
                        circulationService.borrowBooks(BorrowRequestDto.builder()
                                .userCode(u.getUserCode())
                                .barcodes(List.of("893524480001"))
                                .build());
                        successes.incrementAndGet();
                    } catch (vn.edu.ptit.library.common.exception.AppException ex) {
                        if (ex.getErrorCode() == vn.edu.ptit.library.common.exception.ErrorCode.COPY_NOT_AVAILABLE) {
                            rejectedCopyNotAvailable.incrementAndGet();
                        } else {
                            throw ex;
                        }
                    } finally {
                        dbDocRowLock.unlock();
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } finally {
                    SecurityContextHolder.clearContext();
                }
            }));
        }

        startGate.countDown();
        for (var f : futures) {
            f.get(5, java.util.concurrent.TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertEquals(1, successes.get());
        assertEquals(threads - 1, rejectedCopyNotAvailable.get());
        assertEquals(PhysicalCopyStatus.BORROWED.name(), copy1.getStatus());
    }
}
