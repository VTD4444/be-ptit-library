import os
from pathlib import Path

from dotenv import load_dotenv

load_dotenv(Path(__file__).resolve().parent.parent / ".env")
load_dotenv()

# ---------------------------------------------------------------- Kết nối, thư mục

DATABASE_URL = os.getenv("DATABASE_URL", "postgresql://unused")

# Thư mục gốc chứa PDF; worker từ chối đọc tệp nằm ngoài thư mục này
_upload_root = os.getenv("UPLOAD_ROOT")
UPLOAD_ROOT = Path(_upload_root).resolve() if _upload_root else None

# Thư mục dữ liệu của worker:
#   tfidf/   - mô hình TF-IDF + inverted file mức tài liệu
#   copies/  - dòng từ và positional index của từng bản số
DATA_DIR = Path(os.getenv("DATA_DIR", "./data")).resolve()
MODEL_DIR = DATA_DIR / "tfidf"
COPIES_DIR = DATA_DIR / "copies"
# Số bản số giữ trong bộ đệm RAM (copy_store). 64 bản có thể chiếm 2-7 GB.
COPY_CACHE_SIZE = int(os.getenv("COPY_CACHE_SIZE", "64"))
EASE_DIR = DATA_DIR / "ease"

EASE_MODEL_VERSION = os.getenv("EASE_MODEL_VERSION", "ease-v1")
EASE_LAMBDA = float(os.getenv("EASE_LAMBDA", "500.0"))
EASE_CACHE_TOP_K = int(os.getenv("EASE_CACHE_TOP_K", "20"))
EASE_CACHE_TTL_HOURS = int(os.getenv("EASE_CACHE_TTL_HOURS", "24"))

# ---------------------------------------------------------------- Tiền xử lý, chia chunk, TF-IDF

SYNONYMS_FILE = Path(os.getenv("SYNONYMS_FILE", Path(__file__).with_name("synonyms.txt"))).resolve()

# Chia tài liệu dài thành các phần, mỗi phần là một văn bản (XLVB mục 1.2). Đơn vị: số từ gốc.
DEFAULT_CHUNK_SIZE = int(os.getenv("DEFAULT_CHUNK_SIZE", "200"))
DEFAULT_OVERLAP = int(os.getenv("DEFAULT_OVERLAP", "40"))

# Cắt tỉa từ điển (XLVB mục 1.4)
TFIDF_MIN_DF = int(os.getenv("TFIDF_MIN_DF", "3"))
TFIDF_MAX_DF = float(os.getenv("TFIDF_MAX_DF", "0.5"))
TFIDF_MAX_FEATURES = int(os.getenv("TFIDF_MAX_FEATURES", "300000"))

# ---------------------------------------------------------------- Tìm kiếm

# Số chunk ứng viên lấy theo cosine trước khi gộp các chunk gối nhau thành đoạn
SEARCH_CANDIDATE_CHUNKS = int(os.getenv("SEARCH_CANDIDATE_CHUNKS", "300"))
# Độ dài trích đoạn (số từ gốc) quanh vùng khớp
SNIPPET_WORDS = int(os.getenv("SNIPPET_WORDS", "50"))

# Chế độ tìm kiếm mặc định: tfidf | vector | hybrid (mỗi request có thể chọn riêng qua searchMode)
SEARCH_MODES = ("tfidf", "vector", "hybrid")
SEARCH_MODE = os.getenv("SEARCH_MODE", "tfidf").strip().lower()
if SEARCH_MODE not in SEARCH_MODES:
    raise ValueError(f"SEARCH_MODE phai la mot trong {SEARCH_MODES}, nhan duoc: {SEARCH_MODE!r}")

# Embedding: đổi model khác số chiều thì phải đổi kiểu cột vector(N) và sinh lại toàn bộ embedding
EMBEDDING_MODEL = os.getenv("EMBEDDING_MODEL", "intfloat/multilingual-e5-base")
EMBEDDING_DIMENSIONS = int(os.getenv("EMBEDDING_DIMENSIONS", "768"))
EMBEDDING_BATCH_SIZE = int(os.getenv("EMBEDDING_BATCH_SIZE", "16"))
# Họ E5 yêu cầu tiền tố phân biệt truy vấn và văn bản; model khác thì để trống
EMBEDDING_QUERY_PREFIX = os.getenv("EMBEDDING_QUERY_PREFIX", "query: ")
EMBEDDING_PASSAGE_PREFIX = os.getenv("EMBEDDING_PASSAGE_PREFIX", "passage: ")

# Số chunk lấy từ mỗi luồng trước khi gộp RRF, và ngưỡng cosine của luồng vector (giá trị tạm, chưa qua đánh giá)
HYBRID_CANDIDATE_CHUNKS = int(os.getenv("HYBRID_CANDIDATE_CHUNKS", "100"))
VECTOR_MIN_SCORE = float(os.getenv("VECTOR_MIN_SCORE", "0.0"))
RRF_K = int(os.getenv("RRF_K", "60"))

# Trang có ít nhất MIN_CHARS_PER_PAGE ký tự mới tính là có chữ; tỷ lệ trang có chữ thấp hơn
# LOW_QUALITY_THRESHOLD thì bản số bị đánh dấu LOW_QUALITY (thường là PDF scan)
MIN_CHARS_PER_PAGE = int(os.getenv("MIN_CHARS_PER_PAGE", "50"))
LOW_QUALITY_THRESHOLD = float(os.getenv("LOW_QUALITY_THRESHOLD", "0.5"))

# Cau hinh toi uu chiu tai cuc bo (pool DB & bo dem truy van tren RAM)
DB_POOL_MIN_SIZE = int(os.getenv("DB_POOL_MIN_SIZE", "2"))
DB_POOL_MAX_SIZE = int(os.getenv("DB_POOL_MAX_SIZE", "10"))
QUERY_EMBED_CACHE_SIZE = int(os.getenv("QUERY_EMBED_CACHE_SIZE", "1024"))
SEARCH_RESULT_CACHE_SIZE = int(os.getenv("SEARCH_RESULT_CACHE_SIZE", "256"))
SEARCH_RESULT_CACHE_TTL_SECONDS = float(os.getenv("SEARCH_RESULT_CACHE_TTL_SECONDS", "15"))
