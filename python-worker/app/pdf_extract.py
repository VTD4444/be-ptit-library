"""
Bóc tách PDF thành MỘT dòng từ chuẩn duy nhất cho cả tài liệu.

Mỗi từ mang vị trí đầy đủ (Lecture 8 - positional index: record, paragraph, sentence, word no.),
cộng thêm số trang, dòng và toạ độ trên trang để highlight khi đọc.

Các bước:
  1. Đọc ký tự từng trang (rawdict), đổi bảng mã cũ (VNI, TCVN3) sang Unicode, gom ký tự thành từ và dòng.
  2. Bỏ phần dư thừa: số trang, header/footer lặp lại, trang mục lục.
  3. Nhận diện chương/mục (theo bookmark của PDF, nếu không có thì theo mẫu "Chương 1", "1.2 ...").
  4. Đánh số đoạn, câu, dòng cho từng từ.
"""
import re
import unicodedata
from collections import Counter
from dataclasses import dataclass, field

import fitz  # PyMuPDF

from app import config

# Bounding box: (x0, y0, x1, y1) theo điểm PDF, gốc trên-trái của trang
BBox = tuple[float, float, float, float]

MAX_HEADING_LEN = 120
# Dòng lặp lại trên >= 50% số trang (và ít nhất 3 trang) được coi là header/footer
BOILERPLATE_PAGE_RATIO = 0.5
BOILERPLATE_MIN_PAGES = 3
BOILERPLATE_EDGE_LINES = 3

CHAPTER_RE = re.compile(r"^(chương|chuong|chapter|phần|phan|part)\s+([0-9]+|[ivxlcdm]+)\b", re.IGNORECASE)
# Sau "Chương 2" chỉ có thể là hết dòng, dấu phân cách hoặc tên chương viết hoa; "Chương 2 đề cập..." là câu văn
CHAPTER_SEPARATORS = ":.-–—"
# "1.2 Giới thiệu", "2.3.1. Mô hình" - bắt buộc chữ cái hoa sau số để tránh nhầm với số liệu trong câu
SECTION_RE = re.compile(r"^\d+(\.\d+){1,3}\.?\s+[A-ZÀ-Ỹ]")
PAGE_NUMBER_RE = re.compile(r"^\s*(trang\s*|page\s*)?\d{1,4}\s*$", re.IGNORECASE)
SENTENCE_END_RE = re.compile(r"[.?!…]+[\"'”’)\]]*$")

# Font tiếng Việt cũ ghi "ư/Ư" thành U+01A3/U+01A2 ("ƣ/Ƣ", không có trong tiếng Việt) nên phải đổi về ký tự đúng
LOOKALIKE_CHARS = str.maketrans({"ƣ": "ư", "Ƣ": "Ư"})
DOTLESS_I_RE = re.compile("ı(?=[\u0300-\u036f])")
SPACE_BEFORE_MARK_RE = re.compile("\\s+(?=[\u0300-\u036f])")

# Dấu cách thường rộng ~0.25 cỡ chữ; khoảng trống > 0.12 cỡ chữ (khoảng nửa dấu cách) là ranh giới từ
WORD_GAP_RATIO = 0.12

# Dòng có dấu chấm dẫn ". . . . ." (mục lục, danh sách hình/bảng)
LEADER_RE = re.compile(r"(\.\s?){5,}")
TOC_MIN_LEADER_LINES = 3
TOC_LEADER_RATIO = 0.3


@dataclass
class Word:
    text: str
    page: int  # 1-based
    paragraph: int  # 1-based, đếm trên toàn tài liệu
    sentence: int  # 1-based, đếm trên toàn tài liệu
    line: int  # 1-based, đếm trên toàn tài liệu (gộp toạ độ highlight theo dòng)
    bbox: BBox


@dataclass
class Heading:
    start: int  # vị trí từ bắt đầu chương/mục
    chapter: str | None
    section: str | None


@dataclass
class ExtractionResult:
    words: list[Word]
    headings: list[Heading]
    page_count: int
    quality: float  # tỷ lệ trang có văn bản trích xuất được
    page_labels: dict[int, str] = field(default_factory=dict)
    page_sizes: list[tuple[float, float]] = field(default_factory=list)


@dataclass
class _Line:
    text: str
    block: int
    words: list[tuple[str, BBox]]


# ---------------------------------------------------------------- Bảng mã cũ: VNI

# Font VNI (VNI-Times, VNI-Helve...) không có bảng ToUnicode: chữ Việt ra thành chữ Latin-1 theo bảng mã VNI-Windows,
# vd "Chöông 3. Baøi toaùn" = "Chương 3. Bài toán". Một số ký tự là chữ riêng (ơ, ư, đ, ỉ, ĩ, ị, ỵ), còn lại là dấu
# đặt sau nguyên âm gốc => đổi thành dấu rời (combining) rồi NFC hợp nhất như các font khác.
_VNI_LETTERS = {"ô": "ơ", "Ô": "Ơ", "ö": "ư", "Ö": "Ư", "ñ": "đ", "Ñ": "Đ", "æ": "ỉ", "Æ": "Ỉ", "ó": "ĩ", "Ó": "Ĩ",
                "ò": "ị", "Ò": "Ị", "î": "ỵ", "Î": "Ỵ"}
_VNI_MARKS = {
    "ù": "́", "ø": "̀", "û": "̉", "õ": "̃", "ï": "̣",  # sắc huyền hỏi ngã nặng
    "â": "̂", "á": "̂́", "à": "̂̀", "å": "̂̉", "ã": "̂̃",
    "ä": "̣̂",  # mũ (â ê ô) và mũ + dấu thanh
    "ê": "̆", "é": "̆́", "è": "̆̀", "ú": "̆̉", "ü": "̆̃",
    "ë": "̣̆",  # trăng (ă) và trăng + dấu thanh
}
_VNI_MARKS.update({k.upper(): v for k, v in list(_VNI_MARKS.items())})


def _is_vni_font(font_name: str) -> bool:
    return "vni" in (font_name or "").lower()


def _vni_chars(chars: list[dict]) -> list[dict]:
    """Đổi các ký tự của một span font VNI sang Unicode, giữ nguyên bbox (dấu tách ra dùng bbox của ký tự gốc)."""
    out = []
    for ch in chars:
        c = ch["c"]
        if c in _VNI_LETTERS:
            out.append({**ch, "c": _VNI_LETTERS[c]})
        elif c in _VNI_MARKS:
            out.extend({**ch, "c": mark} for mark in _VNI_MARKS[c])
        else:
            out.append(ch)
    return out


# ---------------------------------------------------------------- Bảng mã cũ: TCVN3

# Font TCVN3/ABC (.VnTime, .VnArial... ; bản chữ hoa .VnTimeH) và LaTeX vntex mã cũ: mỗi chữ Việt có dấu là MỘT
# byte Latin-1, vd "tÝnh chÊt kh«ng chÖch" = "tính chất không chệch". "­" (soft hyphen 0xAD) là "ư".
_TCVN3 = dict(zip(
    "¡¢£¤¥¦§¨©ª«¬\xad®µ¶·¸¹»¼½¾ÆÇÈÉÊËÌÎÏÐÑÒÓÔÕÖ×ØÜÝÞßáâãäåæçèéêëìíîïñòóôõö÷øùúûüýþ",
    "ĂÂÊÔƠƯĐăâêôơưđàảãáạằẳẵắặầẩẫấậèẻẽéẹềểễếệìỉĩíịòỏõóọồổỗốộờởỡớợùủũúụừửữứựỳỷỹýỵ", strict=True))
# Ký tự chỉ có trong văn bản mã TCVN3 (không có trong tiếng Việt Unicode): dùng để nhận diện cả tài liệu
_TCVN3_SIGNATURE = set("¡¢£¤¥¦§¨ª«¬\xad®µ¶·¸¹»¼½¾ÆÇËÎÏÐÖØÜÞßäåæçëîïðö÷øûüþ")
_TCVN3_MIN_RATIO = 0.02
_TCVN3_SAMPLE_PAGES = 20
# Văn bản Unicode xuất từ tài liệu từng gõ bằng font cũ: "đ" còn sót thành "ñ"/"ð"
_D_LOOKALIKES = {"ñ": "đ", "Ñ": "Đ", "ð": "đ", "Ð": "Đ"}
# Font toán/ký hiệu giữ nguyên (LaTeX: CMMI, CMSY, CMEX, MSBM...; Symbol, Math)
_MATH_FONT_RE = re.compile(r"cmmi|cmsy|cmex|msbm|msam|symbol|math|wingding", re.IGNORECASE)


def _is_tcvn3_font(font_name: str) -> bool:
    return ".vn" in (font_name or "").lower()


def _tcvn3_chars(chars: list[dict], upper: bool, type3: bool = False) -> list[dict]:
    out = []
    for ch in chars:
        c = _TCVN3.get(ch["c"], ch["c"])
        out.append({**ch, "c": c.upper() if upper else c})

    if type3:
        # Font Type3 của LaTeX vntex mã cũ ghi chữ "c" thành dấu cách ("thø " = "thức", " ña" = "của"); khoảng cách
        # thật giữa các từ nằm ở khoảng hở vị trí, không phải ký tự => dấu cách sát chữ cái là "c"
        for i, ch in enumerate(out):
            if ch["c"] != " ":
                continue
            before = out[i - 1]["c"] if i > 0 else ""
            after = out[i + 1]["c"] if i + 1 < len(out) else ""
            if (before.isalpha() or not before) and (after.isalpha() or not after) and (before or after):
                out[i] = {**ch, "c": "c"}
    return out


def _is_tcvn3_document(doc: fitz.Document) -> bool:
    """Tài liệu dùng mã TCVN3 mà tên font không lộ ra (vd LaTeX vntex dùng font CMR): đếm ký tự đặc trưng TCVN3."""
    count = signature = 0
    step = max(1, doc.page_count // _TCVN3_SAMPLE_PAGES)
    for index in range(0, doc.page_count, step):
        for block in doc[index].get_text("rawdict")["blocks"]:
            for line in block.get("lines", []):
                for span in line["spans"]:
                    font = span.get("font") or ""
                    if _is_vni_font(font) or _is_tcvn3_font(font) or _MATH_FONT_RE.search(font):
                        continue
                    for ch in span["chars"]:
                        if ch["c"].isalpha() or ch["c"] in _TCVN3_SIGNATURE:
                            count += 1
                            signature += ch["c"] in _TCVN3_SIGNATURE
    return count > 0 and signature / count >= _TCVN3_MIN_RATIO


def _span_chars(span: dict, tcvn3_doc: bool) -> list[dict]:
    """Ký tự của span sau khi đổi bảng mã cũ (VNI, TCVN3) sang Unicode."""
    font = span.get("font") or ""
    if _is_vni_font(font):
        return _vni_chars(span["chars"])

    if _is_tcvn3_font(font) or (tcvn3_doc and not _MATH_FONT_RE.search(font)):
        # .VnTimeH, .VnArialH...: font chữ hoa, mã chữ thường hiển thị thành chữ hoa
        base = font.split("+")[-1].split(",")[0]
        upper = _is_tcvn3_font(font) and base.endswith("H")
        type3 = tcvn3_doc and font.endswith("-T3")
        return _tcvn3_chars(span["chars"], upper=upper, type3=type3)

    # Văn bản Unicode xuất từ tài liệu từng gõ bằng VNI/font cũ: "đ" còn sót thành "ñ"/"ð" ("ñoạn", "ðường")
    if any(ch["c"] in _D_LOOKALIKES for ch in span["chars"]):
        return [{**ch, "c": _D_LOOKALIKES.get(ch["c"], ch["c"])} for ch in span["chars"]]
    return span["chars"]


# ---------------------------------------------------------------- Chuẩn hoá văn bản

def _clean(text: str) -> str:
    # Đổi trước khi chuẩn hoá để dấu rời đặt sau "ƣ" vẫn hợp nhất được thành "ừ", "ứ"...
    text = text.translate(LOOKALIKE_CHARS)
    # LaTeX ghi "í" thành "ı" (i không chấm) + dấu sắc rời; dấu còn sót lại sau khoảng trắng thì gắn về chữ trước
    text = DOTLESS_I_RE.sub("i", text)
    text = SPACE_BEFORE_MARK_RE.sub("", text)
    # NFKC: hợp nhất dấu tiếng Việt như NFC, đồng thời tách ligature của LaTeX ("ﬁ" -> "fi")
    text = unicodedata.normalize("NFKC", text)
    # Bỏ ký tự vùng riêng (Private Use) - thường là glyph bullet của font Wingdings/Symbol dính vào từ.
    # Ký tự điều khiển (Cc, vd NUL của font toán học) cũng bỏ: Postgres không nhận NUL trong cột text
    text = "".join(ch for ch in text if unicodedata.category(ch) not in ("Co", "Cc") or ch.isspace())
    # Soft hyphen (U+00AD): Word/PDF hay dùng cho dấu gạch nối thật ("nơ-ron")
    text = text.replace("­", "-")
    return re.sub(r"\s+", " ", text).strip()


def _key(text: str) -> str:
    """Khoá so sánh dòng: chữ thường, bỏ mọi ký tự không phải chữ/số."""
    return re.sub(r"[^\w]+", "", _clean(text).lower())


def _boilerplate_key(text: str) -> str:
    # Bỏ chữ số để "Chương 1 - Trang 5" và "Chương 1 - Trang 6" được tính là cùng một dòng
    return re.sub(r"\d+", "#", _key(text))


# ---------------------------------------------------------------- Ký tự -> từ -> dòng

def _next_base_char(line_chars: list, i: int) -> dict | None:
    """Ký tự thường (không phải dấu cách / dấu rời) đầu tiên sau vị trí i trong dòng."""
    for ch, _ in line_chars[i + 1:]:
        if not ch["c"].isspace() and not unicodedata.combining(ch["c"]):
            return ch
    return None


def _next_base(line_chars: list, i: int):
    """Bbox của ký tự thường đầu tiên sau vị trí i, None nếu hết dòng."""
    ch = _next_base_char(line_chars, i)
    return ch["bbox"] if ch is not None else None


def _next_char(line_chars: list, i: int) -> str:
    """Ký tự thường đầu tiên sau vị trí i, "" nếu hết dòng."""
    ch = _next_base_char(line_chars, i)
    return ch["c"] if ch is not None else ""


def _has_real_space(line_chars: list) -> bool:
    """Dòng có ít nhất một dấu cách chiếm khoảng trống thật (chữ sau bắt đầu sau dấu cách > ngưỡng ranh giới từ)."""
    for i, (ch, size) in enumerate(line_chars):
        if ch["c"].isspace():
            following = _next_base(line_chars, i)
            if following is not None and following[0] - ch["bbox"][0] > size * WORD_GAP_RATIO:
                return True
    return False


def _is_phantom_space(space, previous, following, size: float) -> bool:
    """
    Một số font tiếng Việt (Word/VNI xuất PDF) chèn ký tự dấu cách "ma" sát cạnh dấu rời để đặt dấu chồng lên
    chữ: dấu cách này nằm đè lên chữ đứng trước hoặc chữ đứng sau nó thay vì chiếm một khoảng trống thật.
    Chỉ xét dấu cách ngay cạnh dấu rời: có PDF mà dấu cách thật cũng chồng lên chữ.
    """
    tolerance = size * 0.05
    if previous is not None and space[0] < previous[2] - tolerance:
        return True
    return following is not None and following[0] < space[2] - tolerance


class _WordBuilder:
    """Gom các ký tự của MỘT dòng thành danh sách từ (text, bbox)."""

    def __init__(self):
        self.words: list[tuple[str, BBox]] = []
        self.chars: list[str] = []  # ký tự của từ đang gom
        self.box: list[float] | None = None  # bbox của từ đang gom
        self.previous: tuple[float, ...] | None = None  # bbox ký tự thường gần nhất (đã nới theo dấu rời)

    def flush(self) -> None:
        """Kết thúc từ đang gom."""
        text = _clean("".join(self.chars))
        if text and self.box is not None:
            x0, y0, x1, y1 = self.box
            self.words.append((text, (round(x0, 1), round(y0, 1), round(x1, 1), round(y1, 1))))
        self.chars, self.box = [], None

    def add_mark(self, mark: str, bbox) -> None:
        """
        Dấu tiếng Việt là glyph rời rộng 0, có thể đặt lệch trái/phải chữ gốc: luôn gắn vào chữ đứng trước
        và chỉ mở rộng mép phải của chữ đó (không bao giờ thu hẹp), rồi mới tính khoảng trống.
        """
        if self.chars:
            self.chars.append(mark)
        elif self.words:
            text, word_box = self.words[-1]
            self.words[-1] = (_clean(text + mark), word_box)
        if self.previous is not None:
            x0, y0, x1, y1 = self.previous
            self.previous = (x0, y0, max(x1, bbox[2]), y1)

    def add_char(self, c: str, bbox, size: float) -> None:
        # Khoảng trống với chữ trước đủ rộng => ranh giới từ (dù PDF không ghi dấu cách)
        if self.previous is not None and bbox[0] - self.previous[2] > size * WORD_GAP_RATIO:
            self.flush()
        self.chars.append(c)
        if self.box is None:
            self.box = list(bbox)
        else:
            self.box = [min(self.box[0], bbox[0]), min(self.box[1], bbox[1]),
                        max(self.box[2], bbox[2]), max(self.box[3], bbox[3])]
        self.previous = bbox

    def is_ignorable_space(self, line_chars: list, i: int, has_real_space: bool) -> bool:
        """Dấu cách ở vị trí i không phải ranh giới từ (dấu cách "ma" hoặc dấu cách rộng 0)."""
        ch, size = line_chars[i]
        bbox = ch["bbox"]
        following = _next_base(line_chars, i)

        beside_mark = any(0 <= j < len(line_chars) and unicodedata.combining(line_chars[j][0]["c"])
                          for j in (i - 1, i + 1))
        if beside_mark and _is_phantom_space(bbox, self.previous, following, size):
            return True

        # Dấu cách rộng 0 (font CID xuất từ Word): chữ sau dính liền chữ trước, không có khoảng trắng nhìn thấy
        # trên trang => không phải ranh giới từ ("trấ n" -> "trấn", "khá ch" -> "khách").
        # Chỉ áp dụng khi: chữ trước là chữ có dấu (chỗ dấu cách "ma" thay cho glyph dấu cũ) và dòng có dấu cách
        # thật rộng bình thường (có PDF mà mọi dấu cách đều rộng 0 => không phân biệt được)
        if self.previous is None or following is None or not self.chars:
            return False
        previous_has_mark = len(unicodedata.normalize("NFD", self.chars[-1])) > 1
        max_gap = size * WORD_GAP_RATIO
        return (previous_has_mark
                and has_real_space
                and following[0] - self.previous[2] <= max_gap
                and following[0] - bbox[0] <= max_gap
                and _next_char(line_chars, i).isalpha())


def _line_words(line_chars: list) -> list[tuple[str, BBox]]:
    """Ký tự của một dòng (ký tự, cỡ chữ) -> các từ (text, bbox)."""
    builder = _WordBuilder()
    has_real_space = _has_real_space(line_chars)
    for i, (ch, size) in enumerate(line_chars):
        c, bbox = ch["c"], ch["bbox"]
        if unicodedata.combining(c):
            builder.add_mark(c, bbox)
        elif c.isspace():
            if not builder.is_ignorable_space(line_chars, i, has_real_space):
                builder.flush()
                builder.previous = None
        else:
            builder.add_char(c, bbox, size)
    builder.flush()
    return builder.words


def _page_lines(page: fitz.Page, tcvn3_doc: bool = False) -> list[_Line]:
    """
    Dựng từ ở mức KÝ TỰ (rawdict) thay vì get_text("words"): pdfTeX với font tiếng Việt không ghi ký tự dấu cách
    sau glyph có dấu chồng (ê, ơ, ư...) mà chỉ để một khoảng trống bằng độ rộng dấu cách, khiến "Hệ cơ sở dữ liệu"
    bị đọc thành "Hệcơ sởdữliệu". Khoảng trống giữa hai ký tự > WORD_GAP_RATIO x cỡ chữ => ranh giới từ.
    Dòng chỉ chứa số trang bị bỏ.
    """
    lines: list[_Line] = []
    raw = page.get_text("rawdict", sort=True)
    for block_no, block in enumerate(raw["blocks"]):
        if block.get("type") != 0:
            continue  # bỏ block ảnh
        for line in block["lines"]:
            line_chars = [(ch, span["size"]) for span in line["spans"] for ch in _span_chars(span, tcvn3_doc)]
            words = _line_words(line_chars)
            if words:
                lines.append(_Line(" ".join(text for text, _ in words), block_no, words))
    return [line for line in lines if not PAGE_NUMBER_RE.match(line.text)]


# ---------------------------------------------------------------- Phần dư thừa: header/footer, mục lục

def _edge_lines(lines: list[_Line]) -> list[_Line]:
    """
    Header/footer chỉ nằm ở vài dòng đầu / cuối trang. Không xét cả trang: PDF mà mỗi từ là một dòng (LaTeX
    font Type3) sẽ bị coi từ thông dụng như "của", "là" là dòng lặp lại và bị xoá.
    """
    if len(lines) <= 2 * BOILERPLATE_EDGE_LINES:
        return lines
    return lines[:BOILERPLATE_EDGE_LINES] + lines[-BOILERPLATE_EDGE_LINES:]


def _find_boilerplate(pages: list[list[_Line]]) -> set[str]:
    """XLVB mục 1.3 bước 1 - loại bỏ phần dư thừa: header/footer lặp lại trên nhiều trang."""
    if len(pages) < BOILERPLATE_MIN_PAGES:
        return set()
    counts = Counter()
    for lines in pages:
        counts.update({_boilerplate_key(line.text) for line in _edge_lines(lines) if len(line.text) <= MAX_HEADING_LEN})
    threshold = max(BOILERPLATE_MIN_PAGES, len(pages) * BOILERPLATE_PAGE_RATIO)
    return {key for key, n in counts.items() if key and n >= threshold}


def _remove_boilerplate(lines: list[_Line], boilerplate: set[str]) -> list[_Line]:
    """Bỏ các dòng header/footer (chỉ xét ở mép trang)."""
    edges = {id(line) for line in _edge_lines(lines)}
    return [line for line in lines if id(line) not in edges or _boilerplate_key(line.text) not in boilerplate]


def _is_toc_page(lines: list[_Line]) -> bool:
    """Trang mục lục / danh sách hình / bảng: nhiều dòng dấu chấm dẫn, chỉ lặp lại tiêu đề => phần dư thừa."""
    leaders = sum(1 for line in lines if LEADER_RE.search(line.text))
    return leaders >= TOC_MIN_LEADER_LINES and leaders >= len(lines) * TOC_LEADER_RATIO


# ---------------------------------------------------------------- Chương / mục

def _toc_by_page(doc: fitz.Document) -> dict[int, list[tuple[int, str]]]:
    """Bookmark cấp 1-2 của PDF, nhóm theo trang: trang -> [(cấp, tiêu đề)]."""
    by_page: dict[int, list[tuple[int, str]]] = {}
    for level, title, page in doc.get_toc(simple=True):
        if level <= 2 and page >= 1 and title.strip():
            by_page.setdefault(page, []).append((level, _clean(title)[:255]))
    return by_page


def _is_chapter_heading(text: str) -> bool:
    match = CHAPTER_RE.match(text)
    if not match:
        return False
    rest = text[match.end():].lstrip()
    return not rest or rest[0] in CHAPTER_SEPARATORS or rest[0].isupper()


class _DocumentBuilder:
    """Dựng dòng từ của cả tài liệu: đánh số đoạn/câu/dòng và ghi nhận chương/mục."""

    def __init__(self):
        self.words: list[Word] = []
        self.headings: list[Heading] = []
        self.chapter: str | None = None
        self.section: str | None = None
        self.paragraph = 0
        self.sentence = 0
        self.line_no = 0
        self.sentence_open = False  # câu hiện tại chưa gặp dấu kết thúc

    def apply_heading(self, level: int, title: str) -> None:
        """Bắt đầu chương (level 1) hoặc mục (level 2) mới từ vị trí từ hiện tại."""
        if level == 1:
            self.chapter, self.section = title, None
        else:
            self.section = title
        heading = Heading(len(self.words), self.chapter, self.section)
        # Nhiều tiêu đề cùng vị trí (vd chương rồi mục ngay sau) thì giữ cái sau cùng
        if self.headings and self.headings[-1].start == len(self.words):
            self.headings[-1] = heading
        else:
            self.headings.append(heading)

    def detect_heading(self, lines: list[_Line], i: int) -> bool:
        """PDF không có bookmark: nhận diện "Chương 1..." / "1.2 ..." theo mẫu. Trả về True nếu là tiêu đề."""
        text = lines[i].text
        if len(text) > MAX_HEADING_LEN:
            return False
        if _is_chapter_heading(text):
            title = text
            # "CHƯƠNG 1" thường có tên chương ở dòng kế tiếp
            if len(text.split()) <= 3 and i + 1 < len(lines) and len(lines[i + 1].text) <= MAX_HEADING_LEN:
                title = f"{text}: {lines[i + 1].text}"
            self.apply_heading(1, title[:255])
            return True
        if SECTION_RE.match(text):
            self.apply_heading(2, text[:255])
            return True
        return False

    def add_page(self, page_no: int, lines: list[_Line], toc_entries: list[tuple[int, str]], use_toc: bool) -> None:
        # Bookmark chỉ cho biết trang: tiêu đề xuất hiện trong trang thì đổi chương/mục đúng dòng đó,
        # không tìm thấy thì coi như bắt đầu từ đầu trang
        line_keys = [_key(line.text) for line in lines]
        pending = []  # (cấp, tiêu đề, khoá) chờ gặp dòng tiêu đề trong trang
        for level, title in toc_entries:
            title_key = _key(title)[:40]
            if title_key and any(key.startswith(title_key) for key in line_keys):
                pending.append((level, title, title_key))
            else:
                self.apply_heading(level, title)

        previous_block = None
        for i, line in enumerate(lines):
            is_heading = False
            if use_toc:
                for heading in pending:
                    level, title, title_key = heading
                    if line_keys[i].startswith(title_key):
                        self.apply_heading(level, title)
                        pending.remove(heading)
                        is_heading = True
                        break
            else:
                is_heading = self.detect_heading(lines, i)

            # Block của PyMuPDF ~ đoạn văn; tiêu đề luôn tách thành đoạn riêng
            if line.block != previous_block or is_heading:
                self.paragraph += 1
                self.sentence_open = False
            previous_block = None if is_heading else line.block
            self.line_no += 1

            self.add_line_words(line, page_no)
            if is_heading:
                self.sentence_open = False

    def add_line_words(self, line: _Line, page_no: int) -> None:
        for text, bbox in line.words:
            if not self.sentence_open:
                self.sentence += 1
                self.sentence_open = True
            self.words.append(Word(text, page_no, self.paragraph, self.sentence, self.line_no, bbox))
            if SENTENCE_END_RE.search(text):
                self.sentence_open = False


# ---------------------------------------------------------------- Bóc tách

def extract(path: str) -> ExtractionResult:
    # 1) Đọc dòng của từng trang
    with fitz.open(path) as doc:
        toc = _toc_by_page(doc)
        labels: dict[int, str] = {}
        sizes: list[tuple[float, float]] = []
        pages: list[list[_Line]] = []
        tcvn3_doc = _is_tcvn3_document(doc)
        for index, page in enumerate(doc):
            try:
                label = page.get_label() if hasattr(page, "get_label") else ""
            except Exception:
                label = ""
            if label:
                labels[index + 1] = label
            sizes.append((round(page.rect.width, 1), round(page.rect.height, 1)))
            pages.append(_page_lines(page, tcvn3_doc))
        page_count = doc.page_count

    # 2) Bỏ phần dư thừa, nhận diện chương/mục, đánh số đoạn/câu/dòng
    boilerplate = _find_boilerplate(pages)
    use_toc = bool(toc)
    builder = _DocumentBuilder()
    pages_with_text = 0
    for page_no, page_lines in enumerate(pages, start=1):
        page_lines = _remove_boilerplate(page_lines, boilerplate)
        if sum(len(line.text) for line in page_lines) >= config.MIN_CHARS_PER_PAGE:
            pages_with_text += 1
        if _is_toc_page(page_lines):
            page_lines = []  # vẫn áp dụng bookmark của trang bên dưới
        builder.add_page(page_no, page_lines, toc.get(page_no, []), use_toc)

    quality = pages_with_text / page_count if page_count else 0.0
    return ExtractionResult(words=builder.words, headings=builder.headings, page_count=page_count,
                            quality=round(quality, 4), page_labels=labels, page_sizes=sizes)
