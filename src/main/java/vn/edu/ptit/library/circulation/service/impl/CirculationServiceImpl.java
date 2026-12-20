package vn.edu.ptit.library.circulation.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import vn.edu.ptit.library.config.CacheConfig;
import vn.edu.ptit.library.catalog.entity.Author;
import vn.edu.ptit.library.catalog.entity.Document;
import vn.edu.ptit.library.catalog.entity.DocumentAuthor;
import vn.edu.ptit.library.catalog.entity.PhysicalCopy;
import vn.edu.ptit.library.catalog.repository.DocumentAuthorRepository;
import vn.edu.ptit.library.catalog.repository.DocumentRepository;
import vn.edu.ptit.library.catalog.repository.PhysicalCopyRepository;
import vn.edu.ptit.library.circulation.dto.BorrowRequestDto;
import vn.edu.ptit.library.circulation.dto.BorrowResponseDto;
import vn.edu.ptit.library.circulation.dto.BorrowedItemDto;
import vn.edu.ptit.library.circulation.dto.CirculationHistoryItemDto;
import vn.edu.ptit.library.circulation.dto.CopyLookupDto;
import vn.edu.ptit.library.circulation.dto.StaffHoldItemDto;
import vn.edu.ptit.library.circulation.dto.FineItemDto;
import vn.edu.ptit.library.circulation.dto.FinePaymentResponseDto;
import vn.edu.ptit.library.circulation.dto.HoldCancelResponseDto;
import vn.edu.ptit.library.circulation.dto.HoldRequestDto;
import vn.edu.ptit.library.circulation.dto.HoldResponseDto;
import vn.edu.ptit.library.circulation.dto.MyHoldItemDto;
import vn.edu.ptit.library.circulation.dto.RenewRequestDto;
import vn.edu.ptit.library.circulation.dto.RenewResponseDto;
import vn.edu.ptit.library.circulation.dto.ReturnFineRequestDto;
import vn.edu.ptit.library.circulation.dto.ReturnRequestDto;
import vn.edu.ptit.library.circulation.dto.ReturnResponseDto;
import vn.edu.ptit.library.circulation.dto.UserFinesSummaryDto;
import vn.edu.ptit.library.circulation.entity.Circulation;
import vn.edu.ptit.library.circulation.entity.CirculationFine;
import vn.edu.ptit.library.circulation.entity.HoldQueue;
import vn.edu.ptit.library.circulation.entity.LoanPolicy;
import vn.edu.ptit.library.circulation.entity.PenaltyType;
import vn.edu.ptit.library.circulation.repository.CirculationFineRepository;
import vn.edu.ptit.library.circulation.repository.CirculationRepository;
import vn.edu.ptit.library.circulation.repository.CirculationSpecification;
import vn.edu.ptit.library.circulation.repository.HoldQueueRepository;
import vn.edu.ptit.library.circulation.repository.LoanPolicyRepository;
import vn.edu.ptit.library.circulation.repository.PenaltyTypeRepository;
import vn.edu.ptit.library.circulation.service.CirculationService;
import vn.edu.ptit.library.common.dto.PageResponse;
import vn.edu.ptit.library.common.dto.PaginationRequest;
import vn.edu.ptit.library.common.enums.BookReturnCondition;
import vn.edu.ptit.library.common.enums.FineStatus;
import vn.edu.ptit.library.common.enums.HoldStatus;
import vn.edu.ptit.library.common.enums.PhysicalCopyStatus;
import vn.edu.ptit.library.common.exception.AppException;
import vn.edu.ptit.library.common.exception.ErrorCode;
import vn.edu.ptit.library.common.util.SecurityUtils;
import vn.edu.ptit.library.notification.service.NotificationService;
import vn.edu.ptit.library.recommendation.event.InteractionRecordedEvent;
import vn.edu.ptit.library.security.CustomUserDetails;
import vn.edu.ptit.library.user.entity.User;
import vn.edu.ptit.library.user.repository.UserRepository;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class CirculationServiceImpl implements CirculationService {

    // Chi dung khi giao ban sach cho nguoi dang cho luc tra sach ma thieu chinh sach:
    // khong duoc chan viec tra sach vi cau hinh thieu. Muon, gia han, dat truoc deu bat buoc co chinh sach.
    private static final int FALLBACK_HOLD_EXPIRY_DAYS = 3;

    private final CirculationRepository circulationRepository;
    private final PhysicalCopyRepository physicalCopyRepository;
    private final DocumentRepository documentRepository;
    private final UserRepository userRepository;
    private final LoanPolicyRepository loanPolicyRepository;
    private final HoldQueueRepository holdQueueRepository;
    private final CirculationFineRepository circulationFineRepository;
    private final PenaltyTypeRepository penaltyTypeRepository;
    private final DocumentAuthorRepository documentAuthorRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final NotificationService notificationService;

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheConfig.CATALOG_SEARCH, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.DOCUMENT_DETAILS, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.SIMILAR_BOOKS, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.ANALYTICS_OVERVIEW, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.POPULAR_DOCUMENTS, allEntries = true)
    })
    public BorrowResponseDto borrowBooks(BorrowRequestDto request) {
        String code = request.getUserCode().trim();
        User user = userRepository.findByUserCode(code)
                .or(() -> userRepository.findByEmail(code))
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND,
                        "Không tìm thấy bạn đọc với mã: " + code));

        if ("LOCKED".equalsIgnoreCase(user.getStatus()) || "INACTIVE".equalsIgnoreCase(user.getStatus())) {
            throw new AppException(ErrorCode.FORBIDDEN, "Tài khoản bạn đọc hiện đang bị khóa hoặc ngừng hoạt động");
        }

        OffsetDateTime now = OffsetDateTime.now();
        if (user.getCardExpiry() != null && user.getCardExpiry().isBefore(now)) {
            throw new AppException(ErrorCode.USER_CARD_EXPIRED);
        }

        List<String> warnings = new ArrayList<>();

        assertNoUnpaidFines(user, "mượn");

        User librarian = SecurityUtils.getCurrentUserDetails()
                .flatMap(u -> userRepository.findById(u.getId()))
                .orElse(null);

        long currentActiveLoans = circulationRepository.countByUserIdAndReturnDateIsNull(user.getId());
        List<BorrowedItemDto> borrowedItems = new ArrayList<>();

        // Sap xep ma vach theo thu tu xac dinh de tranh deadlock khi nhieu phien cung muon nhieu cuon
        Set<String> uniqueBarcodes = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String bc : request.getBarcodes()) {
            if (StringUtils.hasText(bc)) {
                uniqueBarcodes.add(bc.trim());
            }
        }

        // Thu tu khoa nhat quan tren toan he thong: Document (FOR UPDATE) -> PhysicalCopy (FOR UPDATE)
        // Chi doc scalar documentId truoc khi khoa de tranh nap entity PhysicalCopy cu vao Hibernate L1 cache
        Set<UUID> documentIdsToLock = new TreeSet<>();
        for (String barcode : uniqueBarcodes) {
            UUID docId = physicalCopyRepository.findDocumentIdByBarcode(barcode)
                    .orElseThrow(() -> new AppException(ErrorCode.PHYSICAL_COPY_NOT_FOUND,
                            "Không tìm thấy cuốn sách với mã vạch: " + barcode));
            documentIdsToLock.add(docId);
        }
        for (UUID docId : documentIdsToLock) {
            Document lockedDoc = documentRepository.findByIdForUpdate(docId)
                    .orElseThrow(() -> new AppException(ErrorCode.DOCUMENT_NOT_FOUND));
            expireOverduePickupsForDocument(lockedDoc, now);
        }

        Set<UUID> batchDocumentIds = new HashSet<>();

        for (String barcode : uniqueBarcodes) {
            PhysicalCopy copy = physicalCopyRepository.findByBarcodeForUpdate(barcode)
                    .orElseThrow(() -> new AppException(ErrorCode.PHYSICAL_COPY_NOT_FOUND,
                            "Không tìm thấy cuốn sách với mã vạch: " + barcode));

            if (!copy.isBorrowableCopy()) {
                throw new AppException(ErrorCode.COPY_NOT_BORROWABLE,
                        "Cuốn sách " + barcode + " thuộc phòng đọc tại chỗ, không được phép mượn về");
            }

            Document document = copy.getDocument();

            if (!batchDocumentIds.add(document.getId())) {
                throw new AppException(ErrorCode.ALREADY_BORROWING_DOCUMENT,
                        "Không thể mượn cùng lúc 2 bản của cùng một đầu sách: " + document.getTitle());
            }

            if (circulationRepository.isUserCurrentlyBorrowingDocument(user.getId(), document.getId())) {
                throw new AppException(ErrorCode.ALREADY_BORROWING_DOCUMENT,
                        "Bạn đọc hiện đang mượn một bản của đầu sách \"" + document.getTitle() + "\"");
            }

            // Kiem tra trang thai sach vat ly (AVAILABLE hoac RESERVED cho chinh ban doc nay)
            if (PhysicalCopyStatus.RESERVED.name().equalsIgnoreCase(copy.getStatus())) {
                HoldQueue readyHold = holdQueueRepository
                        .findByPhysicalCopyIdAndStatus(copy.getId(), HoldStatus.READY_FOR_PICKUP.name())
                        .orElse(null);
                if (readyHold == null || !readyHold.getUser().getId().equals(user.getId())) {
                    throw new AppException(ErrorCode.COPY_NOT_AVAILABLE,
                            "Cuốn sách " + barcode + " đang được giữ đặt trước cho bạn đọc khác");
                }
                readyHold.setStatus(HoldStatus.FULFILLED.name());
                holdQueueRepository.save(readyHold);
            } else if (PhysicalCopyStatus.AVAILABLE.name().equalsIgnoreCase(copy.getStatus())) {
                // Neu ban doc nay co yeu cau WAITING cho dau sach nay thi tu dong chuyen sang FULFILLED
                holdQueueRepository.findByUserIdAndDocumentIdAndStatus(
                        user.getId(), document.getId(), HoldStatus.WAITING.name()
                ).ifPresent(waitingHold -> {
                    Integer pos = waitingHold.getQueuePosition();
                    waitingHold.setStatus(HoldStatus.FULFILLED.name());
                    waitingHold.setPhysicalCopy(copy);
                    holdQueueRepository.save(waitingHold);
                    if (pos != null) {
                        holdQueueRepository.decrementQueuePositionsAfter(document.getId(), pos);
                    }
                });
            } else {
                throw new AppException(ErrorCode.COPY_NOT_AVAILABLE,
                        "Cuốn sách " + barcode + " hiện không sẵn sàng để mượn (Trạng thái: " + copy.getStatus() + ")");
            }

            LoanPolicy policy = requirePolicy(user, document);
            int maxLoans = policy.getMaxLoans();
            int loanDays = policy.getLoanDays();

            // Nội quy: không được giữ quá số cuốn tối đa của chính sách
            currentActiveLoans++;
            if (currentActiveLoans > maxLoans) {
                throw new AppException(ErrorCode.LOAN_LIMIT_EXCEEDED, String.format(
                        "Bạn đọc đã đạt số lượng mượn tối đa theo quy định (%d cuốn), không thể mượn thêm %s",
                        maxLoans, barcode));
            }

            OffsetDateTime dueDate = now.plusDays(loanDays);

            Circulation circulation = Circulation.builder()
                    .user(user)
                    .physicalCopy(copy)
                    .issuedBy(librarian)
                    .borrowDate(now)
                    .dueDate(dueDate)
                    .borrowNote(request.getBorrowNote())
                    .renewalsCount(0)
                    .build();

            copy.setStatus(PhysicalCopyStatus.BORROWED.name());
            physicalCopyRepository.saveAndFlush(copy);

            Circulation savedCirculation = circulationRepository.save(circulation);
            eventPublisher.publishEvent(InteractionRecordedEvent.borrow(user.getId(), document.getId()));

            borrowedItems.add(BorrowedItemDto.builder()
                    .circulationId(savedCirculation.getId())
                    .barcode(copy.getBarcode())
                    .documentId(document.getId())
                    .documentTitle(document.getTitle())
                    .borrowDate(now)
                    .dueDate(dueDate)
                    .status(PhysicalCopyStatus.BORROWED.name())
                    .build());
        }

        return BorrowResponseDto.builder()
                .userCode(user.getUserCode())
                .fullName(user.getFullName())
                .totalBorrowed(borrowedItems.size())
                .currentActiveLoans(currentActiveLoans)
                .items(borrowedItems)
                .warnings(warnings)
                .build();
    }

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheConfig.CATALOG_SEARCH, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.DOCUMENT_DETAILS, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.SIMILAR_BOOKS, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.ANALYTICS_OVERVIEW, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.POPULAR_DOCUMENTS, allEntries = true)
    })
    public ReturnResponseDto returnBook(ReturnRequestDto request) {
        String barcode = request.getBarcode().trim();
        UUID docId = physicalCopyRepository.findDocumentIdByBarcode(barcode)
                .orElseThrow(() -> new AppException(ErrorCode.PHYSICAL_COPY_NOT_FOUND,
                        "Không tìm thấy cuốn sách với mã vạch: " + barcode));

        documentRepository.findByIdForUpdate(docId);

        PhysicalCopy copy = physicalCopyRepository.findByBarcodeForUpdate(barcode)
                .orElseThrow(() -> new AppException(ErrorCode.PHYSICAL_COPY_NOT_FOUND,
                        "Không tìm thấy cuốn sách với mã vạch: " + barcode));

        Circulation circulation = circulationRepository.findByPhysicalCopyIdAndReturnDateIsNull(copy.getId())
                .orElseThrow(() -> new AppException(ErrorCode.LOAN_NOT_FOUND,
                        "Cuốn sách với mã vạch " + barcode + " hiện không có lượt mượn nào đang mở"));

        OffsetDateTime now = OffsetDateTime.now();
        circulation.setReturnDate(now);
        circulation.setReturnNote(request.getReturnNote());

        long overdueDays = 0;
        if (circulation.getDueDate() != null && now.isAfter(circulation.getDueDate())) {
            overdueDays = ChronoUnit.DAYS.between(toLocalDate(circulation.getDueDate()), now.toLocalDate());
            if (overdueDays <= 0) {
                overdueDays = 1;
            }
        }

        List<FineItemDto> generatedFines = new ArrayList<>();
        long totalFineAmount = 0L;
        Document document = copy.getDocument();

        // 1. Phat qua han (neu co)
        if (overdueDays > 0) {
            PenaltyType overduePenalty = getOrCreatePenaltyType(
                    "OVERDUE", "Phạt trả sách quá hạn", "Ngày", 2000L);
            long unitPrice = overduePenalty.getUnitPrice() != null ? overduePenalty.getUnitPrice() : 2000L;
            long amount = overdueDays * unitPrice;

            CirculationFine fine = CirculationFine.builder()
                    .circulation(circulation)
                    .penaltyType(overduePenalty)
                    .quantity((int) overdueDays)
                    .fineAmount(amount)
                    .status(FineStatus.UNPAID.name())
                    .note("Trả sách quá hạn " + overdueDays + " ngày")
                    .build();

            CirculationFine savedFine = circulationFineRepository.save(fine);
            generatedFines.add(toFineItemDto(savedFine, copy.getBarcode(), document.getTitle()));
            totalFineAmount += amount;
        }

        // 2. Xu ly cac khoan phat vi pham / hu hong / mat sach / phat them
        BookReturnCondition condition = request.getCondition() != null
                ? request.getCondition()
                : BookReturnCondition.NORMAL;
        BookReturnCondition effectiveCondition = condition;

        boolean hasStructuredFines = request.getFines() != null && !request.getFines().isEmpty();
        if (hasStructuredFines) {
            for (ReturnFineRequestDto fineReq : request.getFines()) {
                if (fineReq == null) {
                    continue;
                }
                if (fineReq.getPenaltyTypeId() != null) {
                    PenaltyType penaltyType = penaltyTypeRepository.findById(fineReq.getPenaltyTypeId())
                            .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND,
                                    "Không tìm thấy loại hình phạt với ID: " + fineReq.getPenaltyTypeId()));

                    if ("OVERDUE".equalsIgnoreCase(penaltyType.getCode()) && overdueDays > 0) {
                        continue;
                    }

                    if ("LOST".equalsIgnoreCase(penaltyType.getCode())) {
                        effectiveCondition = BookReturnCondition.LOST;
                    } else if ("DAMAGED".equalsIgnoreCase(penaltyType.getCode())
                            && effectiveCondition != BookReturnCondition.LOST) {
                        effectiveCondition = BookReturnCondition.DAMAGED;
                    }

                    int qty = (fineReq.getQuantity() != null && fineReq.getQuantity() > 0) ? fineReq.getQuantity() : 1;
                    long unitPrice = penaltyType.getUnitPrice() != null ? penaltyType.getUnitPrice() : 0L;
                    long amount = unitPrice > 0
                            ? unitPrice * qty
                            : (fineReq.getCustomAmount() != null && fineReq.getCustomAmount() > 0 ? fineReq.getCustomAmount() : 0L);

                    if (amount > 0) {
                        String fineNote = StringUtils.hasText(fineReq.getNote())
                                ? fineReq.getNote().trim()
                                : penaltyType.getName();

                        CirculationFine fine = CirculationFine.builder()
                                .circulation(circulation)
                                .penaltyType(penaltyType)
                                .quantity(qty)
                                .fineAmount(amount)
                                .status(FineStatus.UNPAID.name())
                                .note(fineNote)
                                .build();

                        CirculationFine savedFine = circulationFineRepository.save(fine);
                        generatedFines.add(toFineItemDto(savedFine, copy.getBarcode(), document.getTitle()));
                        totalFineAmount += amount;
                    }
                } else {
                    long customAmount = fineReq.getCustomAmount() != null ? fineReq.getCustomAmount() : 0L;
                    if (customAmount > 0) {
                        PenaltyType otherPenalty = getOrCreatePenaltyType(
                                "OTHER", "Phạt thêm tại quầy", "Lần", 0L);
                        String fineNote = StringUtils.hasText(fineReq.getNote())
                                ? fineReq.getNote().trim()
                                : (StringUtils.hasText(request.getReturnNote())
                                        ? request.getReturnNote().trim()
                                        : otherPenalty.getName());

                        CirculationFine extraFine = CirculationFine.builder()
                                .circulation(circulation)
                                .penaltyType(otherPenalty)
                                .quantity(1)
                                .fineAmount(customAmount)
                                .status(FineStatus.UNPAID.name())
                                .note(fineNote)
                                .build();

                        CirculationFine savedExtra = circulationFineRepository.save(extraFine);
                        generatedFines.add(toFineItemDto(savedExtra, copy.getBarcode(), document.getTitle()));
                        totalFineAmount += customAmount;
                    }
                }
            }
        } else {
            if (condition == BookReturnCondition.DAMAGED) {
                PenaltyType damagedPenalty = getOrCreatePenaltyType(
                        "DAMAGED", "Phạt làm rách hoặc hư hỏng sách", "Cuốn", 50000L);
                long unitPrice = damagedPenalty.getUnitPrice() != null ? damagedPenalty.getUnitPrice() : 50000L;

                CirculationFine fine = CirculationFine.builder()
                        .circulation(circulation)
                        .penaltyType(damagedPenalty)
                        .quantity(1)
                        .fineAmount(unitPrice)
                        .status(FineStatus.UNPAID.name())
                        .note(StringUtils.hasText(request.getReturnNote())
                                ? request.getReturnNote()
                                : "Sách bị rách/hư hỏng khi trả")
                        .build();

                CirculationFine savedFine = circulationFineRepository.save(fine);
                generatedFines.add(toFineItemDto(savedFine, copy.getBarcode(), document.getTitle()));
                totalFineAmount += unitPrice;
            } else if (condition == BookReturnCondition.LOST) {
                PenaltyType lostPenalty = getOrCreatePenaltyType(
                        "LOST", "Phạt làm mất sách", "Cuốn", 200000L);
                long unitPrice = lostPenalty.getUnitPrice() != null ? lostPenalty.getUnitPrice() : 200000L;

                CirculationFine fine = CirculationFine.builder()
                        .circulation(circulation)
                        .penaltyType(lostPenalty)
                        .quantity(1)
                        .fineAmount(unitPrice)
                        .status(FineStatus.UNPAID.name())
                        .note(StringUtils.hasText(request.getReturnNote())
                                ? request.getReturnNote()
                                : "Làm mất sách")
                        .build();

                CirculationFine savedFine = circulationFineRepository.save(fine);
                generatedFines.add(toFineItemDto(savedFine, copy.getBarcode(), document.getTitle()));
                totalFineAmount += unitPrice;
            }

            // 2b. Phat bo sung tai quay (tuong thich nguoc voi API cu)
            boolean hasAdditionalFine = (request.getAdditionalFineAmount() != null && request.getAdditionalFineAmount() > 0)
                    || request.getAdditionalPenaltyTypeId() != null;
            if (hasAdditionalFine) {
                PenaltyType additionalPenalty;
                if (request.getAdditionalPenaltyTypeId() != null) {
                    additionalPenalty = penaltyTypeRepository.findById(request.getAdditionalPenaltyTypeId())
                            .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND,
                                    "Không tìm thấy loại hình phạt bổ sung với ID: " + request.getAdditionalPenaltyTypeId()));
                } else {
                    additionalPenalty = getOrCreatePenaltyType(
                            "OTHER", "Phạt bổ sung tại quầy", "Lần", 0L);
                }

                long additionalAmount = (request.getAdditionalFineAmount() != null && request.getAdditionalFineAmount() > 0)
                        ? request.getAdditionalFineAmount()
                        : (additionalPenalty.getUnitPrice() != null ? additionalPenalty.getUnitPrice() : 0L);

                if (additionalAmount > 0) {
                    String fineNote = StringUtils.hasText(request.getAdditionalFineNote())
                            ? request.getAdditionalFineNote().trim()
                            : (StringUtils.hasText(request.getReturnNote())
                                    ? request.getReturnNote().trim()
                                    : additionalPenalty.getName());

                    CirculationFine extraFine = CirculationFine.builder()
                            .circulation(circulation)
                            .penaltyType(additionalPenalty)
                            .quantity(1)
                            .fineAmount(additionalAmount)
                            .status(FineStatus.UNPAID.name())
                            .note(fineNote)
                            .build();

                    CirculationFine savedExtraFine = circulationFineRepository.save(extraFine);
                    generatedFines.add(toFineItemDto(savedExtraFine, copy.getBarcode(), document.getTitle()));
                    totalFineAmount += additionalAmount;
                }
            }
        }

        // 3. Cap nhat trang thai ban sach & kiem tra hang cho dat truoc (HoldQueue)
        String assignedHoldUserCode = null;
        if (effectiveCondition == BookReturnCondition.LOST) {
            copy.setStatus(PhysicalCopyStatus.LOST.name());
        } else if (effectiveCondition == BookReturnCondition.DAMAGED) {
            copy.setStatus(PhysicalCopyStatus.DAMAGED.name());
        } else if (copy.isBorrowableCopy()) {
            Optional<HoldQueue> waitingHoldOpt = holdQueueRepository
                    .findFirstByDocumentIdAndStatusOrderByQueuePositionAsc(document.getId(), HoldStatus.WAITING.name());

            if (waitingHoldOpt.isPresent()) {
                HoldQueue nextHold = waitingHoldOpt.get();
                Integer oldPos = nextHold.getQueuePosition();

                int holdExpiryDays = resolveHoldExpiryDays(nextHold.getUser(), document);

                nextHold.setStatus(HoldStatus.READY_FOR_PICKUP.name());
                nextHold.setPhysicalCopy(copy);
                nextHold.setReadyDate(now);
                nextHold.setPickupDeadline(now.plusDays(holdExpiryDays));
                holdQueueRepository.save(nextHold);

                if (oldPos != null) {
                    holdQueueRepository.decrementQueuePositionsAfter(document.getId(), oldPos);
                }

                copy.setStatus(PhysicalCopyStatus.RESERVED.name());
                assignedHoldUserCode = nextHold.getUser().getUserCode();

                notificationService.queueNotification(
                        nextHold.getUser().getId(),
                        null,
                        nextHold.getId(),
                        "IN_APP",
                        "HOLD_READY",
                        String.format("Tài liệu \"%s\" (mã vạch %s) đã sẵn sàng nhận tại quầy đến hết ngày %s.",
                                document.getTitle(),
                                copy.getBarcode(),
                                nextHold.getPickupDeadline().toLocalDate())
                );
            } else {
                copy.setStatus(PhysicalCopyStatus.AVAILABLE.name());
            }
        } else {
            copy.setStatus(PhysicalCopyStatus.AVAILABLE.name());
        }

        physicalCopyRepository.save(copy);
        circulationRepository.save(circulation);

        return ReturnResponseDto.builder()
                .circulationId(circulation.getId())
                .barcode(copy.getBarcode())
                .documentId(document.getId())
                .documentTitle(document.getTitle())
                .userCode(circulation.getUser().getUserCode())
                .borrowDate(circulation.getBorrowDate())
                .dueDate(circulation.getDueDate())
                .returnDate(now)
                .overdueDays(overdueDays)
                .totalFineAmount(totalFineAmount)
                .updatedCopyStatus(copy.getStatus())
                .assignedHoldUserCode(assignedHoldUserCode)
                .generatedFines(generatedFines)
                .build();
    }

    @Override
    @Transactional
    public RenewResponseDto renewLoan(RenewRequestDto request) {
        Circulation circulation;
        if (request.getCirculationId() != null) {
            circulation = circulationRepository.findById(request.getCirculationId())
                    .orElseThrow(() -> new AppException(ErrorCode.LOAN_NOT_FOUND));
        } else if (StringUtils.hasText(request.getBarcode())) {
            circulation = circulationRepository.findActiveLoanByBarcode(request.getBarcode().trim())
                    .orElseThrow(() -> new AppException(ErrorCode.LOAN_NOT_FOUND,
                            "Không tìm thấy lượt mượn đang hoạt động cho mã vạch: " + request.getBarcode()));
        } else {
            throw new AppException(ErrorCode.INVALID_REQUEST,
                    "Vui lòng truyền mã vạch của sách (barcode) hoặc ID lượt mượn (circulationId)");
        }

        if (circulation.getReturnDate() != null) {
            throw new AppException(ErrorCode.ALREADY_RETURNED);
        }

        // Kiem tra phan quyen: Neu la READER thi chi duoc gia han luot muon cua chinh minh
        CustomUserDetails currentUser = SecurityUtils.getCurrentUserDetails()
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHORIZED));
        boolean isStaff = "LIBRARIAN".equalsIgnoreCase(currentUser.getRole())
                || "ADMIN".equalsIgnoreCase(currentUser.getRole());

        if (!isStaff && !circulation.getUser().getId().equals(currentUser.getId())) {
            throw new AppException(ErrorCode.FORBIDDEN,
                    "Bạn đọc chỉ được phép gia hạn tài liệu do chính mình đang mượn");
        }

        OffsetDateTime now = OffsetDateTime.now();
        if (circulation.getDueDate() != null && now.isAfter(circulation.getDueDate())) {
            throw new AppException(ErrorCode.CANNOT_RENEW_OVERDUE);
        }
        assertNoUnpaidFines(circulation.getUser(), "gia hạn");

        PhysicalCopy copy = circulation.getPhysicalCopy();
        Document document = copy.getDocument();

        // Neu dau sach dang co ban doc khac xep hang cho va kho da het sach muon AVAILABLE thi khong cho gia han
        long waitingHolds = holdQueueRepository.countByDocumentIdAndStatus(document.getId(), HoldStatus.WAITING.name());
        long availableBorrowableCopies = physicalCopyRepository.countByDocumentIdAndStatusAndIsBorrowableTrue(
                document.getId(), PhysicalCopyStatus.AVAILABLE.name());
        if (waitingHolds > 0 && availableBorrowableCopies == 0) {
            throw new AppException(ErrorCode.CANNOT_RENEW_ON_HOLD);
        }

        LoanPolicy policy = requirePolicy(circulation.getUser(), document);
        int maxRenewals = policy.getMaxRenewals();
        int loanDays = policy.getLoanDays();

        int currentRenewals = circulation.getRenewalsCount() != null ? circulation.getRenewalsCount() : 0;
        OffsetDateTime oldDueDate = circulation.getDueDate() != null ? circulation.getDueDate() : now;

        if (currentRenewals >= maxRenewals) {
            return RenewResponseDto.builder()
                    .circulationId(circulation.getId())
                    .barcode(copy.getBarcode())
                    .documentTitle(document.getTitle())
                    .oldDueDate(oldDueDate)
                    .newDueDate(oldDueDate)
                    .renewalsCount(currentRenewals)
                    .maxRenewals(maxRenewals)
                    .renewalStatus("EXCEEDED_MAX_RENEWALS")
                    .message("Vượt quá số lần gia hạn tối đa cho phép (" + maxRenewals + " lần)")
                    .build();
        }

        OffsetDateTime newDueDate = oldDueDate.plusDays(loanDays);
        circulation.setRenewalsCount(currentRenewals + 1);
        circulation.setDueDate(newDueDate);
        circulationRepository.save(circulation);

        return RenewResponseDto.builder()
                .circulationId(circulation.getId())
                .barcode(copy.getBarcode())
                .documentTitle(document.getTitle())
                .oldDueDate(oldDueDate)
                .newDueDate(newDueDate)
                .renewalsCount(circulation.getRenewalsCount())
                .maxRenewals(maxRenewals)
                .renewalStatus("SUCCESS")
                .message("Gia hạn tài liệu thành công thêm " + loanDays + " ngày")
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<CirculationHistoryItemDto> getMyCirculationHistory(String status, PaginationRequest request) {
        return getMyCirculationHistory(status, null, null, request);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<CirculationHistoryItemDto> getMyCirculationHistory(
            String status, LocalDate fromDate, LocalDate toDate, PaginationRequest request) {
        UUID currentUserId = SecurityUtils.getCurrentUserIdOrThrow();
        return getCirculationHistoryForUser(currentUserId, status, fromDate, toDate, request);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<CirculationHistoryItemDto> getUserCirculationHistory(UUID userId, String status, PaginationRequest request) {
        if (!userRepository.existsById(userId)) {
            throw new AppException(ErrorCode.USER_NOT_FOUND);
        }
        return getCirculationHistoryForUser(userId, status, null, null, request);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<CirculationHistoryItemDto> searchCirculationRecords(
            String keyword, String status, LocalDate fromDate, LocalDate toDate, PaginationRequest request) {
        Pageable pageable = buildCirculationPageable(request);
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime startDateTime = toStartOfDay(fromDate);
        OffsetDateTime endDateTime = toEndOfDay(toDate);

        Page<Circulation> page = circulationRepository.findAll(
                CirculationSpecification.filter(null, keyword, status, startDateTime, endDateTime, now),
                pageable);
        return mapCirculationPage(page, now);
    }

    private PageResponse<CirculationHistoryItemDto> getCirculationHistoryForUser(
            UUID userId, String status, LocalDate fromDate, LocalDate toDate, PaginationRequest request) {
        Pageable pageable = buildCirculationPageable(request);
        OffsetDateTime now = OffsetDateTime.now();
        Page<Circulation> page;

        if (fromDate != null || toDate != null) {
            page = circulationRepository.findAll(
                    CirculationSpecification.filter(userId, null, status, toStartOfDay(fromDate), toEndOfDay(toDate), now),
                    pageable);
        } else if ("BORROWING".equalsIgnoreCase(status)) {
            page = circulationRepository.findByUserIdAndReturnDateIsNull(userId, pageable);
        } else if ("RETURNED".equalsIgnoreCase(status)) {
            page = circulationRepository.findByUserIdAndReturnDateIsNotNull(userId, pageable);
        } else if ("OVERDUE".equalsIgnoreCase(status)) {
            page = circulationRepository.findOverdueByUserId(userId, now, pageable);
        } else {
            page = circulationRepository.findByUserId(userId, pageable);
        }

        return mapCirculationPage(page, now);
    }

    private Pageable buildCirculationPageable(PaginationRequest request) {
        // Bang circulation su dung cot borrowDate thay vi createdAt
        String sortBy = request.getSortBy();
        if (!StringUtils.hasText(sortBy) || "createdAt".equalsIgnoreCase(sortBy)) {
            sortBy = "borrowDate";
        }
        Sort sort = "asc".equalsIgnoreCase(request.getSortDir())
                ? Sort.by(sortBy).ascending()
                : Sort.by(sortBy).descending();
        return PageRequest.of(request.getPage(), request.getSize(), sort);
    }

    /** Nội quy: còn nợ phạt thì tạm dừng quyền mượn / gia hạn / đặt trước cho đến khi thanh toán. */
    private void assertNoUnpaidFines(User user, String action) {
        List<CirculationFine> unpaidFines = circulationFineRepository
                .findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), FineStatus.UNPAID.name());
        if (unpaidFines.isEmpty()) {
            return;
        }
        long totalUnpaid = unpaidFines.stream()
                .mapToLong(f -> f.getFineAmount() != null ? f.getFineAmount() : 0L)
                .sum();
        throw new AppException(ErrorCode.UNPAID_FINES, String.format(
                "Bạn đọc đang có %d khoản phạt chưa thanh toán (Tổng: %,d VNĐ), cần thanh toán trước khi %s",
                unpaidFines.size(), totalUnpaid, action));
    }

    /** Ngày theo múi giờ máy chủ: DB trả thời điểm ở UTC, phải đổi về cùng múi giờ với now() trước khi so ngày. */
    private static LocalDate toLocalDate(OffsetDateTime time) {
        return time.atZoneSameInstant(ZoneId.systemDefault()).toLocalDate();
    }

    private OffsetDateTime toStartOfDay(LocalDate date) {
        if (date == null) {
            return null;
        }
        return date.atStartOfDay(ZoneId.systemDefault()).toOffsetDateTime();
    }

    private OffsetDateTime toEndOfDay(LocalDate date) {
        if (date == null) {
            return null;
        }
        return date.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toOffsetDateTime().minusNanos(1);
    }

    private PageResponse<CirculationHistoryItemDto> mapCirculationPage(Page<Circulation> page, OffsetDateTime now) {
        List<Circulation> loans = page.getContent();
        if (loans.isEmpty()) {
            return PageResponse.from(page, c -> null);
        }

        List<Long> circulationIds = loans.stream()
                .map(Circulation::getId)
                .toList();

        Map<Long, List<CirculationFine>> fineEntitiesByCirculationId = new HashMap<>();
        for (CirculationFine fine : circulationFineRepository.findByCirculationIdInWithDetails(circulationIds)) {
            if (fine.getCirculation() != null && fine.getCirculation().getId() != null) {
                fineEntitiesByCirculationId
                        .computeIfAbsent(fine.getCirculation().getId(), k -> new ArrayList<>())
                        .add(fine);
            }
        }

        return PageResponse.from(page, c -> {
            PhysicalCopy copy = c.getPhysicalCopy();
            Document doc = copy.getDocument();
            User borrower = c.getUser();

            String loanStatus;
            if (c.getReturnDate() != null) {
                loanStatus = (c.getDueDate() != null && c.getReturnDate().isAfter(c.getDueDate()))
                        ? "RETURNED_LATE"
                        : "RETURNED";
            } else {
                loanStatus = (c.getDueDate() != null && now.isAfter(c.getDueDate()))
                        ? "OVERDUE"
                        : "BORROWING";
            }

            List<CirculationFine> fineEntities = fineEntitiesByCirculationId.getOrDefault(c.getId(), List.of());
            List<FineItemDto> fineDtos = fineEntities.stream()
                    .map(f -> toFineItemDto(f, copy.getBarcode(), doc.getTitle()))
                    .toList();
            long fineSum = fineEntities.stream()
                    .mapToLong(f -> f.getFineAmount() != null ? f.getFineAmount() : 0L)
                    .sum();

            return CirculationHistoryItemDto.builder()
                    .circulationId(c.getId())
                    .documentId(doc.getId())
                    .documentTitle(doc.getTitle())
                    .barcode(copy.getBarcode())
                    .callNumber(copy.getCallNumber())
                    .shelfLocation(copy.getShelfLocation())
                    .userId(borrower != null ? borrower.getId() : null)
                    .userCode(borrower != null ? borrower.getUserCode() : null)
                    .userFullName(borrower != null ? borrower.getFullName() : null)
                    .userEmail(borrower != null ? borrower.getEmail() : null)
                    .borrowDate(c.getBorrowDate())
                    .dueDate(c.getDueDate())
                    .returnDate(c.getReturnDate())
                    .borrowNote(c.getBorrowNote())
                    .returnNote(c.getReturnNote())
                    .renewalsCount(c.getRenewalsCount() != null ? c.getRenewalsCount() : 0)
                    .status(loanStatus)
                    .fineAmount(fineSum)
                    .fines(fineDtos)
                    .build();
        });
    }

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheConfig.CATALOG_SEARCH, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.DOCUMENT_DETAILS, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.SIMILAR_BOOKS, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.ANALYTICS_OVERVIEW, allEntries = true)
    })
    public HoldResponseDto placeHold(HoldRequestDto request) {
        UUID userId = SecurityUtils.getCurrentUserIdOrThrow();
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        if ("LOCKED".equalsIgnoreCase(user.getStatus()) || "INACTIVE".equalsIgnoreCase(user.getStatus())) {
            throw new AppException(ErrorCode.FORBIDDEN, "Tài khoản bạn đọc hiện đang bị khóa hoặc ngừng hoạt động");
        }

        OffsetDateTime now = OffsetDateTime.now();
        if (user.getCardExpiry() != null && user.getCardExpiry().isBefore(now)) {
            throw new AppException(ErrorCode.USER_CARD_EXPIRED);
        }

        assertNoUnpaidFines(user, "đặt trước");

        // Khoa bi quan tren Document de tuan tu hoa tranh chap khi nhieu nguoi cung giu/muon cuon cuoi cung
        Document document = documentRepository.findByIdForUpdate(request.getDocumentId())
                .orElseThrow(() -> new AppException(ErrorCode.DOCUMENT_NOT_FOUND));

        long totalBorrowableCopies = physicalCopyRepository.countByDocumentIdAndIsBorrowableTrue(document.getId());
        if (totalBorrowableCopies <= 0) {
            throw new AppException(ErrorCode.NO_BORROWABLE_COPIES,
                    "Tài liệu \"" + document.getTitle() + "\" không có bản sách mượn để giữ hoặc đặt trước");
        }

        // Giai phong ngay cac luot giu da qua han cua dau sach nay truoc khi phan bo ban moi
        expireOverduePickupsForDocument(document, now);

        if (circulationRepository.isUserCurrentlyBorrowingDocument(userId, document.getId())) {
            throw new AppException(ErrorCode.ALREADY_BORROWING_DOCUMENT);
        }

        if (holdQueueRepository.findActiveHoldByUserAndDocument(userId, document.getId()).isPresent()) {
            throw new AppException(ErrorCode.HOLD_ALREADY_EXISTS);
        }

        // Chi kiem tra va khoa cac ban SACH MUON (is_borrowable = true) dang AVAILABLE
        List<PhysicalCopy> availableBorrowableCopies =
                physicalCopyRepository.findAvailableBorrowableCopiesForUpdate(document.getId());

        if (!availableBorrowableCopies.isEmpty()) {
            PhysicalCopy reservedCopy = availableBorrowableCopies.get(0);
            reservedCopy.setStatus(PhysicalCopyStatus.RESERVED.name());
            physicalCopyRepository.saveAndFlush(reservedCopy);

            int holdExpiryDays = requirePolicy(user, document).getHoldExpiryDays();
            OffsetDateTime pickupDeadline = now.plusDays(holdExpiryDays);

            HoldQueue hold = HoldQueue.builder()
                    .user(user)
                    .document(document)
                    .physicalCopy(reservedCopy)
                    .queuePosition(null)
                    .requestDate(now)
                    .readyDate(now)
                    .pickupDeadline(pickupDeadline)
                    .status(HoldStatus.READY_FOR_PICKUP.name())
                    .build();

            HoldQueue savedHold = holdQueueRepository.save(hold);

            notificationService.queueNotification(
                    userId,
                    null,
                    savedHold.getId(),
                    "IN_APP",
                    "HOLD_READY",
                    String.format("Bạn đã giữ thành công tài liệu \"%s\" (mã vạch %s). Vui lòng đến quầy nhận trực tiếp trước hết ngày %s.",
                            document.getTitle(),
                            reservedCopy.getBarcode(),
                            pickupDeadline.toLocalDate())
            );

            return HoldResponseDto.builder()
                    .holdId(savedHold.getId())
                    .documentId(document.getId())
                    .documentTitle(document.getTitle())
                    .queuePosition(null)
                    .requestDate(now)
                    .readyDate(now)
                    .pickupDeadline(pickupDeadline)
                    .barcode(reservedCopy.getBarcode())
                    .shelfLocation(reservedCopy.getShelfLocation())
                    .status(savedHold.getStatus())
                    .build();
        }

        int nextPosition = holdQueueRepository.getNextQueuePosition(document.getId());
        OffsetDateTime estimatedAvailableDate = calculateEstimatedAvailableDate(document.getId(), nextPosition, now);

        HoldQueue hold = HoldQueue.builder()
                .user(user)
                .document(document)
                .queuePosition(nextPosition)
                .requestDate(now)
                .status(HoldStatus.WAITING.name())
                .build();

        HoldQueue savedHold = holdQueueRepository.save(hold);

        notificationService.queueNotification(
                userId,
                null,
                savedHold.getId(),
                "IN_APP",
                "HOLD_PLACED",
                String.format("Bạn đã đặt trước thành công tài liệu \"%s\" (vị trí hàng chờ #%d).",
                        document.getTitle(),
                        nextPosition)
        );

        return HoldResponseDto.builder()
                .holdId(savedHold.getId())
                .documentId(document.getId())
                .documentTitle(document.getTitle())
                .queuePosition(nextPosition)
                .requestDate(now)
                .estimatedAvailableDate(estimatedAvailableDate)
                .status(savedHold.getStatus())
                .build();
    }

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheConfig.CATALOG_SEARCH, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.DOCUMENT_DETAILS, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.SIMILAR_BOOKS, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.ANALYTICS_OVERVIEW, allEntries = true)
    })
    public HoldCancelResponseDto cancelHold(Long holdId, String cancelReason) {
        HoldQueue hold = holdQueueRepository.findById(holdId)
                .orElseThrow(() -> new AppException(ErrorCode.HOLD_NOT_FOUND));

        CustomUserDetails currentUser = SecurityUtils.getCurrentUserDetails()
                .orElseThrow(() -> new AppException(ErrorCode.UNAUTHORIZED));
        boolean isStaff = "LIBRARIAN".equalsIgnoreCase(currentUser.getRole())
                || "ADMIN".equalsIgnoreCase(currentUser.getRole());

        if (!isStaff && !hold.getUser().getId().equals(currentUser.getId())) {
            throw new AppException(ErrorCode.FORBIDDEN,
                    "Bạn đọc không có quyền hủy yêu cầu đặt trước của người khác");
        }

        Document document = hold.getDocument();
        if (document != null && document.getId() != null) {
            documentRepository.findByIdForUpdate(document.getId());
        }

        String currentStatus = hold.getStatus();
        if (!HoldStatus.WAITING.name().equalsIgnoreCase(currentStatus)
                && !HoldStatus.READY_FOR_PICKUP.name().equalsIgnoreCase(currentStatus)) {
            throw new AppException(ErrorCode.HOLD_CANNOT_CANCEL,
                    "Không thể hủy yêu cầu đặt trước đang ở trạng thái: " + currentStatus);
        }

        Integer oldPosition = hold.getQueuePosition();
        PhysicalCopy reservedCopy = hold.getPhysicalCopy();
        OffsetDateTime now = OffsetDateTime.now();

        hold.setStatus(HoldStatus.CANCELLED.name());
        hold.setCancelReason(StringUtils.hasText(cancelReason) ? cancelReason.trim() : "Hủy theo yêu cầu");
        hold.setPhysicalCopy(null);
        holdQueueRepository.save(hold);

        if (HoldStatus.WAITING.name().equalsIgnoreCase(currentStatus) && oldPosition != null) {
            holdQueueRepository.decrementQueuePositionsAfter(document.getId(), oldPosition);
        } else if (HoldStatus.READY_FOR_PICKUP.name().equalsIgnoreCase(currentStatus) && reservedCopy != null) {
            PhysicalCopy lockedCopy = physicalCopyRepository.findByIdForUpdate(reservedCopy.getId())
                    .orElse(reservedCopy);
            passReservedCopyToNext(lockedCopy, document, now);
        }

        return HoldCancelResponseDto.builder()
                .holdId(hold.getId())
                .documentId(document.getId())
                .documentTitle(document.getTitle())
                .status(HoldStatus.CANCELLED.name())
                .cancelReason(hold.getCancelReason())
                .cancelledAt(now)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public List<MyHoldItemDto> getMyHolds(String status) {
        UUID currentUserId = SecurityUtils.getCurrentUserIdOrThrow();
        String filter = StringUtils.hasText(status) ? status.trim().toUpperCase() : null;
        OffsetDateTime now = OffsetDateTime.now();

        return holdQueueRepository.findAllByUserIdWithDetails(currentUserId).stream()
                .filter(h -> filter == null
                        || ("ACTIVE".equals(filter) && isActiveHold(h.getStatus()))
                        || filter.equalsIgnoreCase(h.getStatus()))
                .map(h -> {
                    Document doc = h.getDocument();
                    PhysicalCopy copy = h.getPhysicalCopy();
                    boolean waiting = HoldStatus.WAITING.name().equalsIgnoreCase(h.getStatus());
                    boolean ready = HoldStatus.READY_FOR_PICKUP.name().equalsIgnoreCase(h.getStatus());
                    return MyHoldItemDto.builder()
                            .holdId(h.getId())
                            .documentId(doc.getId())
                            .documentTitle(doc.getTitle())
                            .docType(doc.getDocType())
                            .publicationYear(doc.getPublicationYear())
                            .coverUrl(doc.getCoverUrl())
                            .status(h.getStatus())
                            .queuePosition(waiting ? h.getQueuePosition() : null)
                            .requestDate(h.getRequestDate())
                            .estimatedAvailableDate(waiting && h.getQueuePosition() != null
                                    ? calculateEstimatedAvailableDate(doc.getId(), h.getQueuePosition(), now)
                                    : null)
                            .readyDate(h.getReadyDate())
                            .pickupDeadline(h.getPickupDeadline())
                            .barcode(ready && copy != null ? copy.getBarcode() : null)
                            .callNumber(ready && copy != null ? copy.getCallNumber() : null)
                            .shelfLocation(ready && copy != null ? copy.getShelfLocation() : null)
                            .cancelReason(h.getCancelReason())
                            .build();
                })
                .toList();
    }

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheConfig.CATALOG_SEARCH, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.DOCUMENT_DETAILS, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.SIMILAR_BOOKS, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.ANALYTICS_OVERVIEW, allEntries = true)
    })
    public int expireOverduePickups() {
        OffsetDateTime now = OffsetDateTime.now();
        List<HoldQueue> expired = holdQueueRepository.findReadyHoldsPastPickupDeadline(now);
        for (HoldQueue hold : expired) {
            Document doc = hold.getDocument();
            if (doc != null && doc.getId() != null) {
                documentRepository.findByIdForUpdate(doc.getId());
            }
            expireSingleReadyHold(hold, doc, now);
        }
        return expired.size();
    }

    /**
     * Giai phong ngay cac luot READY_FOR_PICKUP da qua han cua 1 dau sach (goi khi da giu khoa Document).
     */
    private void expireOverduePickupsForDocument(Document document, OffsetDateTime now) {
        if (document == null || document.getId() == null) {
            return;
        }
        List<HoldQueue> expired = holdQueueRepository.findReadyHoldsPastPickupDeadlineByDocument(document.getId(), now);
        if (expired == null || expired.isEmpty()) {
            return;
        }
        for (HoldQueue hold : expired) {
            expireSingleReadyHold(hold, document, now);
        }
    }

    private void expireSingleReadyHold(HoldQueue hold, Document document, OffsetDateTime now) {
        if (!HoldStatus.READY_FOR_PICKUP.name().equalsIgnoreCase(hold.getStatus())) {
            return;
        }
        PhysicalCopy reservedCopy = hold.getPhysicalCopy();
        hold.setStatus(HoldStatus.EXPIRED.name());
        hold.setCancelReason("Quá hạn nhận sách đặt trước");
        holdQueueRepository.save(hold);

        // Báo cho bạn đọc biết lượt giữ đã bị huỷ vì quá hạn nhận
        notificationService.queueNotification(
                hold.getUser().getId(),
                null,
                hold.getId(),
                "IN_APP",
                "HOLD_EXPIRED",
                String.format("Lượt đặt trước tài liệu \"%s\" đã bị huỷ vì quá hạn nhận sách (%s).",
                        document != null ? document.getTitle() : "",
                        hold.getPickupDeadline() != null ? toLocalDate(hold.getPickupDeadline()) : "")
        );

        // Chi nhuong ban sach khi no van dang duoc giu (thu thu co the da doi trang thai thu cong)
        if (reservedCopy != null
                && PhysicalCopyStatus.RESERVED.name().equalsIgnoreCase(reservedCopy.getStatus())) {
            PhysicalCopy lockedCopy = physicalCopyRepository.findByIdForUpdate(reservedCopy.getId())
                    .orElse(reservedCopy);
            if (PhysicalCopyStatus.RESERVED.name().equalsIgnoreCase(lockedCopy.getStatus())) {
                passReservedCopyToNext(lockedCopy, document, now);
            }
        }
        log.info("Hold {} het han nhan sach (han {}), ban sao {}",
                hold.getId(), hold.getPickupDeadline(), reservedCopy != null ? reservedCopy.getBarcode() : null);
    }

    /**
     * Ban sach dang giu (RESERVED) duoc giai phong: giu tiep cho nguoi dau hang cho, hoac tra ve ke (AVAILABLE).
     */
    private void passReservedCopyToNext(PhysicalCopy reservedCopy, Document document, OffsetDateTime now) {
        if (!reservedCopy.isBorrowableCopy()) {
            reservedCopy.setStatus(PhysicalCopyStatus.AVAILABLE.name());
            physicalCopyRepository.saveAndFlush(reservedCopy);
            return;
        }

        Optional<HoldQueue> nextWaitingOpt = holdQueueRepository
                .findFirstByDocumentIdAndStatusOrderByQueuePositionAsc(document.getId(), HoldStatus.WAITING.name());

        if (nextWaitingOpt.isPresent()) {
            HoldQueue nextWaiting = nextWaitingOpt.get();
            Integer nextPos = nextWaiting.getQueuePosition();
            int holdExpiryDays = resolveHoldExpiryDays(nextWaiting.getUser(), document);
            OffsetDateTime pickupDeadline = now.plusDays(holdExpiryDays);

            nextWaiting.setStatus(HoldStatus.READY_FOR_PICKUP.name());
            nextWaiting.setPhysicalCopy(reservedCopy);
            nextWaiting.setReadyDate(now);
            nextWaiting.setPickupDeadline(pickupDeadline);
            holdQueueRepository.save(nextWaiting);

            if (nextPos != null) {
                holdQueueRepository.decrementQueuePositionsAfter(document.getId(), nextPos);
            }

            notificationService.queueNotification(
                    nextWaiting.getUser().getId(),
                    null,
                    nextWaiting.getId(),
                    "IN_APP",
                    "HOLD_READY",
                    String.format("Tài liệu \"%s\" (mã vạch %s) đã sẵn sàng nhận tại quầy đến hết ngày %s.",
                            document.getTitle(),
                            reservedCopy.getBarcode(),
                            pickupDeadline.toLocalDate())
            );
        } else {
            reservedCopy.setStatus(PhysicalCopyStatus.AVAILABLE.name());
            physicalCopyRepository.saveAndFlush(reservedCopy);
        }
    }

    /** Chinh sach muon tra theo (loai ban doc, loai tai lieu) trong bang loan_policies; thieu thi bao loi ro rang. */
    private LoanPolicy requirePolicy(User reader, Document document) {
        String userType = reader != null ? reader.getUserType() : null;
        String docType = document != null ? document.getDocType() : null;
        LoanPolicy policy = loanPolicyRepository.findByUserTypeAndDocType(userType, docType).orElse(null);
        if (policy == null || policy.getLoanDays() == null || policy.getMaxLoans() == null
                || policy.getMaxRenewals() == null || policy.getHoldExpiryDays() == null) {
            throw new AppException(ErrorCode.LOAN_POLICY_NOT_CONFIGURED,
                    "Chưa cấu hình chính sách mượn trả cho bạn đọc loại " + userType + " và tài liệu loại " + docType
                            + ". Quản trị viên cần thêm chính sách tại trang Chính sách & Hình phạt.");
        }
        return policy;
    }

    /** Han nhan sach khi giao cho nguoi dang cho (luc tra/huy): khong chan nghiep vu neu thieu chinh sach. */
    private int resolveHoldExpiryDays(User reader, Document document) {
        String userType = reader != null ? reader.getUserType() : null;
        String docType = document != null ? document.getDocType() : null;
        return loanPolicyRepository.findByUserTypeAndDocType(userType, docType)
                .map(LoanPolicy::getHoldExpiryDays)
                .filter(days -> days != null && days > 0)
                .orElseGet(() -> {
                    log.warn("Thieu chinh sach muon tra cho ({}, {}), dung han giu {} ngay", userType, docType,
                            FALLBACK_HOLD_EXPIRY_DAYS);
                    return FALLBACK_HOLD_EXPIRY_DAYS;
                });
    }

    private static boolean isActiveHold(String status) {
        return HoldStatus.WAITING.name().equalsIgnoreCase(status)
                || HoldStatus.READY_FOR_PICKUP.name().equalsIgnoreCase(status);
    }

    private static final int STAFF_HOLD_LIMIT = 500;

    @Override
    @Transactional(readOnly = true)
    public List<StaffHoldItemDto> searchHoldsForStaff(String status, String keyword) {
        String filter = StringUtils.hasText(status) ? status.trim().toUpperCase() : "ACTIVE";
        List<String> statuses;
        if ("ACTIVE".equals(filter)) {
            statuses = List.of(HoldStatus.WAITING.name(), HoldStatus.READY_FOR_PICKUP.name());
        } else {
            try {
                statuses = List.of(HoldStatus.valueOf(filter).name());
            } catch (IllegalArgumentException ex) {
                throw new AppException(ErrorCode.INVALID_REQUEST, "Trạng thái đặt trước không hợp lệ: " + status);
            }
        }
        String pattern = "%" + (StringUtils.hasText(keyword) ? keyword.trim().toLowerCase() : "") + "%";

        return holdQueueRepository.searchForStaff(statuses, pattern, PageRequest.of(0, STAFF_HOLD_LIMIT)).stream()
                .map(h -> {
                    Document doc = h.getDocument();
                    User u = h.getUser();
                    PhysicalCopy copy = h.getPhysicalCopy();
                    boolean ready = HoldStatus.READY_FOR_PICKUP.name().equalsIgnoreCase(h.getStatus());
                    return StaffHoldItemDto.builder()
                            .holdId(h.getId())
                            .status(h.getStatus())
                            .queuePosition(HoldStatus.WAITING.name().equalsIgnoreCase(h.getStatus()) ? h.getQueuePosition() : null)
                            .requestDate(h.getRequestDate())
                            .readyDate(h.getReadyDate())
                            .pickupDeadline(h.getPickupDeadline())
                            .cancelReason(h.getCancelReason())
                            .documentId(doc.getId())
                            .documentTitle(doc.getTitle())
                            .docType(doc.getDocType())
                            .publicationYear(doc.getPublicationYear())
                            .userId(u.getId())
                            .userCode(u.getUserCode())
                            .fullName(u.getFullName())
                            .email(u.getEmail())
                            .phone(u.getPhone())
                            .barcode(ready && copy != null ? copy.getBarcode() : null)
                            .shelfLocation(ready && copy != null ? copy.getShelfLocation() : null)
                            .build();
                })
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public CopyLookupDto lookupCopy(String barcode) {
        String code = barcode == null ? "" : barcode.trim();
        PhysicalCopy copy = physicalCopyRepository.findByBarcode(code)
                .orElseThrow(() -> new AppException(ErrorCode.PHYSICAL_COPY_NOT_FOUND,
                        "Không tìm thấy cuốn sách với mã vạch: " + code));
        Document doc = copy.getDocument();
        OffsetDateTime now = OffsetDateTime.now();

        CopyLookupDto.ActiveLoan activeLoan = circulationRepository.findByPhysicalCopyIdAndReturnDateIsNull(copy.getId())
                .map(c -> {
                    long overdueDays = 0;
                    if (c.getDueDate() != null && now.isAfter(c.getDueDate())) {
                        overdueDays = Math.max(1, ChronoUnit.DAYS.between(toLocalDate(c.getDueDate()), now.toLocalDate()));
                    }
                    PenaltyType overdue = penaltyTypeRepository.findByCode("OVERDUE").orElse(null);
                    long unitPrice = overdue != null && overdue.getUnitPrice() != null ? overdue.getUnitPrice() : 5000L;
                    return CopyLookupDto.ActiveLoan.builder()
                            .circulationId(c.getId())
                            .userCode(c.getUser().getUserCode())
                            .fullName(c.getUser().getFullName())
                            .borrowDate(c.getBorrowDate())
                            .dueDate(c.getDueDate())
                            .renewalsCount(c.getRenewalsCount() != null ? c.getRenewalsCount() : 0)
                            .overdueDays(overdueDays)
                            .estimatedOverdueFine(overdueDays * unitPrice)
                            .build();
                })
                .orElse(null);

        CopyLookupDto.ReservedHold reservedFor = holdQueueRepository
                .findByPhysicalCopyIdAndStatus(copy.getId(), HoldStatus.READY_FOR_PICKUP.name())
                .map(h -> CopyLookupDto.ReservedHold.builder()
                        .holdId(h.getId())
                        .userCode(h.getUser().getUserCode())
                        .fullName(h.getUser().getFullName())
                        .pickupDeadline(h.getPickupDeadline())
                        .build())
                .orElse(null);

        List<String> authors = documentAuthorRepository.findByDocumentIdInWithAuthor(List.of(doc.getId())).stream()
                .map(DocumentAuthor::getAuthor)
                .filter(a -> a != null && a.getName() != null)
                .map(Author::getName)
                .toList();

        return CopyLookupDto.builder()
                .copyId(copy.getId())
                .barcode(copy.getBarcode())
                .callNumber(copy.getCallNumber())
                .shelfLocation(copy.getShelfLocation())
                .status(copy.getStatus())
                .isBorrowable(copy.isBorrowableCopy())
                .documentId(doc.getId())
                .documentTitle(doc.getTitle())
                .authors(authors)
                .docType(doc.getDocType())
                .publicationYear(doc.getPublicationYear())
                .activeLoan(activeLoan)
                .reservedFor(reservedFor)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public UserFinesSummaryDto getMyFines(String status) {
        UUID currentUserId = SecurityUtils.getCurrentUserIdOrThrow();
        List<CirculationFine> allUserFines = circulationFineRepository.findByUserIdOrderByCreatedAtDesc(currentUserId);

        long totalUnpaid = 0L;
        long totalPaid = 0L;
        int unpaidCount = 0;

        for (CirculationFine f : allUserFines) {
            long amount = f.getFineAmount() != null ? f.getFineAmount() : 0L;
            if (FineStatus.UNPAID.name().equalsIgnoreCase(f.getStatus())) {
                totalUnpaid += amount;
                unpaidCount++;
            } else if (FineStatus.PAID.name().equalsIgnoreCase(f.getStatus())) {
                totalPaid += amount;
            }
        }

        List<CirculationFine> filteredFines = StringUtils.hasText(status)
                ? allUserFines.stream()
                        .filter(f -> status.trim().equalsIgnoreCase(f.getStatus()))
                        .toList()
                : allUserFines;

        List<FineItemDto> fineItems = filteredFines.stream()
                .map(f -> {
                    PhysicalCopy copy = f.getCirculation().getPhysicalCopy();
                    Document doc = copy.getDocument();
                    return toFineItemDto(f, copy.getBarcode(), doc.getTitle());
                })
                .toList();

        return UserFinesSummaryDto.builder()
                .totalUnpaidAmount(totalUnpaid)
                .totalPaidAmount(totalPaid)
                .unpaidCount(unpaidCount)
                .fines(fineItems)
                .build();
    }

    @Override
    @Transactional
    public FinePaymentResponseDto payFine(Long fineId, String paymentNote) {
        CirculationFine fine = circulationFineRepository.findById(fineId)
                .orElseThrow(() -> new AppException(ErrorCode.FINE_NOT_FOUND));

        if (!FineStatus.UNPAID.name().equalsIgnoreCase(fine.getStatus())) {
            throw new AppException(ErrorCode.FINE_ALREADY_PAID);
        }

        fine.setStatus(FineStatus.PAID.name());
        if (StringUtils.hasText(paymentNote)) {
            String existingNote = StringUtils.hasText(fine.getNote()) ? fine.getNote() + " | " : "";
            fine.setNote(existingNote + paymentNote.trim());
        }

        CirculationFine saved = circulationFineRepository.save(fine);
        Circulation circulation = saved.getCirculation();
        User reader = circulation.getUser();
        Document document = circulation.getPhysicalCopy().getDocument();

        return FinePaymentResponseDto.builder()
                .fineId(saved.getId())
                .circulationId(circulation.getId())
                .userCode(reader.getUserCode())
                .fullName(reader.getFullName())
                .documentTitle(document.getTitle())
                .fineAmount(saved.getFineAmount() != null ? saved.getFineAmount() : 0L)
                .status(saved.getStatus())
                .paidAt(saved.getUpdatedAt())
                .note(saved.getNote())
                .build();
    }

    private PenaltyType getOrCreatePenaltyType(String code, String defaultName, String unitName, long defaultPrice) {
        return penaltyTypeRepository.findByCode(code)
                .orElseGet(() -> penaltyTypeRepository.save(PenaltyType.builder()
                        .code(code)
                        .name(defaultName)
                        .unitName(unitName)
                        .unitPrice(defaultPrice)
                        .build()));
    }

    private OffsetDateTime calculateEstimatedAvailableDate(UUID documentId, int queuePosition, OffsetDateTime now) {
        List<Circulation> activeLoans = circulationRepository.findActiveLoansByDocumentIdOrderByDueDateAsc(documentId);
        if (!activeLoans.isEmpty()) {
            int count = activeLoans.size();
            int index = (queuePosition - 1) % count;
            int cycle = (queuePosition - 1) / count;

            OffsetDateTime baseDueDate = activeLoans.get(index).getDueDate();
            if (baseDueDate == null || baseDueDate.isBefore(now)) {
                baseDueDate = now.plusDays(3);
            }
            Circulation loan = activeLoans.get(index);
            long loanDays = loanPolicyRepository
                    .findByUserTypeAndDocType(
                            loan.getUser() != null ? loan.getUser().getUserType() : null,
                            loan.getPhysicalCopy() != null && loan.getPhysicalCopy().getDocument() != null
                                    ? loan.getPhysicalCopy().getDocument().getDocType() : null)
                    .map(LoanPolicy::getLoanDays)
                    .filter(days -> days != null && days > 0)
                    .map(Integer::longValue)
                    .orElseGet(() -> loan.getBorrowDate() != null && loan.getDueDate() != null
                            ? Math.max(1, java.time.Duration.between(loan.getBorrowDate(), loan.getDueDate()).toDays())
                            : 1);
            return baseDueDate.plusDays(cycle * loanDays);
        }
        return now.plusDays(7L * queuePosition);
    }

    private FineItemDto toFineItemDto(CirculationFine fine, String barcode, String documentTitle) {
        PenaltyType pt = fine.getPenaltyType();
        String reason = pt != null && StringUtils.hasText(pt.getName()) ? pt.getName() : "Phí phạt lưu thông";
        if (StringUtils.hasText(fine.getNote())) {
            reason = reason + " (" + fine.getNote() + ")";
        }

        return FineItemDto.builder()
                .fineId(fine.getId())
                .circulationId(fine.getCirculation().getId())
                .barcode(barcode)
                .documentTitle(documentTitle)
                .penaltyCode(pt != null ? pt.getCode() : null)
                .reason(reason)
                .quantity(fine.getQuantity() != null ? fine.getQuantity() : 1)
                .unitPrice(pt != null && pt.getUnitPrice() != null ? pt.getUnitPrice() : 0L)
                .fineAmount(fine.getFineAmount() != null ? fine.getFineAmount() : 0L)
                .status(fine.getStatus())
                .note(fine.getNote())
                .createdAt(fine.getCreatedAt())
                .updatedAt(fine.getUpdatedAt())
                .build();
    }
}
