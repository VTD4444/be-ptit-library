package vn.edu.ptit.library;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.util.TimeZone;

@SpringBootApplication
public class SmartLibraryApplication {

    public static void main(String[] args) {
        // Cố định giờ Việt Nam cho mọi máy chủ. Windows báo múi giờ cũ "Asia/Saigon" mà Postgres 17 không nhận
        // (backend không kết nối được DB), còn máy chủ cloud thường chạy UTC làm lệch ngày quá hạn và lịch 8h sáng.
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"));
        SpringApplication.run(SmartLibraryApplication.class, args);
    }
}
