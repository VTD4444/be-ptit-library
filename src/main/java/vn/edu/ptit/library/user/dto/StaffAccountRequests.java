package vn.edu.ptit.library.user.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import vn.edu.ptit.library.common.enums.UserRole;

/** Yêu cầu của API quản lý tài khoản nhân viên (thủ thư, quản trị viên). */
public final class StaffAccountRequests {
    private StaffAccountRequests() {
    }

    public record Create(
            @NotBlank @Size(max = 50) String userCode,
            @NotBlank @Size(max = 255) String fullName,
            @NotBlank @Email @Size(max = 255) String email,
            @Size(max = 20) String phone,
            Long departmentId,
            @NotNull UserRole role,
            @NotBlank @Size(min = 8, max = 72) String password) {
        public Create {
            userCode = userCode == null ? null : userCode.trim().toUpperCase();
            fullName = fullName == null ? null : fullName.trim();
            email = email == null ? null : email.trim().toLowerCase();
            phone = phone == null || phone.isBlank() ? null : phone.trim();
        }
    }

    public record ChangeRole(@NotNull UserRole role) {
    }

    public record ResetPassword(@NotBlank @Size(min = 8, max = 72) String password) {
    }

    /** Người dùng tự đổi mật khẩu: phải nhập đúng mật khẩu hiện tại. */
    public record ChangeOwnPassword(
            @NotBlank String currentPassword,
            @NotBlank @Size(min = 8, max = 72) String newPassword) {
    }
}
