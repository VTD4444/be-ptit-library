package vn.edu.ptit.library.circulation.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.edu.ptit.library.circulation.dto.*;
import vn.edu.ptit.library.circulation.entity.LoanPolicy;
import vn.edu.ptit.library.circulation.entity.PenaltyType;
import vn.edu.ptit.library.circulation.repository.CirculationFineRepository;
import vn.edu.ptit.library.circulation.repository.LoanPolicyRepository;
import vn.edu.ptit.library.circulation.repository.PenaltyTypeRepository;
import vn.edu.ptit.library.circulation.service.CirculationConfigurationService;
import vn.edu.ptit.library.common.exception.AppException;
import vn.edu.ptit.library.common.exception.ErrorCode;

import java.util.List;
import java.util.Objects;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CirculationConfigurationServiceImpl implements CirculationConfigurationService {
    private final LoanPolicyRepository policyRepository;
    private final PenaltyTypeRepository penaltyRepository;
    private final CirculationFineRepository fineRepository;

    @Override
    public List<PolicyResponse> getPolicies() {
        return policyRepository.findAll(Sort.by("id")).stream().map(PolicyResponse::from).toList();
    }

    @Override
    @Transactional
    public PolicyResponse createPolicy(PolicyUpdateRequest request) {
        checkPolicyScope(request, null);
        var policy = LoanPolicy.builder().userType(request.userType().name()).docType(request.docType())
                .loanDays(request.loanDays()).maxLoans(request.maxLoans()).maxRenewals(request.maxRenewals())
                .holdExpiryDays(request.holdExpiryDays()).build();
        return PolicyResponse.from(policyRepository.save(policy));
    }

    @Override
    @Transactional
    public void deletePolicy(Long id) {
        var policy = policyRepository.findById(id).orElseThrow(() ->
                new AppException(ErrorCode.RESOURCE_NOT_FOUND, "Không tìm thấy chính sách mượn trả"));
        policyRepository.delete(policy);
    }

    @Override
    @Transactional
    public PolicyResponse updatePolicy(Long id, PolicyUpdateRequest request) {
        var policy = policyRepository.findById(id).orElseThrow(() ->
                new AppException(ErrorCode.RESOURCE_NOT_FOUND, "Khong tim thay chinh sach muon tra"));
        checkPolicyScope(request, id);
        policy.setUserType(request.userType().name());
        policy.setDocType(request.docType());
        policy.setLoanDays(request.loanDays());
        policy.setMaxLoans(request.maxLoans());
        policy.setMaxRenewals(request.maxRenewals());
        policy.setHoldExpiryDays(request.holdExpiryDays());
        return PolicyResponse.from(policyRepository.save(policy));
    }

    @Override
    public List<PenaltyTypeResponse> getPenaltyTypes() {
        return penaltyRepository.findAll(Sort.by("id")).stream().map(PenaltyTypeResponse::from).toList();
    }

    @Override
    @Transactional
    public PenaltyTypeResponse createPenaltyType(PenaltyTypeCreateRequest request) {
        checkCode(request.code(), null);
        var type = PenaltyType.builder().code(request.code()).name(request.name())
                .unitName(request.unitName()).unitPrice(request.unitPrice()).build();
        return PenaltyTypeResponse.from(penaltyRepository.save(type));
    }

    @Override
    @Transactional
    public PenaltyTypeResponse updatePenaltyType(PenaltyTypeUpdateRequest request) {
        var type = penaltyRepository.findById(request.id()).orElseThrow(() ->
                new AppException(ErrorCode.RESOURCE_NOT_FOUND, "Khong tim thay loai phat"));
        checkCode(request.code(), request.id());
        type.setCode(request.code());
        type.setName(request.name());
        type.setUnitName(request.unitName());
        type.setUnitPrice(request.unitPrice());
        return PenaltyTypeResponse.from(penaltyRepository.save(type));
    }

    @Override
    @Transactional
    public void deletePenaltyType(Long id) {
        var type = penaltyRepository.findById(id).orElseThrow(() ->
                new AppException(ErrorCode.RESOURCE_NOT_FOUND, "Không tìm thấy loại phạt"));
        if (fineRepository.existsByPenaltyTypeId(id)) {
            throw new AppException(ErrorCode.DUPLICATE_RESOURCE,
                    "Loại phạt đã được dùng trong các khoản phạt, không thể xoá. Hãy sửa thay vì xoá.");
        }
        penaltyRepository.delete(type);
    }

    /** Moi cap (loai ban doc, loai tai lieu) chi co mot chinh sach: viec muon tra tra cuu theo dung cap nay. */
    private void checkPolicyScope(PolicyUpdateRequest request, Long currentId) {
        policyRepository.findByUserTypeAndDocType(request.userType().name(), request.docType()).ifPresent(existing -> {
            if (!Objects.equals(existing.getId(), currentId)) {
                throw new AppException(ErrorCode.DUPLICATE_RESOURCE,
                        "Đã có chính sách cho loại bạn đọc và loại tài liệu này");
            }
        });
    }

    private void checkCode(String code, Long currentId) {
        // This check does not replace a database unique constraint under concurrent writes.
        penaltyRepository.findByCode(code).ifPresent(existing -> {
            if (!Objects.equals(existing.getId(), currentId)) {
                throw new AppException(ErrorCode.DUPLICATE_RESOURCE, "Ma loai phat da ton tai");
            }
        });
    }
}
