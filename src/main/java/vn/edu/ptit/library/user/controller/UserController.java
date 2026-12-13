package vn.edu.ptit.library.user.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.edu.ptit.library.catalog.dto.FavoriteDocumentDto;
import vn.edu.ptit.library.catalog.service.DocumentInteractionService;
import vn.edu.ptit.library.common.dto.ApiResponse;
import vn.edu.ptit.library.common.dto.PageResponse;
import vn.edu.ptit.library.common.dto.PaginationRequest;
import vn.edu.ptit.library.common.util.SecurityUtils;
import vn.edu.ptit.library.user.dto.StaffAccountRequests;
import vn.edu.ptit.library.user.dto.UpdateProfileRequest;
import vn.edu.ptit.library.user.dto.UserDto;
import vn.edu.ptit.library.user.dto.UserProfileResponse;
import vn.edu.ptit.library.user.service.StaffAccountService;
import vn.edu.ptit.library.user.service.UserService;

import java.util.UUID;

@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
@Tag(name = "Users", description = "Quan ly nguoi dung va ban doc")
public class UserController {

    private final UserService userService;
    private final DocumentInteractionService documentInteractionService;
    private final StaffAccountService staffAccountService;

    @GetMapping("/profile")
    @Operation(summary = "Xem thong tin ca nhan hien tai")
    public ApiResponse<UserProfileResponse> getProfile() {
        UUID currentUserId = SecurityUtils.getCurrentUserIdOrThrow();
        return ApiResponse.success(userService.getProfile(currentUserId));
    }

    @PutMapping("/profile")
    @Operation(summary = "Cap nhat thong tin lien he ca nhan")
    public ApiResponse<UserProfileResponse> updateProfile(@Valid @RequestBody UpdateProfileRequest request) {
        UUID currentUserId = SecurityUtils.getCurrentUserIdOrThrow();
        return ApiResponse.success("Cập nhật thông tin liên hệ thành công", userService.updateProfile(currentUserId, request));
    }

    @PutMapping("/me/password")
    @Operation(summary = "Tu doi mat khau (can mat khau hien tai)")
    public ApiResponse<Void> changeOwnPassword(@Valid @RequestBody StaffAccountRequests.ChangeOwnPassword request) {
        staffAccountService.changeOwnPassword(SecurityUtils.getCurrentUserIdOrThrow(), request);
        return ApiResponse.success("Đổi mật khẩu thành công", null);
    }

    @GetMapping("/me/favorites")
    @Operation(summary = "Xem danh sach tai lieu yeu thich (tu sach ca nhan) co phan trang")
    public ApiResponse<PageResponse<FavoriteDocumentDto>> getMyFavorites(@Valid @ModelAttribute PaginationRequest request) {
        return ApiResponse.success(documentInteractionService.getMyFavorites(request));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Xem thong tin chi tiet nguoi dung theo ID")
    public ApiResponse<UserDto> getById(@PathVariable("id") UUID id) {
        return ApiResponse.success(userService.getById(id));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('LIBRARIAN', 'ADMIN')")
    @Operation(summary = "Danh sach nguoi dung co phan trang (Can bo / Admin)")
    public ApiResponse<PageResponse<UserDto>> getUsers(@Valid @ModelAttribute PaginationRequest request) {
        return ApiResponse.success(userService.getUsers(request));
    }
}
