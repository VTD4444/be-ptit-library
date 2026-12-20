package vn.edu.ptit.library.user.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.edu.ptit.library.common.enums.UserRole;
import vn.edu.ptit.library.common.enums.UserStatus;
import vn.edu.ptit.library.common.enums.UserType;
import vn.edu.ptit.library.common.exception.AppException;
import vn.edu.ptit.library.common.exception.ErrorCode;
import vn.edu.ptit.library.common.util.SecurityUtils;
import vn.edu.ptit.library.user.dto.StaffAccountRequests;
import vn.edu.ptit.library.user.dto.UserDto;
import vn.edu.ptit.library.user.entity.Department;
import vn.edu.ptit.library.user.entity.User;
import vn.edu.ptit.library.user.repository.DepartmentRepository;
import vn.edu.ptit.library.user.repository.UserRepository;
import vn.edu.ptit.library.user.service.StaffAccountService;

import java.util.List;
import java.util.UUID;

/**
 * Tài khoản nhân viên (LIBRARIAN, ADMIN) do quản trị viên tạo và phân quyền.
 * Bạn đọc tự đăng ký qua /api/auth, không tạo ở đây.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class StaffAccountServiceImpl implements StaffAccountService {
    private static final List<String> STAFF_ROLES = List.of(UserRole.LIBRARIAN.name(), UserRole.ADMIN.name());

    private final UserRepository userRepository;
    private final DepartmentRepository departmentRepository;
    private final PasswordEncoder passwordEncoder;

    @Override
    public List<UserDto> listStaff() {
        return userRepository.findByRoleInOrderByRoleAscFullNameAsc(STAFF_ROLES).stream()
                .map(this::toDto)
                .toList();
    }

    @Override
    @Transactional
    public UserDto create(StaffAccountRequests.Create request) {
        requireStaffRole(request.role());
        if (userRepository.existsByUserCodeIgnoreCase(request.userCode())) {
            throw new AppException(ErrorCode.DUPLICATE_RESOURCE, "Mã nhân viên đã tồn tại");
        }
        if (userRepository.findByEmailIgnoreCase(request.email()).isPresent()) {
            throw new AppException(ErrorCode.DUPLICATE_RESOURCE, "Email đã được dùng cho tài khoản khác");
        }
        Department department = findDepartment(request.departmentId());

        User user = User.builder()
                .userCode(request.userCode())
                .fullName(request.fullName())
                .email(request.email())
                .phone(request.phone())
                .department(department)
                .role(request.role().name())
                .userType(UserType.STAFF.name())
                .status(UserStatus.ACTIVE.name())
                .passwordHash(passwordEncoder.encode(request.password()))
                .build();
        return toDto(userRepository.save(user));
    }

    @Override
    @Transactional
    public UserDto changeRole(UUID id, StaffAccountRequests.ChangeRole request) {
        requireStaffRole(request.role());
        User user = findStaff(id);
        if (user.getId().equals(SecurityUtils.getCurrentUserIdOrThrow())) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Không thể tự đổi vai trò của chính mình");
        }
        // Luôn phải còn ít nhất một quản trị viên đang hoạt động
        boolean demotingAdmin = UserRole.ADMIN.name().equalsIgnoreCase(user.getRole()) && request.role() != UserRole.ADMIN;
        boolean isActive = UserStatus.ACTIVE.name().equalsIgnoreCase(user.getStatus());
        if (demotingAdmin && isActive
                && userRepository.countByRoleAndStatus(UserRole.ADMIN.name(), UserStatus.ACTIVE.name()) <= 1) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Không thể hạ quyền quản trị viên đang hoạt động cuối cùng");
        }
        user.setRole(request.role().name());
        return toDto(userRepository.save(user));
    }

    @Override
    @Transactional
    public void resetPassword(UUID id, StaffAccountRequests.ResetPassword request) {
        User user = findStaff(id);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        userRepository.save(user);
    }

    @Override
    @Transactional
    public void changeOwnPassword(UUID userId, StaffAccountRequests.ChangeOwnPassword request) {
        User user = userRepository.findById(userId).orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        // Tài khoản SSO không có mật khẩu thư viện để đổi
        if (user.getPasswordHash() == null || user.getPasswordHash().isBlank()) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Tài khoản đăng nhập bằng Microsoft, không có mật khẩu thư viện");
        }
        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Mật khẩu hiện tại không đúng");
        }
        if (passwordEncoder.matches(request.newPassword(), user.getPasswordHash())) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Mật khẩu mới phải khác mật khẩu hiện tại");
        }
        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        userRepository.save(user);
    }

    /** Đơn vị theo id (null nếu không chọn đơn vị). */
    private Department findDepartment(Long departmentId) {
        if (departmentId == null) {
            return null;
        }
        return departmentRepository.findById(departmentId).orElseThrow(() ->
                new AppException(ErrorCode.RESOURCE_NOT_FOUND, "Không tìm thấy đơn vị"));
    }

    /** Người dùng theo id, phải là nhân viên (LIBRARIAN hoặc ADMIN). */
    private User findStaff(UUID id) {
        User user = userRepository.findById(id).orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        if (!STAFF_ROLES.contains(String.valueOf(user.getRole()).toUpperCase())) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Tài khoản này không phải tài khoản nhân viên");
        }
        return user;
    }

    private static void requireStaffRole(UserRole role) {
        if (role != UserRole.LIBRARIAN && role != UserRole.ADMIN) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Vai trò nhân viên chỉ được là LIBRARIAN hoặc ADMIN");
        }
    }

    private UserDto toDto(User user) {
        Department department = user.getDepartment();
        return UserDto.builder()
                .id(user.getId())
                .userCode(user.getUserCode())
                .fullName(user.getFullName())
                .email(user.getEmail())
                .role(user.getRole())
                .userType(user.getUserType())
                .departmentId(department != null ? department.getId() : null)
                .departmentName(department != null ? department.getName() : null)
                .status(user.getStatus())
                .phone(user.getPhone())
                .lockReason(user.getLockReason())
                .build();
    }
}
