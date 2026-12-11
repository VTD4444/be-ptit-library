package vn.edu.ptit.library.catalog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import vn.edu.ptit.library.catalog.dto.PhysicalCopyRequestDto;
import vn.edu.ptit.library.catalog.entity.Document;
import vn.edu.ptit.library.catalog.entity.PhysicalCopy;
import vn.edu.ptit.library.catalog.repository.PhysicalCopyRepository;
import vn.edu.ptit.library.catalog.service.CatalogService;
import vn.edu.ptit.library.catalog.service.impl.PhysicalCopyServiceImpl;
import vn.edu.ptit.library.circulation.entity.Circulation;
import vn.edu.ptit.library.circulation.repository.CirculationRepository;
import vn.edu.ptit.library.circulation.repository.HoldQueueRepository;
import vn.edu.ptit.library.common.enums.PhysicalCopyStatus;
import vn.edu.ptit.library.common.exception.AppException;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PhysicalCopyServiceTest {

    @Mock
    private PhysicalCopyRepository physicalCopyRepository;
    @Mock
    private CatalogService catalogService;
    @Mock
    private CirculationRepository circulationRepository;
    @Mock
    private HoldQueueRepository holdQueueRepository;

    @InjectMocks
    private PhysicalCopyServiceImpl service;

    private PhysicalCopy copy(String status) {
        return PhysicalCopy.builder()
                .id(UUID.randomUUID())
                .document(Document.builder().id(UUID.randomUUID()).title("Tai lieu").build())
                .barcode("PTIT-0001")
                .status(status)
                .build();
    }

    private PhysicalCopyRequestDto request(PhysicalCopy target, String status) {
        return PhysicalCopyRequestDto.builder()
                .documentId(target.getDocument().getId())
                .barcode(target.getBarcode())
                .status(status)
                .build();
    }

    @Test
    void deleteCopy_marksAvailableCopyDeleted() {
        PhysicalCopy target = copy(PhysicalCopyStatus.AVAILABLE.name());
        when(physicalCopyRepository.findById(target.getId())).thenReturn(Optional.of(target));
        when(circulationRepository.findByPhysicalCopyIdAndReturnDateIsNull(target.getId())).thenReturn(Optional.empty());
        when(holdQueueRepository.findByPhysicalCopyIdAndStatus(target.getId(), "READY_FOR_PICKUP")).thenReturn(Optional.empty());

        service.deleteCopy(target.getId());

        assertNotNull(target.getDeletedAt());
        verify(physicalCopyRepository).save(target);
    }

    @Test
    void deleteCopy_rejectsBorrowedCopy() {
        PhysicalCopy target = copy(PhysicalCopyStatus.BORROWED.name());
        when(physicalCopyRepository.findById(target.getId())).thenReturn(Optional.of(target));

        assertThrows(AppException.class, () -> service.deleteCopy(target.getId()));
        assertNull(target.getDeletedAt());
        verify(physicalCopyRepository, never()).save(any());
    }

    @Test
    void deleteCopy_rejectsCopyWithOpenLoanEvenIfStatusIsStale() {
        PhysicalCopy target = copy(PhysicalCopyStatus.AVAILABLE.name());
        when(physicalCopyRepository.findById(target.getId())).thenReturn(Optional.of(target));
        when(circulationRepository.findByPhysicalCopyIdAndReturnDateIsNull(target.getId()))
                .thenReturn(Optional.of(new Circulation()));

        assertThrows(AppException.class, () -> service.deleteCopy(target.getId()));
        assertNull(target.getDeletedAt());
    }

    @Test
    void createCopy_rejectsCirculationStatus() {
        PhysicalCopy target = copy(null);
        when(catalogService.getDocumentEntityOrThrow(target.getDocument().getId())).thenReturn(target.getDocument());
        when(physicalCopyRepository.findByBarcode(anyString())).thenReturn(Optional.empty());

        assertThrows(AppException.class, () -> service.createCopy(request(target, "BORROWED")));
        verify(physicalCopyRepository, never()).save(any());
    }

    @Test
    void updateCopy_cannotReleaseBorrowedCopyManually() {
        PhysicalCopy target = copy(PhysicalCopyStatus.BORROWED.name());
        when(physicalCopyRepository.findById(target.getId())).thenReturn(Optional.of(target));
        when(catalogService.getDocumentEntityOrThrow(target.getDocument().getId())).thenReturn(target.getDocument());
        when(physicalCopyRepository.findByBarcode(anyString())).thenReturn(Optional.of(target));

        assertThrows(AppException.class, () -> service.updateCopy(target.getId(), request(target, "AVAILABLE")));
        assertEquals(PhysicalCopyStatus.BORROWED.name(), target.getStatus());
    }

    @Test
    void updateCopy_keepsBorrowedStatusWhenOnlyShelfChanges() {
        PhysicalCopy target = copy(PhysicalCopyStatus.BORROWED.name());
        when(physicalCopyRepository.findById(target.getId())).thenReturn(Optional.of(target));
        when(catalogService.getDocumentEntityOrThrow(target.getDocument().getId())).thenReturn(target.getDocument());
        when(physicalCopyRepository.findByBarcode(anyString())).thenReturn(Optional.of(target));
        when(physicalCopyRepository.save(target)).thenReturn(target);

        PhysicalCopyRequestDto update = request(target, "BORROWED");
        update.setShelfLocation("B1-02");
        assertEquals("B1-02", service.updateCopy(target.getId(), update).getShelfLocation());
    }

    @Test
    void getCopiesByDocument_populatesCurrentBorrowerAndReservationForStaff() {
        PhysicalCopy borrowed = copy(PhysicalCopyStatus.BORROWED.name());
        borrowed.setBarcode("PTIT-0001-01");
        PhysicalCopy reserved = copy(PhysicalCopyStatus.RESERVED.name());
        reserved.setDocument(borrowed.getDocument());
        reserved.setBarcode("PTIT-0001-02");

        vn.edu.ptit.library.user.entity.User borrower = vn.edu.ptit.library.user.entity.User.builder()
                .id(UUID.randomUUID()).userCode("B22PT058").fullName("Dinh Vu Trung Duc").build();
        vn.edu.ptit.library.user.entity.User holder = vn.edu.ptit.library.user.entity.User.builder()
                .id(UUID.randomUUID()).userCode("B25DCCN016").fullName("Dinh Thi Ngoc Anh").build();

        Circulation activeLoan = Circulation.builder()
                .id(10L).physicalCopy(borrowed).user(borrower)
                .borrowDate(java.time.OffsetDateTime.now().minusDays(2))
                .dueDate(java.time.OffsetDateTime.now().plusDays(12))
                .build();
        vn.edu.ptit.library.circulation.entity.HoldQueue readyHold = vn.edu.ptit.library.circulation.entity.HoldQueue.builder()
                .id(20L).physicalCopy(reserved).user(holder)
                .pickupDeadline(java.time.OffsetDateTime.now().plusDays(3))
                .build();

        when(catalogService.getDocumentEntityOrThrow(borrowed.getDocument().getId())).thenReturn(borrowed.getDocument());
        when(physicalCopyRepository.findByDocumentId(borrowed.getDocument().getId()))
                .thenReturn(java.util.List.of(reserved, borrowed));
        when(circulationRepository.findActiveLoansByPhysicalCopyIds(any())).thenReturn(java.util.List.of(activeLoan));
        when(holdQueueRepository.findReadyHoldsByPhysicalCopyIds(any())).thenReturn(java.util.List.of(readyHold));

        var result = service.getCopiesByDocument(borrowed.getDocument().getId());

        assertEquals(2, result.size());
        assertEquals("PTIT-0001-01", result.get(0).getBarcode());
        assertEquals("B22PT058", result.get(0).getCurrentBorrowerCode());
        assertEquals("Dinh Vu Trung Duc", result.get(0).getCurrentBorrowerName());
        assertEquals("PTIT-0001-02", result.get(1).getBarcode());
        assertEquals("B25DCCN016", result.get(1).getReservedForCode());
        assertEquals("Dinh Thi Ngoc Anh", result.get(1).getReservedForName());
    }

    @Test
    void createCopy_persistsReadingRoomFlagWhenBorrowableFalse() {
        PhysicalCopy target = copy(PhysicalCopyStatus.AVAILABLE.name());
        when(catalogService.getDocumentEntityOrThrow(target.getDocument().getId())).thenReturn(target.getDocument());
        when(physicalCopyRepository.findByBarcode(anyString())).thenReturn(Optional.empty());
        when(physicalCopyRepository.save(any(PhysicalCopy.class))).thenAnswer(inv -> inv.getArgument(0));

        PhysicalCopyRequestDto req = request(target, "AVAILABLE");
        req.setIsBorrowable(false);

        var created = service.createCopy(req);
        assertEquals(Boolean.FALSE, created.getIsBorrowable());
    }

    @Test
    void updateCopy_rejectsSwitchingBorrowedCopyToReadingRoom() {
        PhysicalCopy target = copy(PhysicalCopyStatus.BORROWED.name());
        target.setIsBorrowable(true);
        when(physicalCopyRepository.findById(target.getId())).thenReturn(Optional.of(target));
        when(catalogService.getDocumentEntityOrThrow(target.getDocument().getId())).thenReturn(target.getDocument());
        when(physicalCopyRepository.findByBarcode(anyString())).thenReturn(Optional.of(target));

        PhysicalCopyRequestDto req = request(target, "BORROWED");
        req.setIsBorrowable(false);

        assertThrows(AppException.class, () -> service.updateCopy(target.getId(), req));
        assertEquals(Boolean.TRUE, target.getIsBorrowable());
    }
}
