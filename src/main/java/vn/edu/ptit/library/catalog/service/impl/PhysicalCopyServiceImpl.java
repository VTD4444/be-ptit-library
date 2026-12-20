package vn.edu.ptit.library.catalog.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import vn.edu.ptit.library.config.CacheConfig;
import vn.edu.ptit.library.catalog.dto.PhysicalCopyDto;
import vn.edu.ptit.library.catalog.dto.PhysicalCopyRequestDto;
import vn.edu.ptit.library.catalog.entity.Document;
import vn.edu.ptit.library.catalog.entity.PhysicalCopy;
import vn.edu.ptit.library.catalog.repository.PhysicalCopyRepository;
import vn.edu.ptit.library.catalog.service.CatalogService;
import vn.edu.ptit.library.catalog.service.PhysicalCopyService;
import vn.edu.ptit.library.circulation.entity.Circulation;
import vn.edu.ptit.library.circulation.entity.HoldQueue;
import vn.edu.ptit.library.circulation.repository.CirculationRepository;
import vn.edu.ptit.library.circulation.repository.HoldQueueRepository;
import vn.edu.ptit.library.common.enums.HoldStatus;
import vn.edu.ptit.library.common.enums.PhysicalCopyStatus;
import vn.edu.ptit.library.common.exception.AppException;
import vn.edu.ptit.library.common.exception.ErrorCode;

import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PhysicalCopyServiceImpl implements PhysicalCopyService {

    // Trạng thái do nghiệp vụ lưu thông (mượn/giữ chỗ) quản lý, không cho đặt tay qua API biên mục
    private static final Set<String> CIRCULATION_STATUSES = Set.of(
            PhysicalCopyStatus.BORROWED.name(), PhysicalCopyStatus.RESERVED.name());

    private final PhysicalCopyRepository physicalCopyRepository;
    private final CatalogService catalogService;
    private final CirculationRepository circulationRepository;
    private final HoldQueueRepository holdQueueRepository;

    @Override
    @Transactional(readOnly = true)
    public List<PhysicalCopyDto> getCopiesByDocument(UUID documentId) {
        catalogService.getDocumentEntityOrThrow(documentId);

        List<PhysicalCopy> copies = physicalCopyRepository.findByDocumentId(documentId)
                .stream()
                .sorted(Comparator.comparing(
                        PhysicalCopy::getBarcode,
                        Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
                .toList();
        if (copies.isEmpty()) {
            return List.of();
        }

        List<UUID> copyIds = copies.stream().map(PhysicalCopy::getId).toList();
        Map<UUID, Circulation> activeLoansByCopyId = new HashMap<>();
        for (Circulation loan : circulationRepository.findActiveLoansByPhysicalCopyIds(copyIds)) {
            if (loan.getPhysicalCopy() != null) {
                activeLoansByCopyId.putIfAbsent(loan.getPhysicalCopy().getId(), loan);
            }
        }

        Map<UUID, HoldQueue> readyHoldsByCopyId = new HashMap<>();
        for (HoldQueue hold : holdQueueRepository.findReadyHoldsByPhysicalCopyIds(copyIds)) {
            if (hold.getPhysicalCopy() != null) {
                readyHoldsByCopyId.putIfAbsent(hold.getPhysicalCopy().getId(), hold);
            }
        }

        return copies.stream()
                .map(copy -> toDto(copy, activeLoansByCopyId.get(copy.getId()), readyHoldsByCopyId.get(copy.getId())))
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
    public PhysicalCopyDto createCopy(PhysicalCopyRequestDto request) {
        Document document = catalogService.getDocumentEntityOrThrow(request.getDocumentId());
        checkDuplicateBarcode(request.getBarcode(), null);

        // Bản mới chỉ được ở trạng thái kho (mặc định AVAILABLE), không được đặt sẵn đang mượn/giữ
        String status = parseStatus(request.getStatus());
        if (status != null && CIRCULATION_STATUSES.contains(status)) {
            throw new AppException(ErrorCode.INVALID_REQUEST,
                    "Bản mới không thể ở trạng thái đang mượn hoặc đang giữ");
        }

        PhysicalCopy copy = PhysicalCopy.builder()
                .document(document)
                .barcode(request.getBarcode().trim())
                .callNumber(request.getCallNumber())
                .shelfLocation(request.getShelfLocation())
                .status(status != null ? status : PhysicalCopyStatus.AVAILABLE.name())
                .condition(request.getCondition())
                .isBorrowable(request.getIsBorrowable() != null ? request.getIsBorrowable() : Boolean.TRUE)
                .accessionDate(OffsetDateTime.now())
                .build();

        return toDto(physicalCopyRepository.save(copy));
    }

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheConfig.CATALOG_SEARCH, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.DOCUMENT_DETAILS, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.SIMILAR_BOOKS, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.ANALYTICS_OVERVIEW, allEntries = true)
    })
    public PhysicalCopyDto updateCopy(UUID id, PhysicalCopyRequestDto request) {
        PhysicalCopy copy = physicalCopyRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.PHYSICAL_COPY_NOT_FOUND));
        Document document = catalogService.getDocumentEntityOrThrow(request.getDocumentId());
        checkDuplicateBarcode(request.getBarcode(), id);

        copy.setDocument(document);
        copy.setBarcode(request.getBarcode().trim());
        copy.setCallNumber(request.getCallNumber());
        copy.setShelfLocation(request.getShelfLocation());
        copy.setCondition(request.getCondition());

        if (request.getIsBorrowable() != null && !request.getIsBorrowable().equals(copy.isBorrowableCopy())) {
            if (!request.getIsBorrowable() && CIRCULATION_STATUSES.contains(copy.getStatus())) {
                throw new AppException(ErrorCode.INVALID_REQUEST,
                        "Không thể chuyển bản sách đang được mượn hoặc đang giữ sang loại sách đọc tại chỗ");
            }
            copy.setIsBorrowable(request.getIsBorrowable());
        }

        // Không đặt tay sang/ra khỏi trạng thái đang mượn/đang giữ: việc đó thuộc nghiệp vụ mượn trả
        String status = parseStatus(request.getStatus());
        if (status != null && !status.equals(copy.getStatus())) {
            if (CIRCULATION_STATUSES.contains(status) || CIRCULATION_STATUSES.contains(copy.getStatus())) {
                throw new AppException(ErrorCode.INVALID_REQUEST,
                        "Trạng thái đang mượn/đang giữ chỉ thay đổi qua nghiệp vụ mượn trả");
            }
            copy.setStatus(status);
        }

        return toDto(physicalCopyRepository.save(copy));
    }

    @Override
    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheConfig.CATALOG_SEARCH, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.DOCUMENT_DETAILS, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.SIMILAR_BOOKS, allEntries = true),
            @CacheEvict(cacheNames = CacheConfig.ANALYTICS_OVERVIEW, allEntries = true)
    })
    public void deleteCopy(UUID id) {
        PhysicalCopy copy = physicalCopyRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.PHYSICAL_COPY_NOT_FOUND));

        // Đang mượn/giữ: theo trạng thái, theo lượt mượn chưa trả, hoặc theo lượt đặt trước đang chờ nhận
        boolean onLoan = CIRCULATION_STATUSES.contains(copy.getStatus())
                || circulationRepository.findByPhysicalCopyIdAndReturnDateIsNull(id).isPresent()
                || holdQueueRepository.findByPhysicalCopyIdAndStatus(id, HoldStatus.READY_FOR_PICKUP.name()).isPresent();
        if (onLoan) {
            throw new AppException(ErrorCode.INVALID_REQUEST,
                    "Bản " + copy.getBarcode() + " đang được mượn hoặc giữ cho bạn đọc, không thể xóa");
        }

        copy.markDeleted();
        physicalCopyRepository.save(copy);
    }

    /** Báo lỗi nếu mã vạch đã thuộc một bản khác (currentCopyId = bản đang sửa, null khi tạo mới). */
    private void checkDuplicateBarcode(String barcode, UUID currentCopyId) {
        physicalCopyRepository.findByBarcode(barcode.trim())
                .filter(existing -> !existing.getId().equals(currentCopyId))
                .ifPresent(existing -> {
                    throw new AppException(ErrorCode.DUPLICATE_RESOURCE, "Mã vạch đã tồn tại: " + barcode);
                });
    }

    /** Tên trạng thái chuẩn hoá (chữ hoa); null nếu bỏ trống. */
    private String parseStatus(String status) {
        if (!StringUtils.hasText(status)) {
            return null;
        }

        try {
            return PhysicalCopyStatus.valueOf(status.trim().toUpperCase()).name();
        } catch (IllegalArgumentException ex) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Trạng thái bản sách không hợp lệ: " + status);
        }
    }

    private PhysicalCopyDto toDto(PhysicalCopy copy) {
        return toDto(copy, null, null);
    }

    private PhysicalCopyDto toDto(PhysicalCopy copy, Circulation activeLoan, HoldQueue readyHold) {
        PhysicalCopyDto.PhysicalCopyDtoBuilder builder = PhysicalCopyDto.builder()
                .id(copy.getId())
                .documentId(copy.getDocument().getId())
                .barcode(copy.getBarcode())
                .callNumber(copy.getCallNumber())
                .shelfLocation(copy.getShelfLocation())
                .status(copy.getStatus())
                .condition(copy.getCondition())
                .isBorrowable(copy.isBorrowableCopy())
                .accessionDate(copy.getAccessionDate())
                .lastInventoryDate(copy.getLastInventoryDate());

        if (activeLoan != null && activeLoan.getUser() != null) {
            builder.currentBorrowerId(activeLoan.getUser().getId())
                    .currentBorrowerCode(activeLoan.getUser().getUserCode())
                    .currentBorrowerName(activeLoan.getUser().getFullName())
                    .currentBorrowDate(activeLoan.getBorrowDate())
                    .currentDueDate(activeLoan.getDueDate());
        }

        if (readyHold != null && readyHold.getUser() != null) {
            builder.reservedForCode(readyHold.getUser().getUserCode())
                    .reservedForName(readyHold.getUser().getFullName())
                    .reservationDeadline(readyHold.getPickupDeadline());
        }

        return builder.build();
    }
}
