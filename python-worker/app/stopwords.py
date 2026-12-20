"""
Từ dừng (XLVB mục 1.3 bước 5): từ xuất hiện ở hầu hết văn bản nhưng không mang ý nghĩa phân biệt.

Kho chủ yếu là tiếng Việt, đã tách từ bằng pyvi nên từ ghép viết dạng "tuy_nhiên".
max_df (mục 1.4) sẽ tiếp tục cắt bỏ các từ quá phổ biến mà danh sách này bỏ sót.
"""

VIETNAMESE = {
    # Từ đơn: chỉ hư từ ngữ pháp. Không đưa âm tiết hay đứng đầu từ ghép ("chỉ" trong "chỉ mục", "từ" trong
    # "từ điển", "không" trong "không gian", "điều" trong "điều khiển"...) vì pyvi không phải lúc nào cũng gộp
    # được từ ghép, bỏ đi sẽ làm vỡ từ. Từ phổ biến còn lại để max_df cắt.
    "và", "là", "của", "có", "các", "những", "được", "với", "một", "này", "đó", "kia", "ấy", "thì", "mà",
    "bị", "do", "vì", "nên", "nếu", "rằng", "nhưng", "cũng", "hoặc", "hay", "nào", "gì", "ở", "khi", "đã",
    "đang", "sẽ", "rất", "đều", "vẫn", "chưa", "rồi", "nó", "họ", "tuy", "dù", "cho", "để", "trong", "như",
    "à", "ạ", "ừ", "nhé", "thôi", "chứ",
    # Từ ghép (dạng đã tách từ)
    "tuy_nhiên", "bởi_vì", "vì_vậy", "vì_thế", "do_đó", "do_vậy", "cho_nên", "nhưng_mà", "trong_khi",
    "mặc_dù", "ngoài_ra", "chúng_ta", "chúng_tôi", "các_bạn", "như_vậy", "như_thế", "tất_cả", "một_số",
    "điều_này", "việc_này", "có_thể", "theo_đó", "sau_đó", "trước_đó", "khi_đó", "lúc_đó", "bên_cạnh",
    "đối_với", "thông_qua", "trong_đó", "từ_đó", "nghĩa_là", "tức_là", "ví_dụ", "chẳng_hạn", "hơn_nữa",
    "cũng_như", "nhằm", "để_mà", "sao_cho", "thực_sự", "hầu_hết", "đặc_biệt", "những_gì", "bao_gồm",
}

# Từ tiếng Anh xen lẫn trong tài liệu chuyên ngành
ENGLISH = {
    "a", "an", "the", "and", "or", "but", "if", "then", "else", "of", "to", "in", "on", "at", "by", "for",
    "with", "about", "into", "through", "from", "up", "down", "out", "over", "under", "again", "here",
    "there", "when", "where", "why", "how", "all", "any", "both", "each", "more", "most", "other", "some",
    "such", "no", "not", "only", "so", "than", "too", "very", "can", "will", "just", "should", "is", "are",
    "was", "were", "be", "been", "have", "has", "had", "do", "does", "did", "i", "we", "you", "he", "she",
    "it", "its", "they", "this", "that", "these", "those", "as", "also", "may", "must",
}

STOPWORDS = frozenset(VIETNAMESE | ENGLISH)
