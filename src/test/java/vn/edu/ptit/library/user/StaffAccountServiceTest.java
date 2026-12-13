package vn.edu.ptit.library.user;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import vn.edu.ptit.library.circulation.repository.CirculationFineRepository;
import vn.edu.ptit.library.common.enums.UserRole;
import vn.edu.ptit.library.common.exception.AppException;
import vn.edu.ptit.library.common.exception.ErrorCode;
import vn.edu.ptit.library.security.CustomUserDetails;
import vn.edu.ptit.library.user.dto.StaffAccountRequests;
import vn.edu.ptit.library.user.dto.UpdateUserStatusRequest;
import vn.edu.ptit.library.user.entity.User;
import vn.edu.ptit.library.user.repository.DepartmentRepository;
import vn.edu.ptit.library.user.repository.UserRepository;
import vn.edu.ptit.library.user.service.impl.StaffAccountServiceImpl;
import vn.edu.ptit.library.user.service.impl.UserServiceImpl;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class StaffAccountServiceTest {
    private final UserRepository users = mock(UserRepository.class);
    private final DepartmentRepository departments = mock(DepartmentRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final StaffAccountServiceImpl staff = new StaffAccountServiceImpl(users, departments, encoder);
    private final UserServiceImpl userService = new UserServiceImpl(users, mock(CirculationFineRepository.class));

    private final UUID me = UUID.randomUUID();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private void loginAs(String role) {
        var details = CustomUserDetails.builder().id(me).role(role).status("ACTIVE").build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                details, null, List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    private User user(String role, String status) {
        return User.builder().id(UUID.randomUUID()).role(role).status(status).build();
    }

    private static void assertError(Runnable call, ErrorCode code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(AppException.class,
                ex -> assertThat(ex.getErrorCode()).isEqualTo(code));
    }

    @Test
    void createsActiveStaffAccountWithHashedPassword() {
        when(users.existsByUserCodeIgnoreCase("LIB009")).thenReturn(false);
        when(users.findByEmailIgnoreCase("lib9@ptit.edu.vn")).thenReturn(Optional.empty());
        when(encoder.encode("matkhau123")).thenReturn("hash");
        when(users.save(any())).thenAnswer(call -> call.getArgument(0));

        var dto = staff.create(new StaffAccountRequests.Create(" lib009 ", " Nguyễn Văn A ", " LIB9@ptit.edu.vn ",
                "", null, UserRole.LIBRARIAN, "matkhau123"));

        assertThat(dto.getUserCode()).isEqualTo("LIB009");
        assertThat(dto.getEmail()).isEqualTo("lib9@ptit.edu.vn");
        assertThat(dto.getRole()).isEqualTo("LIBRARIAN");
        assertThat(dto.getStatus()).isEqualTo("ACTIVE");
        verify(users).save(argThat(u -> "hash".equals(u.getPasswordHash()) && "STAFF".equals(u.getUserType())));
    }

    @Test
    void rejectsReaderRoleAndDuplicates() {
        assertError(() -> staff.create(new StaffAccountRequests.Create("X1", "X", "x@ptit.edu.vn", null, null,
                UserRole.READER, "matkhau123")), ErrorCode.INVALID_REQUEST);
        when(users.existsByUserCodeIgnoreCase("X2")).thenReturn(true);
        assertError(() -> staff.create(new StaffAccountRequests.Create("X2", "X", "x@ptit.edu.vn", null, null,
                UserRole.ADMIN, "matkhau123")), ErrorCode.DUPLICATE_RESOURCE);
        verify(users, never()).save(any());
    }

    @Test
    void cannotChangeOwnRoleOrDemoteLastActiveAdmin() {
        loginAs("ADMIN");
        var self = User.builder().id(me).role("ADMIN").status("ACTIVE").build();
        when(users.findById(me)).thenReturn(Optional.of(self));
        assertError(() -> staff.changeRole(me, new StaffAccountRequests.ChangeRole(UserRole.LIBRARIAN)),
                ErrorCode.INVALID_REQUEST);

        var otherAdmin = user("ADMIN", "ACTIVE");
        when(users.findById(otherAdmin.getId())).thenReturn(Optional.of(otherAdmin));
        when(users.countByRoleAndStatus("ADMIN", "ACTIVE")).thenReturn(1L);
        assertError(() -> staff.changeRole(otherAdmin.getId(), new StaffAccountRequests.ChangeRole(UserRole.LIBRARIAN)),
                ErrorCode.INVALID_REQUEST);

        when(users.countByRoleAndStatus("ADMIN", "ACTIVE")).thenReturn(2L);
        when(users.save(any())).thenAnswer(call -> call.getArgument(0));
        assertThat(staff.changeRole(otherAdmin.getId(), new StaffAccountRequests.ChangeRole(UserRole.LIBRARIAN)).getRole())
                .isEqualTo("LIBRARIAN");
    }

    @Test
    void passwordResetOnlyForStaff() {
        var reader = user("READER", "ACTIVE");
        when(users.findById(reader.getId())).thenReturn(Optional.of(reader));
        assertError(() -> staff.resetPassword(reader.getId(), new StaffAccountRequests.ResetPassword("matkhau123")),
                ErrorCode.INVALID_REQUEST);
        verify(users, never()).save(any());
    }

    @Test
    void changeOwnPasswordRequiresCurrentPassword() {
        var u = user("ADMIN", "ACTIVE");
        u.setPasswordHash("HASH");
        when(users.findById(u.getId())).thenReturn(Optional.of(u));
        when(encoder.matches("sai", "HASH")).thenReturn(false);
        assertError(() -> staff.changeOwnPassword(u.getId(), new StaffAccountRequests.ChangeOwnPassword("sai", "matkhaumoi1")),
                ErrorCode.INVALID_REQUEST);
        verify(users, never()).save(any());

        when(encoder.matches("dung", "HASH")).thenReturn(true);
        when(encoder.matches("matkhaumoi1", "HASH")).thenReturn(false);
        when(encoder.encode("matkhaumoi1")).thenReturn("NEW");
        staff.changeOwnPassword(u.getId(), new StaffAccountRequests.ChangeOwnPassword("dung", "matkhaumoi1"));
        assertThat(u.getPasswordHash()).isEqualTo("NEW");

        var microsoft = user("ADMIN", "ACTIVE");
        when(users.findById(microsoft.getId())).thenReturn(Optional.of(microsoft));
        assertError(() -> staff.changeOwnPassword(microsoft.getId(), new StaffAccountRequests.ChangeOwnPassword("x", "matkhaumoi1")),
                ErrorCode.INVALID_REQUEST);
    }

    @Test
    void librarianCannotLockStaffAndNobodyLocksThemselves() {
        loginAs("LIBRARIAN");
        var admin = user("ADMIN", "ACTIVE");
        when(users.findById(admin.getId())).thenReturn(Optional.of(admin));
        assertError(() -> userService.updateUserStatus(admin.getId(), new UpdateUserStatusRequest("LOCKED", "x")),
                ErrorCode.FORBIDDEN);

        var self = User.builder().id(me).role("LIBRARIAN").status("ACTIVE").build();
        when(users.findById(me)).thenReturn(Optional.of(self));
        assertError(() -> userService.updateUserStatus(me, new UpdateUserStatusRequest("LOCKED", "x")),
                ErrorCode.INVALID_REQUEST);

        var reader = user("READER", "ACTIVE");
        when(users.findById(reader.getId())).thenReturn(Optional.of(reader));
        assertError(() -> userService.updateUserStatus(reader.getId(), new UpdateUserStatusRequest("DELETED", null)),
                ErrorCode.INVALID_REQUEST);
        userService.updateUserStatus(reader.getId(), new UpdateUserStatusRequest("locked", "Mất thẻ"));
        assertThat(reader.getStatus()).isEqualTo("LOCKED");
        assertThat(reader.getLockReason()).isEqualTo("Mất thẻ");
    }

    @Test
    void lastActiveAdminCannotBeLocked() {
        loginAs("ADMIN");
        var admin = user("ADMIN", "ACTIVE");
        when(users.findById(admin.getId())).thenReturn(Optional.of(admin));
        when(users.countByRoleAndStatus("ADMIN", "ACTIVE")).thenReturn(1L);
        assertError(() -> userService.updateUserStatus(admin.getId(), new UpdateUserStatusRequest("LOCKED", "x")),
                ErrorCode.INVALID_REQUEST);
        assertThat(admin.getStatus()).isEqualTo("ACTIVE");
    }
}
