"""
Sinh embedding cho chunk (lưu cột embedding trên DB) và tìm chunk gần nghĩa trong kho vector ở RAM (app.vector_store).

Model chỉ nạp một lần; thư viện nặng (sentence_transformers) được import khi cần, để chạy TF-IDF không phụ thuộc
PyTorch.
"""
from collections import OrderedDict
import logging
import threading
import time
from uuid import UUID

import numpy as np
import psycopg

from app import config, vector_store
from app.db import pool

log = logging.getLogger(__name__)

# Ghi DB lỗi mạng thì thử lại tối đa WRITE_ATTEMPTS lần, chờ WRITE_RETRY_SECONDS x số lần thử
WRITE_ATTEMPTS = 4
WRITE_RETRY_SECONDS = 5
# Cứ mỗi PROGRESS_LOG_BATCHES lô thì ghi log tiến độ một lần
PROGRESS_LOG_BATCHES = 5

_model = None
_load_lock = threading.Lock()
_query_cache: OrderedDict[str, np.ndarray] = OrderedDict()
_query_cache_lock = threading.Lock()


class EmbedderNotReady(RuntimeError):
    """Model chưa nạp xong: tìm kiếm không được chờ vì Spring sẽ hết thời gian trước."""


def is_ready() -> bool:
    return _model is not None


def load_model():
    """Nạp model (một lần, an toàn đa luồng) và kiểm tra số chiều khớp cấu hình."""
    global _model
    with _load_lock:
        if _model is None:
            from sentence_transformers import SentenceTransformer

            model = SentenceTransformer(config.EMBEDDING_MODEL, device="cpu")
            dimensions = model.get_sentence_embedding_dimension()
            if dimensions != config.EMBEDDING_DIMENSIONS:
                raise ValueError(f"Model {config.EMBEDDING_MODEL} co {dimensions} chieu, "
                                 f"cau hinh EMBEDDING_DIMENSIONS={config.EMBEDDING_DIMENSIONS}")
            _model = model
            log.info("Da nap model embedding %s (%d chieu)", config.EMBEDDING_MODEL, dimensions)
    return _model


def preload() -> None:
    try:
        load_model()
    except Exception:  # noqa: BLE001 - TF-IDF vẫn phải chạy được khi không nạp được model
        log.exception("Khong nap duoc model embedding, tim kiem vector tam thoi khong dung duoc")


def to_pgvector(vector) -> str:
    """Vector -> chuỗi dạng '[0.123456,...]' mà Postgres ép được sang kiểu vector."""
    return "[" + ",".join(f"{float(x):.6f}" for x in vector) + "]"


def _encode(model, texts: list[str], prefix: str) -> np.ndarray:
    # Chuẩn hoá L2 để tích vô hướng chính là cosine
    return model.encode([prefix + t for t in texts], batch_size=config.EMBEDDING_BATCH_SIZE,
                        normalize_embeddings=True, show_progress_bar=False)


def _write_batch(params: list[tuple[str, object]]) -> None:
    # Mạng chập chờn không được làm mất cả lượt: thử lại lô này trước khi báo lỗi
    for attempt in range(1, WRITE_ATTEMPTS + 1):
        try:
            with pool.connection() as conn, conn.transaction(), conn.cursor() as cur:
                cur.executemany("UPDATE public.search_document_chunks SET embedding = %s::vector WHERE id = %s", params)
            return
        except psycopg.OperationalError as ex:
            if attempt == WRITE_ATTEMPTS:
                raise
            log.warning("Ghi embedding loi lan %d/%d, thu lai: %s", attempt, WRITE_ATTEMPTS, ex)
            time.sleep(WRITE_RETRY_SECONDS * attempt)


def _pending_chunks(digital_copy_id: UUID | None, force: bool) -> list[tuple]:
    """(chunk_id, chunk_text, copy_id) cần sinh embedding, theo thứ tự bản số và chunk."""
    conditions = ["c.chunk_text IS NOT NULL"]
    params: list = []
    if digital_copy_id is not None:
        conditions.append("c.digital_copy_id = %s")
        params.append(digital_copy_id)
    if not force:
        conditions.append("c.embedding IS NULL")
    with pool.connection() as conn:
        rows = conn.execute(
            f"""SELECT c.id, c.chunk_text, c.digital_copy_id
                FROM public.search_document_chunks c
                JOIN public.digital_copies dc ON dc.id = c.digital_copy_id AND dc.is_current = true
                WHERE {' AND '.join(conditions)}
                ORDER BY c.digital_copy_id, c.chunk_index""",
            params,
        ).fetchall()
    return rows


def embed_pending(digital_copy_id: UUID | None = None, force: bool = False) -> int:
    """Sinh embedding cho chunk còn thiếu (force: sinh lại hết, dùng khi đổi model). Trả về số chunk đã ghi."""
    rows = _pending_chunks(digital_copy_id, force)
    if not rows:
        return 0

    model = load_model()
    written = 0
    encode_seconds = write_seconds = 0.0
    saved: list[tuple[str, str, np.ndarray]] = []
    try:
        # Ghi từng lô với kết nối riêng: không giữ kết nối khi đang tính, và kết nối đứt chỉ mất một lô
        for batch_no, start in enumerate(range(0, len(rows), config.EMBEDDING_BATCH_SIZE), start=1):
            batch = rows[start:start + config.EMBEDDING_BATCH_SIZE]

            started = time.perf_counter()
            texts = [text for _, text, _ in batch]
            vectors = _encode(model, texts, config.EMBEDDING_PASSAGE_PREFIX)
            encoded = time.perf_counter()

            _write_batch([(to_pgvector(vector), chunk_id) for (chunk_id, _, _), vector in zip(batch, vectors)])
            saved.extend((str(chunk_id), str(copy_id), vector)
                         for (chunk_id, _, copy_id), vector in zip(batch, vectors))

            encode_seconds += encoded - started
            write_seconds += time.perf_counter() - encoded
            written += len(batch)
            if batch_no % PROGRESS_LOG_BATCHES == 0:
                log.info("Embedding %d/%d chunk (tinh %.0fs, ghi DB %.0fs)", written, len(rows), encode_seconds, write_seconds)
    finally:
        # Lô đã ghi DB thì đưa vào RAM ngay cả khi lô sau lỗi, để tìm kiếm vector khớp với DB
        vector_store.put(saved)
    log.info("Da sinh embedding cho %d chunk (tinh %.0fs, ghi DB %.0fs)", written, encode_seconds, write_seconds)
    return written


def encode_query(text: str) -> np.ndarray:
    """Ma hoa truy van sang vector 768 chieu co bo dem LRU tren RAM de bo qua suy luan CPU khi trung tu khoa."""
    if _model is None:
        raise EmbedderNotReady(f"Model {config.EMBEDDING_MODEL} chua nap xong")
    key = " ".join(text.strip().lower().split())
    max_size = max(0, config.QUERY_EMBED_CACHE_SIZE)
    if max_size > 0:
        with _query_cache_lock:
            cached = _query_cache.get(key)
            if cached is not None:
                _query_cache.move_to_end(key)
                return cached
    query_vector = _encode(_model, [text], config.EMBEDDING_QUERY_PREFIX)[0]
    if max_size > 0:
        with _query_cache_lock:
            _query_cache[key] = query_vector
            _query_cache.move_to_end(key)
            while len(_query_cache) > max_size:
                _query_cache.popitem(last=False)
    return query_vector


def clear_query_cache() -> None:
    with _query_cache_lock:
        _query_cache.clear()


def search(text: str, top_k: int, copy_ids: list[str] | None = None) -> list[tuple[str, float]]:
    """Trả về (chunk_id, cosine) giảm dần. copy_ids: chỉ tìm trong các bản số này."""
    if _model is None:
        raise EmbedderNotReady(f"Model {config.EMBEDDING_MODEL} chua nap xong")
    # DB không có chỉ mục vector (không đủ dung lượng) nên tìm trong RAM, xem app.vector_store
    query_vector = encode_query(text)
    try:
        return vector_store.search(query_vector, top_k, copy_ids)
    except vector_store.VectorStoreNotReady as ex:
        raise EmbedderNotReady(str(ex)) from ex


def status() -> dict:
    """Tiến độ sinh embedding (trên DB) và tình trạng model, kho vector trong RAM."""
    with pool.connection() as conn:
        total, embedded = conn.execute(
            """SELECT count(*), count(c.embedding)
               FROM public.search_document_chunks c
               JOIN public.digital_copies dc ON dc.id = c.digital_copy_id AND dc.is_current = true"""
        ).fetchone()
    return {"model": config.EMBEDDING_MODEL, "dimensions": config.EMBEDDING_DIMENSIONS, "modelLoaded": is_ready(),
            "totalChunks": total, "embeddedChunks": embedded,
            "inMemoryReady": vector_store.is_ready(), "inMemoryChunks": vector_store.size()}
