package vn.edu.ptit.library.circulation.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import vn.edu.ptit.library.circulation.service.CirculationService;

/**
 * Định kỳ huỷ các lượt đặt trước đã được giữ sách nhưng bạn đọc không đến nhận đúng hạn,
 * để bản sách được nhường cho người kế tiếp hoặc trở lại kệ.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class HoldExpiryScheduler {

    private final CirculationService circulationService;

    // Mặc định mỗi 30 phút; đổi bằng thuộc tính library.holds.expiry-cron
    @Scheduled(cron = "${library.holds.expiry-cron:0 */30 * * * *}")
    public void expireOverduePickups() {
        try {
            int count = circulationService.expireOverduePickups();
            if (count > 0) {
                log.info("Da huy {} luot dat truoc qua han nhan sach", count);
            }
        } catch (RuntimeException e) {
            // Lỗi tạm thời (mất kết nối CSDL...) không được làm dừng scheduler; lần chạy sau sẽ thử lại
            log.warn("Khong the xu ly dat truoc qua han nhan sach: {}", e.getMessage());
        }
    }
}
