"""
Dữ liệu vị trí của từng bản số, lưu tại DATA_DIR/copies/{digital_copy_id}.json.gz.

- Dòng từ chuẩn (words): mỗi từ có trang, đoạn, câu, dòng, toạ độ -> nguồn duy nhất để định vị.
- Positional index (Lecture 8): danh sách token theo thứ tự, mỗi token trỏ về khoảng từ gốc [start, end].
- Chunk chỉ là khoảng [start, end) trên dòng từ; các chunk gối nhau dùng chung vị trí từ nên gộp được.
"""
import bisect
import gzip
import json
import logging
import threading
import time
from collections import OrderedDict
from dataclasses import dataclass

from app import config

log = logging.getLogger(__name__)


@dataclass
class CopyData:
    copy_id: str
    document_id: str
    # Dòng từ: các danh sách cùng độ dài, phần tử thứ i mô tả từ thứ i
    words: list[str]
    pages: list[int]
    paragraphs: list[int]
    sentences: list[int]
    lines: list[int]
    bboxes: list[list[float]]
    # Tiêu đề: từ vị trí heading_starts[i] trở đi thuộc (chương, mục) heading_titles[i]
    heading_starts: list[int]
    heading_titles: list[tuple[str | None, str | None]]
    page_sizes: list[list[float]]
    page_labels: dict[int, str]
    # Positional index: token thứ i phủ các từ gốc [token_starts[i], token_ends[i]]
    terms: list[str]
    token_starts: list[int]
    token_ends: list[int]
    # Chunk thứ i phủ các từ gốc [chunk_starts[i], chunk_ends[i])
    chunk_ids: list[str]
    chunk_starts: list[int]
    chunk_ends: list[int]

    def token_range(self, start: int, end: int) -> range:
        """Chỉ số các token bắt đầu trong khoảng từ gốc [start, end)."""
        first = bisect.bisect_left(self.token_starts, start)
        stop = bisect.bisect_left(self.token_starts, end)
        return range(first, stop)

    def heading_at(self, position: int) -> tuple[str | None, str | None]:
        """(Chương, mục) chứa từ ở vị trí position."""
        i = bisect.bisect_right(self.heading_starts, position) - 1
        return self.heading_titles[i] if i >= 0 else (None, None)

    def to_json(self) -> dict:
        return {
            "copyId": self.copy_id,
            "documentId": self.document_id,
            "words": self.words,
            "pages": self.pages,
            "paragraphs": self.paragraphs,
            "sentences": self.sentences,
            "lines": self.lines,
            "bboxes": self.bboxes,
            "headingStarts": self.heading_starts,
            "headingTitles": self.heading_titles,
            "pageSizes": self.page_sizes,
            "pageLabels": {str(page): label for page, label in self.page_labels.items()},
            "terms": self.terms,
            "tokenStarts": self.token_starts,
            "tokenEnds": self.token_ends,
            "chunkIds": self.chunk_ids,
            "chunkStarts": self.chunk_starts,
            "chunkEnds": self.chunk_ends,
        }

    @classmethod
    def from_json(cls, d: dict) -> "CopyData":
        return cls(
            copy_id=d["copyId"],
            document_id=d["documentId"],
            words=d["words"],
            pages=d["pages"],
            paragraphs=d["paragraphs"],
            sentences=d["sentences"],
            lines=d["lines"],
            bboxes=d["bboxes"],
            heading_starts=d["headingStarts"],
            heading_titles=[tuple(title) for title in d["headingTitles"]],
            page_sizes=d["pageSizes"],
            page_labels={int(page): label for page, label in d["pageLabels"].items()},
            terms=d["terms"],
            token_starts=d["tokenStarts"],
            token_ends=d["tokenEnds"],
            chunk_ids=d["chunkIds"],
            chunk_starts=d["chunkStarts"],
            chunk_ends=d["chunkEnds"],
        )


@dataclass(frozen=True)
class ChunkLayout:
    """Vị trí một chunk trên dòng từ: đủ để gộp chunk thành đoạn mà không cần đọc cả dữ liệu vị trí."""
    start: int
    end: int
    page_start: int  # trang của từ đầu
    page_end: int  # trang của từ cuối
    chapter: str | None
    section: str | None


def _layout_of(data: CopyData) -> dict[str, ChunkLayout]:
    layout = {}
    for chunk_id, start, end in zip(data.chunk_ids, data.chunk_starts, data.chunk_ends):
        chapter, section = data.heading_at(start)
        layout[chunk_id] = ChunkLayout(start, end, data.pages[start], data.pages[end - 1], chapter, section)
    return layout


# ---------------------------------------------------------------- Đọc / ghi có bộ đệm LRU

# copy_id -> (mtime của file lúc đọc, dữ liệu)
_cache: "OrderedDict[str, tuple[float, CopyData]]" = OrderedDict()
_cache_lock = threading.Lock()
# Mỗi bản số trong RAM tốn ~30-120 MB (list Python của dòng từ + bbox), nên giới hạn số bản số phải nhỏ
_CACHE_SIZE = config.COPY_CACHE_SIZE

# Bố cục chunk của mọi bản số (vài KB / bản số) giữ hết trong RAM: copy_id -> (mtime của file, bố cục).
# Bước gộp chunk chạm tới hàng chục bản số mỗi truy vấn; đọc cả file .json.gz (~0,1-0,3 s) cho từng bản số
# là phần chậm nhất của tìm kiếm, trong khi chỉ vài kết quả đầu mới cần dữ liệu vị trí đầy đủ.
_layouts: dict[str, tuple[float, dict[str, ChunkLayout]]] = {}


def _path(copy_id: str):
    return config.COPIES_DIR / f"{copy_id}.json.gz"


def save(data: CopyData) -> None:
    config.COPIES_DIR.mkdir(parents=True, exist_ok=True)
    path = _path(data.copy_id)
    # Ghi ra file tạm rồi đổi tên: người đọc không bao giờ thấy file ghi dở
    tmp = path.with_suffix(".tmp")
    with gzip.open(tmp, "wt", encoding="utf-8") as f:
        json.dump(data.to_json(), f, ensure_ascii=False, separators=(",", ":"))
    tmp.replace(path)


def _read(path) -> CopyData:
    with gzip.open(path, "rt", encoding="utf-8") as f:
        return CopyData.from_json(json.load(f))


def read_uncached(copy_id: str) -> CopyData | None:
    """Đọc dữ liệu vị trí một lần mà không giữ trong bộ đệm LRU (dùng khi duyệt tuần tự toàn kho)."""
    path = _path(copy_id)
    try:
        mtime = path.stat().st_mtime
    except FileNotFoundError:
        return None
    data = _read(path)
    _layouts[copy_id] = (mtime, _layout_of(data))
    return data


def layout(copy_id: str) -> dict[str, ChunkLayout] | None:
    """Bố cục chunk của bản số (chunk_id -> ChunkLayout); None nếu bản số chưa có dữ liệu vị trí."""
    try:
        mtime = _path(copy_id).stat().st_mtime
    except FileNotFoundError:
        return None
    cached = _layouts.get(copy_id)
    if cached and cached[0] == mtime:
        return cached[1]
    data = load(copy_id)  # chưa có hoặc file đã đổi: đọc lại (load tự cập nhật bố cục)
    return _layout_of(data) if data else None


def warm_layouts() -> None:
    """Đọc sẵn bố cục chunk của mọi bản số (chạy ở luồng nền lúc khởi động, không chiếm bộ đệm LRU)."""
    started = time.perf_counter()
    count = 0
    for path in sorted(config.COPIES_DIR.glob("*.json.gz")):
        copy_id = path.name.removesuffix(".json.gz")
        try:
            mtime = path.stat().st_mtime
            if copy_id in _layouts and _layouts[copy_id][0] == mtime:
                continue
            _layouts[copy_id] = (mtime, _layout_of(_read(path)))
            count += 1
        except Exception:  # noqa: BLE001 - file lỗi thì để lúc tìm kiếm đọc lại
            log.exception("Khong doc duoc bo cuc chunk cua %s", path.name)
    log.info("Da doc san bo cuc chunk cua %d ban so trong %.1fs", count, time.perf_counter() - started)


def load(copy_id: str) -> CopyData | None:
    """Đọc dữ liệu vị trí của bản số; None nếu bản số chưa có dữ liệu."""
    path = _path(copy_id)
    try:
        mtime = path.stat().st_mtime
    except FileNotFoundError:
        return None

    # Có trong bộ đệm và file chưa đổi thì dùng luôn
    with _cache_lock:
        cached = _cache.get(copy_id)
        if cached and cached[0] == mtime:
            _cache.move_to_end(copy_id)
            return cached[1]

    data = _read(path)
    _layouts[copy_id] = (mtime, _layout_of(data))

    with _cache_lock:
        _cache[copy_id] = (mtime, data)
        _cache.move_to_end(copy_id)
        while len(_cache) > _CACHE_SIZE:
            _cache.popitem(last=False)  # bỏ bản dùng lâu nhất
    return data
