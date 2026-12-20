"""Sinh eval/v3/topics.jsonl (70 chủ đề xếp hạng) và eval/v3/bool_topics.jsonl (30 truy vấn Boolean)."""
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent

# ---------------------------------------------------------------- 70 chủ đề xếp hạng

T = []


def add(i, group, domain, query, narrative, target=None):
    """Thêm một chủ đề; target: nhan đề tài liệu đích (nhóm G)."""
    t = {"id": i, "group": group, "domain": domain, "query": query, "narrative": narrative}
    if target:
        t["target"] = target
    T.append(t)


# A. Tên riêng / từ hiếm (10)
add("A01", "A", "cntt", "Bellman-Ford", "Liên quan: thuật toán Bellman-Ford tìm đường đi ngắn nhất (cho phép cạnh âm, phát hiện chu trình âm).")
add("A02", "A", "cntt", "Knuth-Morris-Pratt", "Liên quan: thuật toán so khớp chuỗi KMP, hàm tiền tố / bảng next. Mức 1 nếu chỉ nhắc tên.")
add("A03", "A", "dtvt", "mã Hamming", "Liên quan: mã Hamming phát hiện và sửa lỗi, khoảng cách Hamming, bit kiểm tra chẵn lẻ.")
add("A04", "A", "attt", "Kerberos", "Liên quan: giao thức xác thực Kerberos, máy chủ cấp vé (KDC, TGS), vé dịch vụ.")
add("A05", "A", "kinhte", "Philip Kotler", "Liên quan: quan điểm, định nghĩa hoặc mô hình marketing của Philip Kotler được trình bày/trích dẫn trong nội dung.")
add("A06", "A", "kinhte", "Adam Smith", "Liên quan: tư tưởng kinh tế của Adam Smith (bàn tay vô hình, phân công lao động, Của cải của các dân tộc).")
add("A07", "A", "dtvt", "định lý Nyquist", "Liên quan: định lý lấy mẫu Nyquist-Shannon, tần số Nyquist, tốc độ truyền tối đa của kênh.")
add("A08", "A", "attt", "Diffie-Hellman", "Liên quan: giao thức trao đổi khóa Diffie-Hellman và cơ sở toán học/điểm yếu của nó.")
add("A09", "A", "cntt", "máy Turing", "Liên quan: mô hình máy Turing, tính toán được, Alan Turing và phép thử Turing.")
add("A10", "A", "kinhte", "Frederick Taylor", "Liên quan: thuyết quản trị khoa học của Taylor, định mức lao động, trả lương theo sản phẩm.")

# B. Thuật ngữ chuyên ngành (14)
add("B01", "B", "dtvt", "định lý Thevenin và Norton", "Liên quan: mạch tương đương Thevenin/Norton, cách xác định nguồn và điện trở tương đương.")
add("B02", "B", "cntt", "chuẩn hóa cơ sở dữ liệu dạng chuẩn 3NF", "Liên quan: phụ thuộc hàm, các dạng chuẩn 1NF-3NF/BCNF, tách lược đồ quan hệ.")
add("B03", "B", "kinhte", "khấu hao tài sản cố định", "Liên quan: khái niệm và phương pháp tính khấu hao TSCĐ (đường thẳng, số dư giảm dần...), hạch toán khấu hao.")
add("B04", "B", "kinhte", "ma trận SWOT", "Liên quan: phân tích điểm mạnh, điểm yếu, cơ hội, thách thức và kết hợp chiến lược SO/ST/WO/WT.")
add("B05", "B", "cntt", "thuật toán quay lui", "Liên quan: kỹ thuật quay lui (backtracking), bài toán liệt kê, xếp hậu, mã đi tuần.")
add("B06", "B", "attt", "hệ mật RSA", "Liên quan: thuật toán mã hóa khóa công khai RSA: sinh khóa, mã hóa/giải mã, độ an toàn.")
add("B07", "B", "dtvt", "bộ đếm và thanh ghi dịch", "Liên quan: thiết kế bộ đếm đồng bộ/không đồng bộ và thanh ghi dịch bằng flip-flop.")
add("B08", "B", "kinhte", "độ co giãn của cầu theo giá", "Liên quan: hệ số co giãn của cầu theo giá, cách tính và ý nghĩa với doanh thu.")
add("B09", "B", "kinhte", "chu kỳ sống của sản phẩm", "Liên quan: các giai đoạn giới thiệu, tăng trưởng, bão hòa, suy thoái và chiến lược marketing tương ứng.")
add("B10", "B", "attt", "tường lửa và hệ thống phát hiện xâm nhập", "Liên quan: firewall, IDS/IPS, nguyên lý lọc gói và phát hiện tấn công.")
add("B11", "B", "cntt", "lập lịch CPU", "Liên quan: các thuật toán điều phối tiến trình FCFS, SJF, Round Robin, độ ưu tiên.")
add("B12", "B", "cntt", "kế thừa và đa hình", "Liên quan: kế thừa, đa hình, ghi đè phương thức trong lập trình hướng đối tượng.")
add("B13", "B", "kinhte", "thư tín dụng L/C", "Liên quan: phương thức thanh toán tín dụng chứng từ, quy trình mở và thanh toán L/C, UCP 600.")
add("B14", "B", "coban", "định luật bảo toàn động lượng", "Liên quan: phát biểu và ứng dụng định luật bảo toàn động lượng, va chạm.")

# C. Câu hỏi tự nhiên (12)
add("C01", "C", "cntt", "làm sao sắp xếp một dãy số thật nhanh khi dữ liệu rất lớn", "Liên quan: các thuật toán sắp xếp hiệu quả (quick sort, merge sort, heap sort), độ phức tạp O(n log n).")
add("C02", "C", "kinhte", "làm thế nào để giữ chân khách hàng cũ", "Liên quan: duy trì/chăm sóc khách hàng, lòng trung thành, quản trị quan hệ khách hàng.")
add("C03", "C", "attt", "vì sao không nên dùng chung một mật khẩu cho nhiều trang web", "Liên quan: rủi ro lộ mật khẩu, tấn công dò mật khẩu, chính sách mật khẩu và xác thực an toàn.")
add("C04", "C", "kinhte", "doanh nghiệp nên vay ngân hàng hay phát hành cổ phiếu để huy động vốn", "Liên quan: so sánh nguồn vốn nợ và vốn chủ sở hữu, cơ cấu vốn, chi phí vốn.")
add("C05", "C", "cntt", "làm sao để nhiều máy tính trao đổi dữ liệu qua mạng", "Liên quan: mô hình OSI/TCP-IP, giao thức truyền thông, lập trình socket.")
add("C06", "C", "dtvt", "tại sao tín hiệu số ít bị nhiễu hơn tín hiệu tương tự", "Liên quan: so sánh tín hiệu số và tương tự, khả năng chống nhiễu, tái tạo tín hiệu.")
add("C07", "C", "kinhte", "cách lập kế hoạch kinh doanh khi mới khởi nghiệp", "Liên quan: kế hoạch kinh doanh, các bước khởi sự doanh nghiệp, phân tích thị trường cho dự án mới.")
add("C08", "C", "coban", "Nhà nước pháp quyền là gì", "Liên quan: khái niệm, đặc trưng nhà nước pháp quyền, nhà nước pháp quyền XHCN Việt Nam.")
add("C09", "C", "cntt", "máy tính học từ dữ liệu như thế nào", "Liên quan: học máy, học có giám sát/không giám sát, mô hình huấn luyện từ dữ liệu.")
add("C10", "C", "kinhte", "vì sao giá cổ phiếu lên xuống mỗi ngày", "Liên quan: các yếu tố tác động giá chứng khoán, cung cầu trên thị trường chứng khoán.")
add("C11", "C", "phothong", "làm sao để ghi nhớ lâu và tập trung khi học", "Liên quan: kỹ thuật ghi nhớ, tăng khả năng tập trung, phương pháp học hiệu quả.")
add("C12", "C", "cntt", "làm sao kiểm tra một số có phải số nguyên tố hay không", "Liên quan: thuật toán kiểm tra số nguyên tố, sàng Eratosthenes, kiểm tra xác suất.")

# D. Tiếng Anh (8)
add("D01", "D", "cntt", "dynamic programming", "Liên quan: quy hoạch động, công thức truy hồi, bảng phương án.")
add("D02", "D", "attt", "denial of service attack", "Liên quan: tấn công từ chối dịch vụ DoS/DDoS và biện pháp phòng chống.")
add("D03", "D", "kinhte", "brand equity", "Liên quan: tài sản thương hiệu, giá trị thương hiệu và cách đo lường.")
add("D04", "D", "cntt", "data warehouse OLAP", "Liên quan: kho dữ liệu, mô hình đa chiều, xử lý phân tích trực tuyến OLAP.")
add("D05", "D", "dtvt", "microcontroller interrupt", "Liên quan: ngắt trong vi xử lý/vi điều khiển, chương trình phục vụ ngắt.")
add("D06", "D", "kinhte", "supply chain management", "Liên quan: quản trị chuỗi cung ứng, logistics, phân phối.")
add("D07", "D", "cntt", "object oriented design patterns", "Liên quan: mẫu thiết kế hướng đối tượng (singleton, factory, observer...), kiến trúc phần mềm.")
add("D08", "D", "kinhte", "search engine optimization", "Liên quan: tối ưu hóa công cụ tìm kiếm SEO, từ khóa, xếp hạng trang.")

# E. Đoạn văn dài (8)
add("E01", "E", "cntt", "Một thuật toán chia bài toán lớn thành các bài toán con giống nhau nhưng kích thước nhỏ hơn, giải đệ quy từng bài toán con rồi kết hợp lời giải của chúng lại để được lời giải của bài toán ban đầu, ví dụ như sắp xếp trộn.", "Liên quan: chiến lược chia để trị (divide and conquer), sắp xếp trộn, tìm kiếm nhị phân.")
add("E02", "E", "kinhte", "Khi lạm phát tăng cao, ngân hàng trung ương thường tăng lãi suất và thu hẹp lượng tiền trong lưu thông để kiềm chế giá cả, nhưng điều đó có thể làm chậm tăng trưởng kinh tế.", "Liên quan: chính sách tiền tệ, công cụ lãi suất, kiểm soát lạm phát.")
add("E03", "E", "attt", "Kẻ tấn công giả mạo một email từ ngân hàng, dẫn dụ người dùng bấm vào đường liên kết tới trang web giả và nhập tên đăng nhập, mật khẩu để đánh cắp thông tin tài khoản.", "Liên quan: tấn công lừa đảo phishing, kỹ nghệ xã hội, phòng chống.")
add("E04", "E", "dtvt", "Tín hiệu liên tục theo thời gian được lấy mẫu tại các thời điểm cách đều nhau, sau đó các giá trị mẫu được làm tròn về một số mức hữu hạn và biểu diễn bằng các từ mã nhị phân.", "Liên quan: điều chế xung mã PCM, lấy mẫu, lượng tử hóa, mã hóa.")
add("E05", "E", "kinhte", "Doanh nghiệp chi trả tiền lương cho người lao động dựa trên kết quả công việc, kết hợp các khoản thưởng và phúc lợi nhằm thu hút và giữ chân nhân tài.", "Liên quan: thù lao lao động, tiền lương, đãi ngộ nhân sự.")
add("E06", "E", "cntt", "Mỗi đối tượng gom dữ liệu và các phương thức thao tác trên dữ liệu đó, che giấu chi tiết bên trong và chỉ cho phép truy cập qua giao diện công khai.", "Liên quan: tính đóng gói, lớp và đối tượng trong lập trình hướng đối tượng.")
add("E07", "E", "coban", "Mọi sự vật, hiện tượng đều tồn tại trong mối liên hệ phổ biến và luôn vận động, phát triển không ngừng thông qua sự đấu tranh giữa các mặt đối lập.", "Liên quan: phép biện chứng duy vật, nguyên lý mối liên hệ phổ biến, quy luật mâu thuẫn.")
add("E08", "E", "kinhte", "Người bán sử dụng nhiều kênh như cửa hàng, website và mạng xã hội, đồng bộ hàng tồn kho và dữ liệu khách hàng để mang lại trải nghiệm mua sắm liền mạch.", "Liên quan: bán lẻ đa kênh/omnichannel, bán lẻ trực tuyến, quản trị kênh phân phối.")

# G. Tìm đúng tài liệu (10)
add("G01", "G", "dtvt", "lập trình bộ điều khiển logic khả trình bằng ngôn ngữ ladder", "Liên quan: tài liệu về PLC và lập trình ladder.", ["Kỹ thuật logic khả trình PLC"])
add("G02", "G", "dtvt", "nhận dạng và tổng hợp tiếng nói", "Liên quan: xử lý tiếng nói.", ["Bài giảng Xử lý tiếng nói"])
add("G03", "G", "attt", "giấu tin trong ảnh và thủy vân số", "Liên quan: kỹ thuật giấu tin, watermarking.", ["Bài giảng Các kỹ thuật giấu tin"])
add("G04", "G", "cntt", "lập trình shell và quản lý tiến trình trên Unix Linux", "Liên quan: hệ điều hành Unix/Linux.", ["Giáo trình Hệ điều hành Unix - Linux"])
add("G05", "G", "kinhte", "kiểm toán báo cáo tài chính và bằng chứng kiểm toán", "Liên quan: kiểm toán tài chính.", ["Bài giảng Kiểm toán tài chính", "Kiểm toán căn bản"])
add("G06", "G", "dtvt", "mạng cảm biến không dây và giao thức định tuyến tiết kiệm năng lượng", "Liên quan: mạng cảm biến.", ["Bài giảng Mạng cảm biến"])
add("G07", "G", "cntt", "cây hậu tố và mảng hậu tố trong xử lý xâu", "Liên quan: cấu trúc cây hậu tố.", ["Cây hậu tố và một số ứng dụng trong xử lý xâu"])
add("G08", "G", "phothong", "cậu bé Zezé và cây cam trong vườn nhà", "Liên quan: tiểu thuyết Cây cam ngọt của tôi.", ["Cây cam ngọt của tôi"])
add("G09", "G", "phothong", "thuốc trừ sâu DDT gây hại cho chim và môi trường", "Liên quan: sách Mùa xuân vắng lặng của Rachel Carson.", ["Mùa Xuân Vắng Lặng"])
add("G10", "G", "kinhte", "định giá trái phiếu và thẩm định dự án đầu tư bằng NPV, IRR", "Liên quan: lập và thẩm định dự án đầu tư.", ["Lập và thẩm định dự án đầu tư - tập 1"])

# F. Không có đáp án trong kho (8)
for i, q in enumerate(["Log4Shell", "cách làm bánh chưng ngày Tết", "luật việt vị trong bóng đá", "Terraform infrastructure as code",
                       "cách trồng hoa lan hồ điệp", "điều trị bệnh sốt xuất huyết", "cách thay dầu nhớt xe máy định kỳ", "kỹ thuật bơi ếch cho người mới"], 1):
    add(f"F{i:02d}", "F", "ngoai", q, "Kho không có tài liệu về chủ đề này: mọi kết quả đều không liên quan.")

assert len(T) == 70, len(T)
(ROOT / "topics.jsonl").write_text("\n".join(json.dumps(t, ensure_ascii=False) for t in T) + "\n", encoding="utf-8")

# ---------------------------------------------------------------- 30 truy vấn Boolean

B = []


def b(i, cat, query, intent, **kw):
    """Thêm một truy vấn Boolean; oracle: truy vấn dùng tính đáp án, link: chủ đề gốc để so xếp hạng."""
    B.append({"id": i, "category": cat, "query": query, "intent": intent, **kw})


b("H01", "AND", "kruskal AND prim", "Nhắc tới cả Kruskal và Prim.")
b("H02", "AND", "rsa AND \"chữ ký số\"", "Nhắc RSA và chữ ký số.")
b("H03", "OR", "dijkstra OR floyd", "Nhắc Dijkstra hoặc Floyd.")
b("H04", "OR", "\"lạm phát\" OR \"thất nghiệp\"", "Nhắc lạm phát hoặc thất nghiệp.")
b("H05", "NOT", "\"đồ thị\" AND dijkstra NOT floyd", "Đồ thị và Dijkstra, không nhắc Floyd.")
b("H06", "NOT", "marketing NOT \"mạng xã hội\"", "Marketing nhưng không nhắc mạng xã hội.")
b("H07", "Cụm từ", "\"cây nhị phân tìm kiếm\"", "Chứa đúng cụm \"cây nhị phân tìm kiếm\".")
b("H08", "Cụm từ", "\"chuỗi cung ứng\"", "Chứa đúng cụm \"chuỗi cung ứng\".")
b("H09", "Cụm từ", "\"tấn công từ chối dịch vụ\"", "Chứa đúng cụm 5 âm tiết.")
b("H10", "Lồng ngoặc", "(\"ngăn xếp\" OR \"hàng đợi\") AND \"đệ quy\"", "Ngăn xếp hoặc hàng đợi, kèm đệ quy.")
b("H11", "Lồng ngoặc + NOT", "java AND (tcp OR udp) NOT android", "Java và TCP/UDP, loại tài liệu nhắc Android.")
b("H12", "Lồng ngoặc", "\"lãi suất\" AND (\"lạm phát\" OR \"chiết khấu\")", "Lãi suất kèm lạm phát hoặc chiết khấu.")
b("H13", "AND 3 vế", "transistor AND \"khuếch đại\" AND \"điều chế\"", "Cả ba khái niệm.")
b("H14", "NOT + ngoặc", "\"khách hàng\" NOT (\"quảng cáo\" OR marketing)", "Khách hàng, không nhắc quảng cáo hay marketing.")
b("H15", "OR cụm từ tiếng Anh", "\"binary search\" OR \"linked list\"", "Một trong hai cụm tiếng Anh.")
b("H16", "Chuẩn hóa từ tiếng Anh", "algorithms AND firewall", "Dạng số nhiều/số ít tiếng Anh.")
b("H17", "Đồng nghĩa", "csdl AND sql", "Viết tắt csdl tương đương \"cơ sở dữ liệu\".")
b("H18", "Đồng nghĩa trong cụm từ", "\"giải thuật\" AND \"quy hoạch động\"", "Giải thuật ~ thuật toán.")
b("H19", "AND + NOT cụm từ", "\"tuyển dụng\" NOT \"nhân lực\"", "Tuyển dụng, không nhắc nhân lực.")
b("H20", "Biên: chỉ có NOT", "NOT \"đồ thị\"", "Chỉ có NOT: phần bù trên toàn phạm vi.")
b("H21", "Biên: toán tử chữ thường", "kruskal and prim", "Người dùng gõ and thường; ý định là AND.", oracle="kruskal AND prim")
b("H22", "Biên: AND ngầm định", "java socket", "Hai từ không toán tử: ý định là AND, hệ thống coi là truy vấn thường.", oracle="java AND socket")
b("H23", "Biên: từ ghép không ngoặc kép", "cây khung AND kruskal", "Từ ghép không đặt trong ngoặc kép.")
b("H24", "Biên: không có đáp án", "docker AND kubernetes", "Không tài liệu nào thỏa.")
b("H25", "Biên: gõ không dấu", "\"cay khung\" AND kruskal", "Gõ thiếu dấu; ý định là \"cây khung\".", oracle="\"cây khung\" AND kruskal")
b("R01", "Xếp hạng", "\"quy hoạch động\" AND (\"bảng phương án\" OR \"truy hồi\")", "Xếp hạng trong tập lọc, so với truy vấn tự do D01.", link="D01")
b("R02", "Xếp hạng", "rsa AND (\"khóa công khai\" OR \"khóa riêng\")", "So với B06.", link="B06")
b("R03", "Xếp hạng", "\"thương hiệu\" AND (\"tài sản\" OR \"giá trị\")", "So với D03.", link="D03")
b("R04", "Xếp hạng", "\"lập lịch\" AND (\"round robin\" OR fcfs OR sjf)", "So với B11.", link="B11")
b("R05", "Xếp hạng", "\"sắp xếp\" AND (quicksort OR \"sắp xếp nhanh\" OR \"sắp xếp trộn\")", "So với C01.", link="C01")
assert len(B) == 30, len(B)
(ROOT / "bool_topics.jsonl").write_text("\n".join(json.dumps(t, ensure_ascii=False) for t in B) + "\n", encoding="utf-8")
print(len(T), "chủ đề xếp hạng;", len(B), "truy vấn Boolean")
