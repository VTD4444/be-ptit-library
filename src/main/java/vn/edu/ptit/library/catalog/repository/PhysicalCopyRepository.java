package vn.edu.ptit.library.catalog.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import vn.edu.ptit.library.catalog.entity.PhysicalCopy;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PhysicalCopyRepository extends JpaRepository<PhysicalCopy, UUID> {

    Optional<PhysicalCopy> findByBarcode(String barcode);

    @Query("SELECT p.document.id FROM PhysicalCopy p WHERE p.barcode = :barcode")
    Optional<UUID> findDocumentIdByBarcode(@Param("barcode") String barcode);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PhysicalCopy p JOIN FETCH p.document WHERE p.barcode = :barcode")
    Optional<PhysicalCopy> findByBarcodeForUpdate(@Param("barcode") String barcode);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PhysicalCopy p WHERE p.id = :id")
    Optional<PhysicalCopy> findByIdForUpdate(@Param("id") UUID id);

    List<PhysicalCopy> findByDocumentId(UUID documentId);

    long countByDocumentId(UUID documentId);

    long countByDocumentIdAndStatus(UUID documentId, String status);

    long countByDocumentIdAndIsBorrowableTrue(UUID documentId);

    long countByDocumentIdAndStatusAndIsBorrowableTrue(UUID documentId, String status);

    long countByStatus(String status);

    @Query("SELECT p.status, COUNT(p) FROM PhysicalCopy p GROUP BY p.status")
    List<Object[]> countGroupedByStatus();

    @Query("SELECT p.document.id, COUNT(p), "
            + "SUM(CASE WHEN p.status = 'AVAILABLE' AND p.isBorrowable = true THEN 1L ELSE 0L END), "
            + "SUM(CASE WHEN p.isBorrowable = true THEN 1L ELSE 0L END), "
            + "SUM(CASE WHEN p.isBorrowable = false THEN 1L ELSE 0L END) "
            + "FROM PhysicalCopy p WHERE p.document.id IN :documentIds GROUP BY p.document.id")
    List<Object[]> countCopiesByDocumentIds(@Param("documentIds") Collection<UUID> documentIds);

    @Query("SELECT p FROM PhysicalCopy p WHERE p.document.id = :docId AND p.status = 'AVAILABLE'")
    List<PhysicalCopy> findAvailableCopiesByDocumentId(@Param("docId") UUID docId);

    @Query("SELECT p FROM PhysicalCopy p WHERE p.document.id = :docId AND p.status = 'AVAILABLE' AND p.isBorrowable = true ORDER BY p.id ASC")
    List<PhysicalCopy> findAvailableBorrowableCopiesByDocumentId(@Param("docId") UUID docId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PhysicalCopy p WHERE p.document.id = :docId AND p.status = 'AVAILABLE' AND p.isBorrowable = true ORDER BY p.id ASC")
    List<PhysicalCopy> findAvailableBorrowableCopiesForUpdate(@Param("docId") UUID docId);
}
