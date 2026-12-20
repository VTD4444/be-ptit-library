"""
Kho embedding trong RAM cho tìm kiếm vector (chế độ vector / hybrid).

Vì sao không dùng ORDER BY embedding <=> q trên DB: bảng search_document_chunks không có chỉ mục vector. Chỉ mục HNSW
cho ~51k chunk x 768 chiều tốn ~150-200 MB, vượt gói free 500 MB của Supabase (DB đã ~413 MB), nên mỗi lần tìm
Postgres phải quét cả bảng: 30-35 s, quá thời gian chờ 30 s của frontend. Worker giữ toàn bộ vector (đã chuẩn hoá L2)
trong RAM và tính cosine bằng một phép nhân ma trận (vài chục ms).

Nguồn sự thật vẫn là cột embedding trên DB. Bản sao trong RAM được lưu đệm ra DATA_DIR/vectors để khởi động lại
không phải tải lại cả kho (~50 s), chỉ tải phần chênh lệch:
  - khởi động:             nạp file đệm rồi sync() với DB
  - sinh embedding mới:    embedder.embed_pending gọi put() với vector vừa tính
  - /api/index/rebuild:    sync() (vd sau khi xoá tài liệu, nạp lô bằng batch.import_results)

LƯU Ý (xem README mục "Tìm kiếm vector trong RAM"):
  - RAM tăng tuyến tính theo số chunk: N x 768 x 4 byte (51k chunk ~ 157 MB). Tới ~500k chunk nên chuyển sang
    chỉ mục ANN (HNSW trên DB khi có dung lượng, hoặc faiss/hnswlib trong worker).
  - Chỉ một tiến trình worker: chạy nhiều worker thì mỗi tiến trình giữ một bản sao.
  - Ghi embedding vào DB bằng công cụ ngoài worker thì phải gọi /api/index/rebuild để RAM cập nhật.
"""
import logging
import threading
import time
from pathlib import Path

import numpy as np

from app import config
from app.db import pool

log = logging.getLogger(__name__)

CACHE_FILE = "embeddings.npz"
FETCH_BATCH = 2000

# Chunk đang tìm được: bản số hiện hành của tài liệu chưa xoá
_CURRENT_SQL = """SELECT c.id::text, c.digital_copy_id::text
                  FROM public.search_document_chunks c
                  JOIN public.digital_copies dc ON dc.id = c.digital_copy_id AND dc.is_current = true
                  JOIN public.documents d ON d.id = c.document_id AND d.deleted_at IS NULL
                  WHERE c.embedding IS NOT NULL"""


class VectorStoreNotReady(RuntimeError):
    """Chưa nạp xong kho vector (lần đầu tải từ DB mất ~1 phút): hybrid tạm dùng TF-IDF."""


class _Store:
    """Bất biến: cập nhật bằng cách tạo đối tượng mới rồi đổi tham chiếu, nên luồng tìm kiếm không cần khoá."""

    def __init__(self, ids: list[str], copies: list[str], matrix: np.ndarray):
        self.ids = ids  # hàng -> chunk_id
        self.copies = copies  # hàng -> copy_id
        self.matrix = matrix  # hàng -> vector đã chuẩn hoá L2
        self.row_of = {chunk_id: row for row, chunk_id in enumerate(ids)}
        # Mã số nguyên cho từng bản số, để lọc theo bản số bằng np.isin cho nhanh
        names = sorted(set(copies))
        self.copy_code = {name: code for code, name in enumerate(names)}
        self.copy_codes = np.fromiter((self.copy_code[c] for c in copies), dtype=np.int32, count=len(copies))

    @classmethod
    def empty(cls) -> "_Store":
        return cls([], [], np.zeros((0, config.EMBEDDING_DIMENSIONS), dtype=np.float32))

    def __len__(self) -> int:
        return len(self.ids)


_store: _Store | None = None  # None = chưa nạp xong
_lock = threading.Lock()


# ---------------------------------------------------------------- File đệm

def _cache_path() -> Path:
    return config.DATA_DIR / "vectors" / CACHE_FILE


def _load_cache() -> _Store:
    path = _cache_path()
    if not path.exists():
        return _Store.empty()
    try:
        with np.load(path, allow_pickle=False) as data:
            same_model = str(data["model"]) == config.EMBEDDING_MODEL
            same_dimensions = data["matrix"].shape[1] == config.EMBEDDING_DIMENSIONS
            if not same_model or not same_dimensions:
                log.info("File dem vector thuoc model khac, bo qua")
                return _Store.empty()
            return _Store(data["ids"].tolist(), data["copies"].tolist(), data["matrix"].astype(np.float32))
    except Exception:  # noqa: BLE001 - file đệm hỏng thì tải lại từ DB
        log.exception("Khong doc duoc file dem vector %s, tai lai tu DB", path)
        return _Store.empty()


def _save_cache(store: _Store) -> None:
    path = _cache_path()
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.stem + ".tmp.npz")
    # float16 trên đĩa cho nhẹ (~1/2); sai số ~1e-3 không đổi thứ hạng đáng kể
    np.savez(tmp, ids=np.array(store.ids), copies=np.array(store.copies),
             matrix=store.matrix.astype(np.float16), model=np.array(config.EMBEDDING_MODEL))
    tmp.replace(path)


# ---------------------------------------------------------------- Đồng bộ với DB

def _decode(raw: bytes) -> np.ndarray:
    # Định dạng nhị phân của pgvector (vector_send): int16 số chiều, int16 dự phòng, rồi float32 big-endian
    return np.frombuffer(raw, dtype=">f4", offset=4).astype(np.float32)


def _fetch(chunk_ids: list[str]) -> dict[str, np.ndarray]:
    """Tải vector của các chunk từ DB, theo từng lô FETCH_BATCH."""
    vectors: dict[str, np.ndarray] = {}
    for start in range(0, len(chunk_ids), FETCH_BATCH):
        batch = chunk_ids[start:start + FETCH_BATCH]
        with pool.connection() as conn:
            rows = conn.execute("""SELECT c.id::text, vector_send(c.embedding)
                                   FROM public.search_document_chunks c WHERE c.id = ANY(%s::uuid[])""",
                                (batch,)).fetchall()
        vectors.update((chunk_id, _decode(raw)) for chunk_id, raw in rows)
        if len(chunk_ids) > FETCH_BATCH:
            log.info("Tai vector %d/%d", min(start + FETCH_BATCH, len(chunk_ids)), len(chunk_ids))
    return vectors


def sync() -> None:
    """Đồng bộ với DB: bỏ chunk không còn tìm được, tải vector của chunk mới. Vector đã có thì giữ nguyên."""
    global _store
    with _lock:
        started = time.perf_counter()
        current = _store if _store is not None else _load_cache()
        with pool.connection() as conn:
            wanted = conn.execute(_CURRENT_SQL).fetchall()
        missing = [chunk_id for chunk_id, _ in wanted if chunk_id not in current.row_of]
        fetched = _fetch(missing) if missing else {}

        # Danh sách chunk mới; old_rows[i] = hàng cũ của chunk i, -1 nếu là chunk vừa tải
        ids, copies, rows, new_vectors = [], [], [], []
        for chunk_id, copy_id in wanted:
            row = current.row_of.get(chunk_id)
            if row is None and chunk_id not in fetched:
                continue  # embedding vừa bị xoá giữa hai câu truy vấn
            ids.append(chunk_id)
            copies.append(copy_id)
            rows.append(row if row is not None else -1)
            if row is None:
                new_vectors.append(fetched[chunk_id])

        matrix = np.empty((len(ids), config.EMBEDDING_DIMENSIONS), dtype=np.float32)
        old_rows = np.array(rows, dtype=np.int64)
        kept = old_rows >= 0
        if kept.any():
            matrix[kept] = current.matrix[old_rows[kept]]
        if new_vectors:
            matrix[~kept] = np.vstack(new_vectors)

        store = _Store(ids, copies, matrix)
        changed = len(store) != len(current) or bool(missing) or store.ids != current.ids
        _store = store
        if changed:
            _save_cache(store)
        log.info("Kho vector trong RAM: %d chunk (%d tai moi, %d bo) trong %.1fs, %.0f MB", len(store),
                 len(fetched), len(current) - int(kept.sum()), time.perf_counter() - started, matrix.nbytes / 2**20)


def load() -> None:
    """Gọi lúc khởi động ở luồng riêng; lỗi thì hybrid tạm dùng TF-IDF cho tới lần sync sau."""
    try:
        sync()
    except Exception:  # noqa: BLE001
        log.exception("Khong nap duoc kho vector, tim kiem vector tam thoi khong dung duoc")


def put(items: list[tuple[str, str, np.ndarray]]) -> None:
    """Cập nhật vector vừa sinh (chunk_id, copy_id, vector đã chuẩn hoá) mà không tải lại từ DB."""
    global _store
    if not items:
        return
    with _lock:
        if _store is None:
            return  # chưa nạp xong: lần sync đầu sẽ tải cả các vector này từ DB

        ids, copies = list(_store.ids), list(_store.copies)
        matrix = _store.matrix.copy()
        appended = []
        for chunk_id, copy_id, vector in items:
            row = _store.row_of.get(chunk_id)
            if row is None:
                # Chunk mới: thêm vào cuối
                ids.append(chunk_id)
                copies.append(copy_id)
                appended.append(np.asarray(vector, dtype=np.float32))
            else:
                # Chunk đã có: ghi đè vector
                matrix[row] = vector
        if appended:
            matrix = np.vstack([matrix, np.vstack(appended)])

        _store = _Store(ids, copies, matrix)
        _save_cache(_store)


# ---------------------------------------------------------------- Tìm kiếm

def is_ready() -> bool:
    return _store is not None


def size() -> int:
    return len(_store) if _store is not None else 0


def search(query_vector: np.ndarray, top_k: int, copy_ids: list[str] | None = None) -> list[tuple[str, float]]:
    """Trả về (chunk_id, cosine) giảm dần. copy_ids: chỉ tìm trong các bản số này."""
    store = _store
    if store is None:
        raise VectorStoreNotReady("Kho vector chua nap xong")
    if not len(store):
        return []

    scores = store.matrix @ np.asarray(query_vector, dtype=np.float32)
    if copy_ids is not None:
        codes = [store.copy_code[c] for c in copy_ids if c in store.copy_code]
        if not codes:
            return []
        # Chunk ngoài các bản số được chọn nhận -inf để không lọt vào top-k
        scores = np.where(np.isin(store.copy_codes, codes), scores, -np.inf)

    k = min(top_k, len(scores))
    top = np.argpartition(-scores, k - 1)[:k]
    top = top[np.argsort(-scores[top])]
    return [(store.ids[row], float(scores[row])) for row in top if np.isfinite(scores[row])]
