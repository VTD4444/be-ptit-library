package vn.edu.ptit.library.circulation.repository;

import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.util.StringUtils;
import vn.edu.ptit.library.catalog.entity.Document;
import vn.edu.ptit.library.catalog.entity.PhysicalCopy;
import vn.edu.ptit.library.circulation.entity.Circulation;
import vn.edu.ptit.library.user.entity.User;

import java.time.OffsetDateTime;
import java.util.UUID;

public final class CirculationSpecification {

    private CirculationSpecification() {
    }

    public static Specification<Circulation> filter(
            UUID userId,
            String keyword,
            String status,
            OffsetDateTime fromDate,
            OffsetDateTime toDate,
            OffsetDateTime now) {
        return Specification.where(hasUserId(userId))
                .and(hasKeyword(keyword))
                .and(hasStatus(status, now))
                .and(borrowedFrom(fromDate))
                .and(borrowedTo(toDate));
    }

    private static Specification<Circulation> hasUserId(UUID userId) {
        if (userId == null) {
            return null;
        }
        return (root, query, cb) -> cb.equal(root.get("user").get("id"), userId);
    }

    private static Specification<Circulation> hasKeyword(String keyword) {
        if (!StringUtils.hasText(keyword)) {
            return null;
        }
        String pattern = "%" + keyword.trim().toLowerCase() + "%";
        return (root, query, cb) -> {
            Join<Circulation, User> user = root.join("user", JoinType.INNER);
            Join<Circulation, PhysicalCopy> copy = root.join("physicalCopy", JoinType.INNER);
            Join<PhysicalCopy, Document> doc = copy.join("document", JoinType.INNER);
            return cb.or(
                    cb.like(cb.lower(cb.coalesce(doc.get("title"), "")), pattern),
                    cb.like(cb.lower(cb.coalesce(copy.get("barcode"), "")), pattern),
                    cb.like(cb.lower(cb.coalesce(user.get("userCode"), "")), pattern),
                    cb.like(cb.lower(cb.coalesce(user.get("fullName"), "")), pattern),
                    cb.like(cb.lower(cb.coalesce(user.get("email"), "")), pattern)
            );
        };
    }

    private static Specification<Circulation> hasStatus(String status, OffsetDateTime now) {
        if (!StringUtils.hasText(status)) {
            return null;
        }
        String normalized = status.trim().toUpperCase();
        return switch (normalized) {
            case "BORROWING" -> (root, query, cb) -> cb.isNull(root.get("returnDate"));
            case "OVERDUE" -> (root, query, cb) -> cb.and(
                    cb.isNull(root.get("returnDate")),
                    cb.lessThan(root.get("dueDate"), now)
            );
            case "RETURNED" -> (root, query, cb) -> cb.isNotNull(root.get("returnDate"));
            case "RETURNED_ON_TIME" -> (root, query, cb) -> cb.and(
                    cb.isNotNull(root.get("returnDate")),
                    cb.or(
                            cb.isNull(root.get("dueDate")),
                            cb.lessThanOrEqualTo(root.get("returnDate"), root.get("dueDate"))
                    )
            );
            case "RETURNED_LATE" -> (root, query, cb) -> cb.and(
                    cb.isNotNull(root.get("returnDate")),
                    cb.greaterThan(root.get("returnDate"), root.get("dueDate"))
            );
            case "RENEWED" -> (root, query, cb) -> cb.greaterThan(root.get("renewalsCount"), 0);
            default -> null;
        };
    }

    private static Specification<Circulation> borrowedFrom(OffsetDateTime fromDate) {
        if (fromDate == null) {
            return null;
        }
        return (root, query, cb) -> cb.greaterThanOrEqualTo(root.get("borrowDate"), fromDate);
    }

    private static Specification<Circulation> borrowedTo(OffsetDateTime toDate) {
        if (toDate == null) {
            return null;
        }
        return (root, query, cb) -> cb.lessThanOrEqualTo(root.get("borrowDate"), toDate);
    }
}
