package vn.edu.ptit.library.user.service;

import vn.edu.ptit.library.user.dto.StaffAccountRequests;
import vn.edu.ptit.library.user.dto.UserDto;

import java.util.List;
import java.util.UUID;

public interface StaffAccountService {
    List<UserDto> listStaff();

    UserDto create(StaffAccountRequests.Create request);

    UserDto changeRole(UUID id, StaffAccountRequests.ChangeRole request);

    void resetPassword(UUID id, StaffAccountRequests.ResetPassword request);

    void changeOwnPassword(UUID userId, StaffAccountRequests.ChangeOwnPassword request);
}
