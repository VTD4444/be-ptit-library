"""
Nhan bo sung cho tai lieu chua cham trong top-10 cua truy van R* hoac truy van tu do cung pham vi (Claude cham, can nguoi ra soat).
BOOL_EXTRA: (chu de goc bo v2, document_id) -> muc 0/1/2.
CAUSES: nguyen nhan sai da kiem tra tay tren ngu canh goc, (ma truy van, nhan de) -> nhan, de thay nhan tu dong.
"""
BOOL_EXTRA = {
    # B01 cây khung nhỏ nhất
    ("B01", "f8a4ae1e-9545-4591-b7f7-e06df79d50f8"): 0,  # Bài giảng Xử lý tiếng nói
    ("B01", "8eb6c0a0-5ad4-4147-a0be-9633bfd8cf4f"): 0,  # Cây hậu tố và một số ứng dụng trong xử lý xâu
    # A07 Michael Porter
    ("A07", "fdb40137-0509-43ef-b67e-7fc3321c4250"): 0,  # Bài giảng Quản trị học (mô hình động cơ thúc đẩy)
    # B08 kiểm thử hộp trắng / hộp đen: các kết quả dưới đây chỉ trùng chữ "trắng", "đen", "hộp"
    ("B08", "803c64c3-dab0-494c-b59f-30ae1753eabc"): 0,  # Sách bài tập Marketing căn bản
    ("B08", "255c60a8-6b81-46cb-8f39-cfb22737f005"): 0,  # Bài giảng Điện tử số
    ("B08", "19009627-7f57-417c-ba51-5d4ed691dc56"): 0,  # Bài giảng Phát triển phần mềm hướng dịch vụ (trang trắng UDDI)
    ("B08", "209bc6d7-e53c-451c-bddd-c5af5d1d23a2"): 0,  # Một số vấn đề đáng chú ý trong môn tin học (hộp sơn trắng/đen)
    ("B08", "d9891fbc-aa7b-4a6a-976e-394e2149259a"): 0,  # Bài giảng Toán kỹ thuật (nhiễu trắng)
    ("B08", "224fe228-1d19-4106-9724-1b021e6b0bd8"): 0,  # Bài giảng Tin học cơ sở 3 (hộp công cụ)
    ("B08", "f9983250-7dcb-47d3-adaf-ea16d8540507"): 0,  # Bài giảng Ngôn ngữ lập trình C++ (hộp chọn)
    # B12 phân đoạn thị trường, định vị
    ("B12", "6654e78a-8606-4860-add7-2e7979c60bd5"): 1,  # Đạo đức kinh doanh: nêu marketing mục tiêu, phân đoạn
    ("B12", "a1f90dbf-e0d2-40b9-b1f0-dc969da3865f"): 1,  # Truyền thông marketing: hướng tới phân đoạn thị trường
    ("B12", "3411f339-f802-407c-a64a-e023944a3ec7"): 1,  # Sách bài tập PP nghiên cứu Marketing: phân đoạn theo nhân khẩu
    ("B12", "70914bc4-bb60-4675-8076-3c884153cf59"): 0,  # Bài giảng Phân tích Web
    ("B12", "dcb5b042-d3de-453d-a250-ce5ac1d99659"): 0,  # Bài giảng Ứng dụng đa phương tiện trong kinh doanh
    # C01 đường đi ngắn nhất
    ("C01", "97d4eaeb-c421-4da7-84d1-826ae23120ba"): 2,  # Bài giảng Thuật toán và ứng dụng: Bellman-Ford, đường đi ngắn nhất
    ("C01", "b184b88c-1341-4828-858e-1998f3d5d936"): 0,  # Cây và quy hoạch động trên cây (chỉ dùng làm định nghĩa khoảng cách)
    # C08 đảm bảo phần mềm ít lỗi
    ("C08", "19009627-7f57-417c-ba51-5d4ed691dc56"): 1,  # Phát triển phần mềm hướng dịch vụ: kiểm thử microservices
    ("C08", "fdb40137-0509-43ef-b67e-7fc3321c4250"): 0,  # Bài giảng Quản trị học
    ("C08", "759c5047-ecb7-4db3-91a4-727be5b7eb46"): 0,  # Bài giảng Quản trị nhân lực
    ("C08", "d5d12d1b-c621-4e79-8d7f-b4781f8a7d07"): 0,  # Bài giảng Quản trị tài chính doanh nghiệp
    ("C08", "279809dc-ebc3-451c-8834-46f508871a93"): 0,  # Hướng dẫn thực hành CTDL&GT (HCMUS): bài tập gỡ lỗi
    # B11 điểm hòa vốn
    ("B11", "a1f90dbf-e0d2-40b9-b1f0-dc969da3865f"): 1,  # Truyền thông marketing: chỉ tiêu doanh số hòa vốn
    ("B11", "6a121cf6-ee49-4a74-bb3e-9440372d5ee2"): 0,  # Bài giảng Quản trị chiến lược (điểm mạnh, điểm yếu)
    ("B11", "d3f1f73b-1933-48ea-895e-8c1de05d026d"): 0,  # Bài giảng Lập trình mạng
    ("B11", "85b768b2-f48e-4200-8e77-991a7a790689"): 0,  # Bài giảng Quản trị bán hàng
    ("B11", "8e4f8cba-d096-4d63-a5c7-c8657a7474f3"): 0,  # Bài giảng Truyền thông marketing tích hợp
    ("B11", "7cc096fd-853a-4ce0-9bdb-1ede9c6e88cc"): 0,  # Bài giảng Phân tích hoạt động kinh doanh (đoạn trích về cân bằng tài chính)
    # C03 tạo động lực cho nhân viên
    ("C03", "8e4f8cba-d096-4d63-a5c7-c8657a7474f3"): 0,  # Truyền thông marketing tích hợp
    ("C03", "6a121cf6-ee49-4a74-bb3e-9440372d5ee2"): 0,  # Quản trị chiến lược (chỉ nhắc "hệ thống tạo động lực")
    ("C03", "b4bde670-476e-406e-9b17-250f8a2b06f1"): 0,  # Giáo trình Thương mại điện tử
    ("C03", "aeff1e38-1d53-4199-a9d4-25fa32a00894"): 0,  # Vật lý 1 (động lực học)
    ("C03", "8213e0eb-4f91-4c8d-9521-6a75f188e1e4"): 0,  # Đường lối cách mạng
    ("C03", "8f04efe8-3492-4ae2-b49d-1cd46febb38e"): 0,  # Quản trị marketing
    # A09 phương trình Maxwell: các kết quả chỉ trùng chữ "phương trình"
    ("A09", "255c60a8-6b81-46cb-8f39-cfb22737f005"): 0,
    ("A09", "27c13ffe-1d19-4a17-bf89-c8bcc4ee68e3"): 0,
    ("A09", "03db0518-aaf4-41ec-b8b4-c9ad7b44170e"): 0,
    ("A09", "f2cb6568-a6de-4b70-9565-18f45e5989da"): 0,
    ("A09", "da989468-c4e4-4947-9fc4-d37c2e4d6c2d"): 0,
    ("A09", "a6ac63e1-582e-4781-bea1-c38a9e042a04"): 0,
}

SEG_EN = "Tách từ: thuật ngữ tiếng Anh / tên riêng bị ghép với từ kế bên (binary_search, huffman_tree, michael_porter, floyd_warshall)"
SEG_VI = "Tách từ: ghép sai ranh giới từ tiếng Việt (phương_pháp_quy_hoạch + động)"
STOP = "Hư từ bị bỏ nên \"cụm từ\" vẫn khớp khi có từ chen giữa (đảm bảo được chất lượng)"
SYN = "Đồng nghĩa nhiều từ (csdl → cơ sở dữ liệu) không giữ liền kề"
LEMMA = "Chuẩn hóa tiếng Anh quá tay: marketing → market nên NOT loại cả tài liệu có \"market\""
ORACLE = "Đáp án khớp rộng: \"nhân viên\" nằm trong \"công nhân viên\" (hệ thống đúng)"
CAUSES = {
    ("H05", "Bài giảng Truyền thông nội bộ trong tổ chức"): STOP,
    ("H05", "Bài giảng Xử lý tiếng nói"): STOP,
    ("R09", "Giáo trình Thương mại điện tử"): STOP,
    ("H14", "Bài giảng Ngôn ngữ lập trình C++"): SYN,
    ("H11", "Bài giảng Thiết kế hệ thống VLSI"): LEMMA,
    ("H11", "Bài giảng Xây dựng các hệ thống nhúng"): LEMMA,
    ("H12", "Bài giảng Thuật toán và ứng dụng"): SEG_EN,
    ("H03", "Bài giảng Thuật toán và ứng dụng"): SEG_EN,  # NOT floyd không loại được "Floyd Warshall"
    ("H12", "Hướng dẫn thực hành Cấu trúc dữ liệu và giải thuật (HCMUS)"): SEG_EN,
    ("R02", "Quy hoạch động và các bài toán (KCBOOK3)"): SEG_EN,
    ("R03", "Bài giảng Quản trị bán hàng"): SEG_EN,
    ("H15", "Chuyên đề hình học tính toán"): SEG_VI,
    ("R09", "Bài giảng Đường lối cách mạng của Đảng Cộng sản Việt Nam"): ORACLE,
}
