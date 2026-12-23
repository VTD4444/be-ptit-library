"""
Mô hình TF-IDF + độ tương đồng cosine (XLVB mục 1.5 - 1.9) và inverted file mức tài liệu (Lecture 8).

Mỗi chunk trong search_document_chunks là một "văn bản" d_j. Thư mục MODEL_DIR lưu:
  vocabulary.json  - từ điển V (đặc trưng -> chỉ số cột)
  idf.npy          - vector IDF, dùng lại cho truy vấn
  matrix.npz       - ma trận đặc trưng X (N x V) đã chuẩn hoá L2, lưu dạng ma trận thưa
  documents.json   - danh sách văn bản: hàng -> chunk_id, bản số (copy) chứa chunk
  inverted.json    - inverted file: term -> danh sách bản số chứa term (dùng cho lọc Boolean)
Vị trí chi tiết của term (đoạn, câu, từ) nằm ở copy_store (positional index theo từng bản số).
"""
import json
import logging
import math
import shutil
import threading
import time
from collections import Counter, defaultdict
from datetime import datetime, timezone

import numpy as np
from scipy import sparse
from sklearn.feature_extraction.text import TfidfVectorizer

from app import config, copy_store
from app.db import pool
from app.synonyms import canonical_terms
from app.text_preprocess import analyze, ngrams, preprocess

log = logging.getLogger(__name__)

# Đổi tên thư mục trên Windows có thể bị khoá tạm thời (antivirus, indexer): số lần thử lại
SAVE_RENAME_ATTEMPTS = 10


class TfidfIndex:
    def __init__(self, vocabulary: dict[str, int], idf: np.ndarray, matrix: sparse.csr_matrix,
                 chunk_ids: list[str], chunk_copy: list[int], copies: list[dict],
                 inverted: dict[str, list[int]], built_at: str):
        self.vocabulary = vocabulary
        self.idf = idf
        self.matrix = matrix
        self.chunk_ids = chunk_ids  # hàng -> chunk_id
        self.chunk_rows = {chunk_id: row for row, chunk_id in enumerate(chunk_ids)}
        self.chunk_copy = np.array(chunk_copy, dtype=np.int64)  # hàng -> chỉ số bản số
        self.copies = copies  # [{"copyId", "documentId"}]
        self.inverted = inverted
        self.built_at = built_at

        self.copy_index = {copy["copyId"]: i for i, copy in enumerate(copies)}
        self.document_copies: dict[str, list[int]] = defaultdict(list)
        for i, copy in enumerate(copies):
            self.document_copies[copy["documentId"]].append(i)

    @property
    def size(self) -> int:
        return len(self.chunk_ids)

    def postings(self, term: str) -> set[int]:
        """Các bản số chứa term (inverted file)."""
        return set(self.inverted.get(term, ()))

    def copies_of_documents(self, document_ids: set[str]) -> set[int]:
        return {i for document_id in document_ids for i in self.document_copies.get(document_id, ())}

    def vectorize_query(self, text: str) -> sparse.csr_matrix:
        """
        XLVB mục 1.9 bước 2: đếm từ có trong V (bỏ qua từ ngoài từ điển) -> sublinear TF -> nhân IDF
        -> chuẩn hoá L2.
        """
        counts = Counter(feature for feature in analyze(text) if feature in self.vocabulary)
        cols = np.array([self.vocabulary[feature] for feature in counts], dtype=np.int64)
        tf = np.array([1 + math.log(count) for count in counts.values()], dtype=np.float64)
        values = tf * self.idf[cols]

        norm = np.linalg.norm(values)
        if norm > 0:
            values /= norm
        rows = np.zeros(len(cols), dtype=np.int64)
        return sparse.csr_matrix((values, (rows, cols)), shape=(1, len(self.vocabulary)))

    def search_chunks(self, text: str, top_k: int, allowed_copies: set[int] | None = None) -> list[tuple[int, float]]:
        """Trả về (hàng chunk, cosine) giảm dần. allowed_copies: chỉ chấm điểm chunk của các bản số này."""
        if self.size == 0 or (allowed_copies is not None and not allowed_copies):
            return []
        query = self.vectorize_query(text)
        if query.nnz == 0:
            return []

        # XLVB mục 1.9 bước 3: s = X q^T (X và q đều đã chuẩn hoá L2 nên tích vô hướng chính là cosine)
        scores = np.asarray((self.matrix @ query.T).todense()).ravel()
        if allowed_copies is not None:
            is_allowed = np.isin(self.chunk_copy, list(allowed_copies))
            scores = np.where(is_allowed, scores, 0.0)

        # XLVB mục 1.9 bước 4: lấy top-k theo điểm giảm dần
        candidates = np.flatnonzero(scores > 0)
        if candidates.size > top_k:
            # argpartition chọn nhanh k phần tử lớn nhất (chưa sắp xếp)
            candidates = candidates[np.argpartition(-scores[candidates], top_k - 1)[:top_k]]
        candidates = candidates[np.argsort(-scores[candidates])]
        return [(int(row), float(scores[row])) for row in candidates]

    # ---------------------------------------------------------------- Lưu / nạp

    def save(self, directory) -> None:
        # Ghi vào thư mục tạm rồi thay nguyên thư mục, để không bao giờ đọc phải mô hình ghi dở
        tmp = directory.with_name(directory.name + ".tmp")
        shutil.rmtree(tmp, ignore_errors=True)
        tmp.mkdir(parents=True)

        (tmp / "vocabulary.json").write_text(json.dumps(self.vocabulary, ensure_ascii=False), encoding="utf-8")
        np.save(tmp / "idf.npy", self.idf)
        sparse.save_npz(tmp / "matrix.npz", self.matrix)
        documents = {
            "builtAt": self.built_at,
            "chunkIds": self.chunk_ids,
            "chunkCopy": self.chunk_copy.tolist(),
            "copies": self.copies,
        }
        (tmp / "documents.json").write_text(json.dumps(documents), encoding="utf-8")
        (tmp / "inverted.json").write_text(json.dumps(self.inverted, ensure_ascii=False), encoding="utf-8")

        shutil.rmtree(directory, ignore_errors=True)
        _rename_with_retry(tmp, directory)

    @classmethod
    def load(cls, directory) -> "TfidfIndex":
        documents = json.loads((directory / "documents.json").read_text(encoding="utf-8"))
        return cls(
            vocabulary=json.loads((directory / "vocabulary.json").read_text(encoding="utf-8")),
            idf=np.load(directory / "idf.npy"),
            matrix=sparse.load_npz(directory / "matrix.npz").tocsr(),
            chunk_ids=documents["chunkIds"],
            chunk_copy=documents["chunkCopy"],
            copies=documents["copies"],
            inverted=json.loads((directory / "inverted.json").read_text(encoding="utf-8")),
            built_at=documents["builtAt"],
        )

    @classmethod
    def empty(cls) -> "TfidfIndex":
        return cls({}, np.zeros(0), sparse.csr_matrix((0, 0)), [], [], [], {}, _now())


def _rename_with_retry(source, target) -> None:
    """Windows: thư mục vừa xoá / file vừa ghi có thể còn bị khoá tạm thời (antivirus, indexer) -> thử lại."""
    for attempt in range(SAVE_RENAME_ATTEMPTS):
        try:
            source.rename(target)
            return
        except PermissionError:
            if attempt == SAVE_RENAME_ATTEMPTS - 1:
                raise
            time.sleep(0.5 * (attempt + 1))
            shutil.rmtree(target, ignore_errors=True)


def _now() -> str:
    return datetime.now(timezone.utc).isoformat()


# ---------------------------------------------------------------- Lập chỉ mục

def _make_vectorizer(min_df, max_df) -> TfidfVectorizer:
    # sublinear_tf: TF' = 1 + ln(TF) (mục 1.6.1); smooth_idf: IDF = ln((1+|D|)/(1+DF)) + 1 (mục 1.5);
    # norm l2 (mục 1.6.2); min_df / max_df / max_features: cắt tỉa từ điển (mục 1.4)
    return TfidfVectorizer(analyzer=ngrams, sublinear_tf=True, smooth_idf=True, norm="l2",
                           min_df=min_df, max_df=max_df, max_features=config.TFIDF_MAX_FEATURES)


def _fit(token_lists: list[list[str]]) -> TfidfVectorizer:
    """Fit trên danh sách từ đã tiền xử lý; analyzer chỉ còn gom đồng nghĩa + ghép unigram/bigram."""
    vectorizer = _make_vectorizer(config.TFIDF_MIN_DF, config.TFIDF_MAX_DF)
    try:
        vectorizer.fit(token_lists)
    except ValueError:
        # Kho còn quá nhỏ (vd: mới có 1-2 tài liệu) thì ngưỡng min_df/max_df loại hết từ: tạm bỏ cắt tỉa
        log.warning("Kho van ban qua nho cho min_df=%s/max_df=%s, fit lai khong cat tia",
                    config.TFIDF_MIN_DF, config.TFIDF_MAX_DF)
        vectorizer = _make_vectorizer(1, 1.0)
        vectorizer.fit(token_lists)
    return vectorizer


def _load_current_chunks(search_config_id: int | None) -> list[tuple]:
    """(chunk_id, document_id, copy_id, chunk_text) của các bản số hiện hành, theo thứ tự bản số và chunk."""
    with pool.connection() as conn:
        return conn.execute(
            """SELECT c.id::text, c.document_id::text, c.digital_copy_id::text, c.chunk_text
               FROM public.search_document_chunks c
               JOIN public.digital_copies dc ON dc.id = c.digital_copy_id AND dc.is_current = true
               JOIN public.documents d ON d.id = c.document_id AND d.deleted_at IS NULL
               WHERE c.search_config_id IS NOT DISTINCT FROM %s AND c.chunk_text IS NOT NULL
               ORDER BY c.digital_copy_id, c.chunk_index""",
            (search_config_id,),
        ).fetchall()


def build_from_db(search_config_id: int | None) -> TfidfIndex:
    """Lập chỉ mục lại trên toàn bộ chunk của các bản số hiện hành (từ điển và IDF phụ thuộc cả kho)."""
    rows = _load_current_chunks(search_config_id)
    if not rows:
        return TfidfIndex.empty()

    copies: list[dict] = []
    copy_index: dict[str, int] = {}
    chunk_ids: list[str] = []
    chunk_copy: list[int] = []
    token_lists: list[list[str]] = []
    inverted: dict[str, set[int]] = defaultdict(set)
    # SQL đã ORDER BY c.digital_copy_id, c.chunk_index nên chỉ giữ đúng 1 CopyData tại một thời điểm
    # thay vì giữ cả 275 bản trong RAM (tránh MemoryError khi rebuild).
    active_copy_id: str | None = None
    active_data: copy_store.CopyData | None = None
    active_positions: dict[str, int] = {}

    for chunk_id, document_id, copy_id, chunk_text in rows:
        if copy_id != active_copy_id:
            active_copy_id = copy_id
            active_data = copy_store.read_uncached(copy_id)
            active_positions = {cid: i for i, cid in enumerate(active_data.chunk_ids)} if active_data else {}
            if copy_id not in copy_index:
                copy_index[copy_id] = len(copies)
                copies.append({"copyId": copy_id, "documentId": document_id})
                if active_data is not None:
                    for term in canonical_terms(active_data.terms):
                        inverted[term].add(copy_index[copy_id])

        if active_data is not None and chunk_id in active_positions:
            # Lấy token từ positional index: không phải tách từ lại
            i = active_positions[chunk_id]
            token_ids = active_data.token_range(active_data.chunk_starts[i], active_data.chunk_ends[i])
            tokens = [active_data.terms[t] for t in token_ids]
        else:
            # Bản số chưa có dữ liệu vị trí (vd: bóc tách trên máy khác): tiền xử lý lại từ chunk_text
            tokens = preprocess(chunk_text)
            for term in canonical_terms(tokens):
                inverted[term].add(copy_index[copy_id])

        chunk_ids.append(chunk_id)
        chunk_copy.append(copy_index[copy_id])
        token_lists.append(tokens)

    active_data = None
    active_positions = {}

    vectorizer = _fit(token_lists)
    matrix = vectorizer.transform(token_lists).tocsr()
    vocabulary = {term: int(col) for term, col in vectorizer.vocabulary_.items()}
    inverted_lists = {term: sorted(copy_ids) for term, copy_ids in inverted.items()}
    return TfidfIndex(vocabulary, vectorizer.idf_, matrix, chunk_ids, chunk_copy, copies, inverted_lists, _now())


class IndexHolder:
    """Giữ mô hình đang dùng; rebuild tạo đối tượng mới rồi đổi tham chiếu nên request tìm kiếm không bị chặn."""

    def __init__(self):
        self._index = TfidfIndex.empty()
        self._rebuild_lock = threading.Lock()

    @property
    def current(self) -> TfidfIndex:
        return self._index

    def load_or_build(self, search_config_id: int | None) -> None:
        if (config.MODEL_DIR / "inverted.json").exists():
            self._index = TfidfIndex.load(config.MODEL_DIR)
            log.info("Da nap mo hinh TF-IDF: %d van ban, %d dac trung", self._index.size, len(self._index.vocabulary))
        else:
            self.rebuild(search_config_id)

    def rebuild(self, search_config_id: int | None) -> TfidfIndex:
        with self._rebuild_lock:
            index = build_from_db(search_config_id)
            index.save(config.MODEL_DIR)
            self._index = index
            log.info("Da lap chi muc TF-IDF: %d van ban, %d dac trung", index.size, len(index.vocabulary))
            return index


holder = IndexHolder()
