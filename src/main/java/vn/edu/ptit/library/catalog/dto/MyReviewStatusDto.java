package vn.edu.ptit.library.catalog.dto;

/**
 * Đánh giá của người dùng hiện tại cho một tài liệu.
 *
 * @param review đánh giá đã gửi (null nếu chưa có) — trang viết đánh giá dùng để điền sẵn khi sửa
 */
public record MyReviewStatusDto(ReviewDto review) {
}
