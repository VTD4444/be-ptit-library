package vn.edu.ptit.library.circulation.dto;

import jakarta.validation.constraints.Min;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReturnFineRequestDto {

    /** ID loai hinh phat trong bang penalty_types; null neu la khoan phat them tuy chinh. */
    private Long penaltyTypeId;

    /** So luong ap dung (VD: so trang rach); tong tien = unitPrice * quantity. */
    @Builder.Default
    @Min(value = 1, message = "So luong phat phai lon hon hoac bang 1")
    private Integer quantity = 1;

    /** So tien phat tuy chinh (dung khi penaltyTypeId == null hoac loai phat co don gia = 0). */
    @Min(value = 0, message = "So tien phat khong duoc am")
    private Long customAmount;

    /** Ly do hoac ghi chu cho khoan phat. */
    private String note;
}
