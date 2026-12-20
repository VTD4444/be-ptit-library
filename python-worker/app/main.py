from collections import OrderedDict
import logging
import os
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import asynccontextmanager
from threading import Thread
from typing import Literal
from uuid import UUID

from fastapi import FastAPI
from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel

from app import config, copy_store, embedder, indexer, searcher, vector_store
from app.db import pool
from app.recommendation.ease_service import ease_holder
from app.recommendation.router import router as recommendation_router
from app.tfidf_index import holder

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s - %(message)s")
log = logging.getLogger("python-worker")

# Bóc tách + lập chỉ mục TF-IDF xử lý tuần tự từng job (rebuild dùng toàn bộ kho)
index_executor = ThreadPoolExecutor(max_workers=1, thread_name_prefix="indexer")

# Bo dem ngan han ket qua tim kiem theo phien ban chi muc de phuc vu nhanh truy van trung lap gio cao diem
_search_cache: OrderedDict[tuple, tuple[float, "SearchResponse"]] = OrderedDict()
_search_cache_lock = threading.Lock()


def _clear_search_cache() -> None:
    with _search_cache_lock:
        _search_cache.clear()


@asynccontextmanager
async def lifespan(_: FastAPI):
    pool.open(wait=True)
    try:
        ease_holder.load_if_exists()
    except Exception:  # noqa: BLE001
        log.exception("Khong nap duoc mo hinh EASE luc khoi dong")
    if os.getenv("SKIP_SEARCH_STARTUP", "").strip().lower() not in ("1", "true", "yes"):
        try:
            holder.load_or_build(indexer.active_search_config_id())
        except Exception:  # noqa: BLE001
            log.exception("Khong nap/lap duoc mo hinh TF-IDF luc khoi dong")
        # Nap model o luong rieng: lan dau phai tai ve mat vai phut, khong duoc chan TF-IDF
        Thread(target=embedder.preload, name="embedding-loader", daemon=True).start()
        # Kho vector trong RAM: lan dau tai ca kho tu DB (~1 phut), sau do chi tai phan chenh lech so voi file dem
        Thread(target=vector_store.load, name="vector-store-loader", daemon=True).start()
        # Bo cuc chunk cua moi ban so (nhe) giu san trong RAM de buoc gop chunk khong phai doc ca file vi tri
        Thread(target=copy_store.warm_layouts, name="copy-layout-loader", daemon=True).start()
    yield
    index_executor.shutdown(wait=False, cancel_futures=True)
    pool.close()


app = FastAPI(title="PTIT Library Python Worker", lifespan=lifespan)
app.include_router(recommendation_router)


class CamelModel(BaseModel):
    # Spring/Jackson gửi và nhận JSON dạng camelCase
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, from_attributes=True)


class PdfIndexRequest(CamelModel):
    digital_copy_id: UUID
    document_id: UUID
    file_path: str
    search_config_id: int | None = None
    background_job_id: int


class SearchRequest(CamelModel):
    # Câu hỏi / đoạn văn, hoặc truy vấn Boolean: AND, OR, NOT, "cụm từ", ( )
    query: str = Field(min_length=1, max_length=20000)
    limit: int = Field(default=10, ge=1, le=200)
    # true: mỗi tài liệu chỉ lấy đoạn khớp nhất (tìm kiếm chung); false: mọi đoạn khớp (vị trí trong 1 tài liệu)
    best_per_document: bool = True
    # Giới hạn trong các tài liệu này (bộ lọc ngôn ngữ/dạng tài liệu/ngành học đã tính ở Spring)
    document_ids: list[UUID] | None = None
    min_score: float = Field(default=0.0, ge=0.0, le=1.0)
    max_locations: int = Field(default=20, ge=0, le=200)
    # Bỏ trống thì dùng SEARCH_MODE của worker
    search_mode: Literal["tfidf", "vector", "hybrid"] | None = None


class LocationDto(CamelModel):
    page: int
    printed_page_label: str | None
    paragraph: int
    sentence: int
    word_start: int
    word_end: int
    text: str
    rects: list[list[float]]
    page_width: float
    page_height: float


class PassageDto(CamelModel):
    document_id: str
    digital_copy_id: str
    chunk_ids: list[str]
    score: float
    word_start: int | None
    word_end: int | None
    page_start: int | None
    page_end: int | None
    chapter: str | None
    section: str | None
    snippet: str
    locations: list[LocationDto]
    highlight_terms: list[str]


class SearchResponse(CamelModel):
    boolean_query: bool
    # Chế độ thực sự đã dùng: có thể khác yêu cầu (Boolean, hoặc vector lỗi thì hybrid chỉ còn TF-IDF)
    search_mode: str
    passages: list[PassageDto]
    indexed_chunks: int


@app.get("/health")
def health():
    index = holder.current
    return {"status": "ok", "indexedChunks": index.size, "features": len(index.vocabulary), "builtAt": index.built_at}


@app.post("/api/extract-index", status_code=202)
def extract_index(req: PdfIndexRequest):
    """Nhận job bóc tách + lập chỉ mục một bản số; chạy nền, kết quả ghi vào background_jobs."""
    index_executor.submit(indexer.run_indexing, indexer.IndexRequest(
        background_job_id=req.background_job_id,
        digital_copy_id=req.digital_copy_id,
        document_id=req.document_id,
        file_path=req.file_path,
        search_config_id=req.search_config_id,
    ))
    return {"accepted": True, "jobId": req.background_job_id}


@app.post("/api/search", response_model_by_alias=True)
def search(req: SearchRequest) -> SearchResponse:
    index = holder.current
    doc_ids_tuple = tuple(sorted(str(d) for d in req.document_ids)) if req.document_ids is not None else None
    cache_enabled = config.SEARCH_RESULT_CACHE_SIZE > 0 and config.SEARCH_RESULT_CACHE_TTL_SECONDS > 0
    cache_key = (
        index.built_at,
        vector_store.size(),
        embedder.is_ready(),
        req.query.strip(),
        req.limit,
        req.best_per_document,
        doc_ids_tuple,
        req.min_score,
        req.max_locations,
        req.search_mode,
    )
    now = time.monotonic()
    if cache_enabled:
        with _search_cache_lock:
            entry = _search_cache.get(cache_key)
            if entry is not None:
                expires_at, cached_response = entry
                if now < expires_at:
                    _search_cache.move_to_end(cache_key)
                    return cached_response
                del _search_cache[cache_key]

    passages, parsed, mode = searcher.search(
        index,
        req.query,
        limit=req.limit,
        best_per_document=req.best_per_document,
        document_ids=set(doc_ids_tuple) if doc_ids_tuple is not None else None,
        min_score=req.min_score,
        max_locations=req.max_locations,
        mode=req.search_mode,
    )
    response = SearchResponse(
        boolean_query=parsed.tree is not None,
        search_mode=mode.upper(),
        passages=[PassageDto.model_validate(p) for p in passages],
        indexed_chunks=index.size,
    )
    if cache_enabled:
        with _search_cache_lock:
            _search_cache[cache_key] = (time.monotonic() + config.SEARCH_RESULT_CACHE_TTL_SECONDS, response)
            _search_cache.move_to_end(cache_key)
            while len(_search_cache) > config.SEARCH_RESULT_CACHE_SIZE:
                _search_cache.popitem(last=False)
    return response


@app.post("/api/index/rebuild", status_code=202)
def rebuild_index():
    """Lập chỉ mục lại thủ công (vd: sau khi xoá tài liệu, sửa từ điển đồng nghĩa, đổi cấu hình tìm kiếm)."""
    def run():
        try:
            holder.rebuild(indexer.active_search_config_id())
        except Exception:  # noqa: BLE001
            log.exception("Lap chi muc TF-IDF thu cong that bai")
        try:
            vector_store.sync()
        except Exception:  # noqa: BLE001
            log.exception("Dong bo kho vector trong RAM that bai")
        _clear_search_cache()

    index_executor.submit(run)
    return {"accepted": True}


@app.get("/api/embeddings/status")
def embeddings_status():
    return embedder.status()


@app.post("/api/embeddings/backfill", status_code=202)
def backfill_embeddings(force: bool = False):
    """Sinh embedding cho chunk đã có mà không phải upload lại PDF. force=true: sinh lại hết (sau khi đổi model)."""
    def run():
        try:
            embedder.embed_pending(force=force)
        except Exception:  # noqa: BLE001
            log.exception("Sinh embedding that bai")

    index_executor.submit(run)
    return {"accepted": True, "force": force}
