"""
Nhãn bổ sung cho bộ Boolean v3 (đã kiểm tra tay theo văn bản gốc và chỉ mục của worker, 13/12/2026).
CAUSES: (mã truy vấn, nhan đề) -> nguyên nhân sai (ghi đè nhãn tự động của bool_eval.Diagnosis).
BOOL_EXTRA: (mã chủ đề gốc, document_id) -> mức liên quan cho tài liệu xếp hạng chưa có trong qrels.
"""
MARKET = "Rút gọn từ tiếng Anh: marketing → market nên khớp cả \"market\" (market segment, old market street)"
LOWFREQ = "Từ chỉ xuất hiện 1–2 lần trong tài liệu không có trong chỉ mục đảo TF-IDF của bản số"
CAUSES: dict[tuple[str, str], str] = {
    ("H01", "Tài liệu giáo khoa chuyên Tin – Quyển 1"): "Đáp án khớp nhầm \"primes\" (số nguyên tố) là biến thể của \"prim\": hệ thống đúng",
    ("H05", "Bài giảng Thuật toán và ứng dụng"): LOWFREQ + " (\"floyd\") nên NOT không loại được",
    ("H06", "Bài giảng Thiết kế hệ thống VLSI"): MARKET,
    ("H06", "Bài giảng Vật lý 2 và thí nghiệm"): MARKET,
    ("H06", "English Grammar Review – Ngữ pháp tiếng Anh cơ bản"): MARKET,
    ("H14", "Bài giảng Thiết kế hệ thống VLSI"): MARKET + " nên NOT loại nhầm",
    ("H14", "Bài giảng Xây dựng các hệ thống nhúng"): MARKET + " nên NOT loại nhầm",
    ("H15", "Bài giảng Thuật toán và ứng dụng"): LOWFREQ + " (\"binary search\")",
    ("H15", "Hướng dẫn thực hành Cấu trúc dữ liệu và giải thuật (HCMUS)"): LOWFREQ + " (\"binary search\")",
    ("H17", "Bài giảng Tin học cơ sở 2"): "Đồng nghĩa csdl mở rộng thành hai từ \"cơ sở\" + \"dữ liệu\" không bắt buộc liền nhau",
    ("H18", "Chuyên đề hình học tính toán"): "Tách từ: \"phương pháp quy hoạch động\" bị ghép thành một từ nên không khớp cụm \"quy hoạch động\"",
}
BOOL_EXTRA: dict[tuple[str, str], int] = {
    ('D01', '7d186976-5274-539a-9c80-99fe27098e12'): 1,
    ('D01', '97d4eaeb-c421-4da7-84d1-826ae23120ba'): 2,
    ('D01', 'f2afd755-c633-57e3-85fd-249aa1e40c77'): 1,
    ('D01', 'a908f183-b45f-4202-ae82-f18601adc43f'): 2,
    ('D01', '14a6c5e4-4aad-4f5f-a5eb-440851f2b20f'): 1,
    ('C01', '97d4eaeb-c421-4da7-84d1-826ae23120ba'): 1,
    ('C01', 'f9983250-7dcb-47d3-adaf-ea16d8540507'): 1,
    ('C01', '14a6c5e4-4aad-4f5f-a5eb-440851f2b20f'): 1,
    ('D01', '70914bc4-bb60-4675-8076-3c884153cf59'): 0,
    ('D01', 'a6ac63e1-582e-4781-bea1-c38a9e042a04'): 0,
    ('D01', '283b5368-a739-4aa4-aadd-1d48afc1094b'): 0,
    ('D01', '255c60a8-6b81-46cb-8f39-cfb22737f005'): 0,
    ('B06', '1cdbc4ad-38f1-4ae2-9b35-07a44dfe886e'): 0,
    ('B06', 'a6ac63e1-582e-4781-bea1-c38a9e042a04'): 0,
    ('B06', '6654e78a-8606-4860-add7-2e7979c60bd5'): 0,
    ('B06', '83ff1432-c904-4457-a1e2-c86068cb544b'): 0,
    ('B06', 'aeff1e38-1d53-4199-a9d4-25fa32a00894'): 0,
    ('D03', '70914bc4-bb60-4675-8076-3c884153cf59'): 0,
    ('D03', '6a121cf6-ee49-4a74-bb3e-9440372d5ee2'): 0,
    ('D03', '90bb4fb7-583d-464f-a68d-82010af70c5e'): 0,
    ('D03', 'ce1b88f1-e827-4a2c-aaca-0dbeff06441b'): 0,
    ('D03', 'a1f90dbf-e0d2-40b9-b1f0-dc969da3865f'): 0,
    ('D03', 'b4bde670-476e-406e-9b17-250f8a2b06f1'): 0,
    ('D03', '803c64c3-dab0-494c-b59f-30ae1753eabc'): 0,
    ('B11', '6c35bb63-8326-485f-8255-c7e68b196ffe'): 0,
    ('B11', '19009627-7f57-417c-ba51-5d4ed691dc56'): 0,
    ('B11', '1315cea3-1e77-456e-8bc2-c926eba739c5'): 0,
    ('C01', '8eb6c0a0-5ad4-4147-a0be-9633bfd8cf4f'): 0,
    ('C01', '12bce337-737b-40db-a3f4-ac771e9cc78b'): 0,
    ('C01', '3c3e8d12-4c70-4413-a839-044821dcfe2b'): 0,
    ('C01', '6654e78a-8606-4860-add7-2e7979c60bd5'): 0,
}
