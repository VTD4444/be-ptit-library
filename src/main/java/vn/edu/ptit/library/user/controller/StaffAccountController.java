package vn.edu.ptit.library.user.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import vn.edu.ptit.library.common.dto.ApiResponse;
import vn.edu.ptit.library.user.dto.StaffAccountRequests;
import vn.edu.ptit.library.user.dto.UserDto;
import vn.edu.ptit.library.user.service.StaffAccountService;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/staff-accounts")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Staff Accounts", description = "Quan ly tai khoan nhan vien danh cho Admin")
public class StaffAccountController {
    private final StaffAccountService staffAccountService;

    @GetMapping
    @Operation(summary = "Danh sach tai khoan thu thu va quan tri vien")
    public ApiResponse<List<UserDto>> list() {
        return ApiResponse.success(staffAccountService.listStaff());
    }

    @PostMapping
    @Operation(summary = "Tao tai khoan nhan vien")
    public ApiResponse<UserDto> create(@Valid @RequestBody StaffAccountRequests.Create request) {
        return ApiResponse.success("Đã tạo tài khoản nhân viên", staffAccountService.create(request));
    }

    @PutMapping("/{id}/role")
    @Operation(summary = "Doi vai tro nhan vien")
    public ApiResponse<UserDto> changeRole(@PathVariable("id") UUID id,
                                           @Valid @RequestBody StaffAccountRequests.ChangeRole request) {
        return ApiResponse.success("Đã cập nhật vai trò", staffAccountService.changeRole(id, request));
    }

    @PutMapping("/{id}/password")
    @Operation(summary = "Dat lai mat khau nhan vien")
    public ApiResponse<Void> resetPassword(@PathVariable("id") UUID id,
                                           @Valid @RequestBody StaffAccountRequests.ResetPassword request) {
        staffAccountService.resetPassword(id, request);
        return ApiResponse.success("Đã đặt lại mật khẩu", null);
    }
}
