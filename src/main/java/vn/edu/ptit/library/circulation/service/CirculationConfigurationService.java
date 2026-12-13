package vn.edu.ptit.library.circulation.service;

import java.util.List;
import vn.edu.ptit.library.circulation.dto.*;

public interface CirculationConfigurationService {
    List<PolicyResponse> getPolicies();
    PolicyResponse createPolicy(PolicyUpdateRequest request);
    PolicyResponse updatePolicy(Long id, PolicyUpdateRequest request);
    void deletePolicy(Long id);
    List<PenaltyTypeResponse> getPenaltyTypes();
    PenaltyTypeResponse createPenaltyType(PenaltyTypeCreateRequest request);
    PenaltyTypeResponse updatePenaltyType(PenaltyTypeUpdateRequest request);
    void deletePenaltyType(Long id);
}
