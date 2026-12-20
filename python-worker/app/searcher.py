"""
Tìm kiếm nội dung:
  1. Phân tích truy vấn (boolean_query): Boolean -> LỌC tài liệu trên inverted file (Lecture 8).
  2. Xếp hạng chunk bằng TF-IDF + cosine (XLVB mục 1.9).
  3. Thống nhất chunk: các chunk gối nhau (overlap) cùng khớp sẽ trùng nội dung/vị trí, nên gộp các khoảng
     [start, end) chồng lên nhau của cùng bản số thành MỘT đoạn; điểm đoạn = max điểm chunk.
  4. Định vị: dùng positional index tìm chính xác các từ/cụm từ khớp trong đoạn -> trang, đoạn, câu,
     vị trí từ và toạ độ để highlight.

Chế độ xếp hạng (bước 2): tfidf | vector (cosine embedding) | hybrid (gộp hai luồng bằng RRF).
Truy vấn Boolean luôn dùng tfidf vì vector không hiểu NOT và "cụm từ".
"""
import logging
import re
from dataclasses import dataclass, field

from app import config, copy_store, embedder
from app.boolean_query import And, Not, Or, ParsedQuery, Phrase, Terms, parse
from app.db import pool
from app.synonyms import canonical_sequence, canonical_terms
from app.tfidf_index import TfidfIndex

log = logging.getLogger(__name__)

LETTERS_RE = re.compile(r"[^\W\d_]+")

# (hàng chunk trong TfidfIndex, điểm)
Hit = tuple[int, float]


@dataclass
class Location:
    page: int
    printed_page_label: str | None
    paragraph: int
    sentence: int
    word_start: int
    word_end: int  # bao gồm
    text: str
    rects: list[list[float]]  # [x0, y0, x1, y1] theo đơn vị điểm PDF, gốc trên-trái của trang
    page_width: float
    page_height: float


@dataclass
class Passage:
    document_id: str
    digital_copy_id: str
    chunk_ids: list[str]
    score: float
    word_start: int | None  # None: bản số chưa có dữ liệu vị trí
    word_end: int | None  # không bao gồm
    page_start: int | None
    page_end: int | None
    chapter: str | None
    section: str | None
    snippet: str
    locations: list[Location] = field(default_factory=list)
    highlight_terms: list[str] = field(default_factory=list)


# ---------------------------------------------------------------- Lọc Boolean (Lecture 8)

def _has_sequence(terms: list[str], sequence: list[str]) -> bool:
    """terms có chứa sequence liền kề, đúng thứ tự."""
    n = len(sequence)
    return any(terms[i:i + n] == sequence for i in range(len(terms) - n + 1))


def _evaluate(node, index: TfidfIndex, universe: set[int]) -> set[int]:
    """Tập bản số thoả cây truy vấn, trong phạm vi universe."""
    if isinstance(node, Terms):
        if not node.terms:
            return set(universe)
        # Tối ưu Lecture 8: giao từ danh sách postings ngắn nhất
        postings = sorted((index.postings(term) for term in dict.fromkeys(node.terms)), key=len)
        result = postings[0]
        for posting in postings[1:]:
            result = result & posting
        return result & universe

    if isinstance(node, Phrase):
        if not node.terms:
            return set(universe)
        candidates = _evaluate(Terms(node.terms), index, universe)
        if len(node.terms) == 1:
            return candidates
        # Ràng buộc vị trí: các token phải liền kề đúng thứ tự
        matched = set()
        for copy_idx in candidates:
            data = copy_store.load(index.copies[copy_idx]["copyId"])
            if data is not None and _has_sequence(canonical_terms(data.terms), node.terms):
                matched.add(copy_idx)
        return matched

    if isinstance(node, And):
        left = _evaluate(node.left, index, universe)
        if not left:
            return set()
        # Vế phải chỉ cần xét trong kết quả vế trái
        return left & _evaluate(node.right, index, left)

    if isinstance(node, Or):
        return _evaluate(node.left, index, universe) | _evaluate(node.right, index, universe)

    if isinstance(node, Not):
        # NOT: phần bù trên toàn bộ phạm vi
        return universe - _evaluate(node.operand, index, universe)

    return set(universe)


# ---------------------------------------------------------------- Định vị

def _find_spans(data: copy_store.CopyData, start: int, end: int, highlight: list[list[str]]) -> list[tuple[int, int]]:
    """Các khoảng từ gốc [a, b] (bao gồm) khớp từ/cụm từ cần tô sáng, trong đoạn [start, end)."""
    token_ids = list(data.token_range(start, end))
    # Gom đồng nghĩa trên chuỗi token của đoạn; mỗi term mới trỏ về khoảng token gốc
    sequence = canonical_sequence([data.terms[t] for t in token_ids])
    terms = [term for term, _, _ in sequence]
    singles = {seq[0] for seq in highlight if len(seq) == 1}
    phrases = [seq for seq in highlight if len(seq) > 1]

    def word_span(first: int, last: int) -> tuple[int, int]:
        """Vị trí term first..last trong sequence -> khoảng từ gốc."""
        first_token = token_ids[sequence[first][1]]
        last_token = token_ids[sequence[last][2]]
        return data.token_starts[first_token], data.token_ends[last_token]

    spans: list[tuple[int, int]] = []
    for i in range(len(sequence)):
        if terms[i] in singles:
            spans.append(word_span(i, i))
        for phrase in phrases:
            if terms[i:i + len(phrase)] == phrase:
                spans.append(word_span(i, i + len(phrase) - 1))

    # Gộp các vùng liền kề / chồng nhau TRONG CÙNG MỘT CÂU (vd: "mạng" + "nơ ron" -> một vùng highlight)
    merged: list[list[int]] = []
    for a, b in sorted(spans):
        if merged:
            last = merged[-1]
            touches = a <= last[1] + 1
            same_sentence = data.sentences[a] == data.sentences[last[1]]
            if touches and same_sentence:
                last[1] = max(last[1], b)
                continue
        merged.append([a, b])
    return [(a, b) for a, b in merged]


def _locations(data: copy_store.CopyData, spans: list[tuple[int, int]], limit: int) -> list[Location]:
    """Khoảng từ gốc -> vị trí trên trang; tối đa limit vị trí."""
    locations: list[Location] = []
    for a, b in spans:
        # Tách vùng vắt qua trang thành từng vị trí riêng trên mỗi trang
        segment_start = a
        for w in range(a, b + 1):
            is_segment_end = w == b or data.pages[w + 1] != data.pages[w]
            if is_segment_end:
                locations.append(_location(data, segment_start, w))
                segment_start = w + 1
                if len(locations) >= limit:
                    return locations
    return locations


def _location(data: copy_store.CopyData, a: int, b: int) -> Location:
    """Vị trí của các từ a..b (cùng một trang)."""
    # Gộp toạ độ các từ trên cùng một dòng thành một hình chữ nhật
    rects: list[list[float]] = []
    current_line = None
    for w in range(a, b + 1):
        x0, y0, x1, y1 = data.bboxes[w]
        if data.lines[w] == current_line:
            r = rects[-1]
            rects[-1] = [min(r[0], x0), min(r[1], y0), max(r[2], x1), max(r[3], y1)]
        else:
            rects.append([x0, y0, x1, y1])
            current_line = data.lines[w]

    page = data.pages[a]
    width, height = data.page_sizes[page - 1]
    return Location(
        page=page,
        printed_page_label=data.page_labels.get(page),
        paragraph=data.paragraphs[a],
        sentence=data.sentences[a],
        word_start=a,
        word_end=b,
        text=" ".join(data.words[a:b + 1]),
        rects=rects,
        page_width=width,
        page_height=height,
    )


def _snippet(data: copy_store.CopyData, start: int, end: int, locations: list[Location]) -> str:
    """Trích đoạn SNIPPET_WORDS từ quanh cụm vị trí khớp dày nhất trong đoạn [start, end)."""
    window = config.SNIPPET_WORDS

    # Neo = vị trí khớp mà cửa sổ bắt đầu từ đó chứa nhiều vị trí khớp nhất
    positions = sorted(loc.word_start for loc in locations)
    anchor = start
    best = 0
    for i, p in enumerate(positions):
        count = sum(1 for q in positions[i:] if q < p + window)
        if count > best:
            best, anchor = count, p

    # Cửa sổ bắt đầu hơi trước neo một chút, không vượt ra ngoài đoạn
    s = max(start, anchor - window // 5)
    e = min(end, s + window)
    s = max(start, e - window)
    text = " ".join(data.words[s:e])
    prefix = "… " if s > start else ""
    suffix = " …" if e < end else ""
    return prefix + text + suffix


# ---------------------------------------------------------------- Gộp chunk thành đoạn

def _fallback_passages(index: TfidfIndex, rows: list[Hit]) -> list[Passage]:
    """Chunk của bản số chưa có dữ liệu vị trí: lấy thông tin từ DB, không định vị được từng từ."""
    chunk_ids = [index.chunk_ids[row] for row, _ in rows]
    with pool.connection() as conn:
        records = conn.execute(
            """SELECT id::text, page_number, page_end, chapter, section, chunk_text
               FROM public.search_document_chunks WHERE id = ANY(%s::uuid[])""",
            (chunk_ids,),
        ).fetchall()
    details = {record[0]: record[1:] for record in records}

    passages = []
    for row, score in rows:
        chunk_id = index.chunk_ids[row]
        if chunk_id not in details:
            continue
        page, page_end, chapter, section, text = details[chunk_id]
        copy = index.copies[index.chunk_copy[row]]
        words = (text or "").split()
        snippet = " ".join(words[:config.SNIPPET_WORDS]) + (" …" if len(words) > config.SNIPPET_WORDS else "")
        passages.append(Passage(copy["documentId"], copy["copyId"], [chunk_id], score, None, None,
                                page, page_end, chapter, section, snippet))
    return passages


def _merge_overlapping(intervals: list[tuple[int, int, float, str]]) -> list[list]:
    """
    Gộp các chunk gối nhau: khoảng [start, end) chồng lên nhau => cùng một đoạn văn bản.
    Vào: (start, end, score, chunk_id). Ra: [start, end, max score, [chunk_id...]].
    """
    groups: list[list] = []
    for start, end, score, chunk_id in sorted(intervals):
        if groups and start < groups[-1][1]:
            group = groups[-1]
            group[1] = max(group[1], end)
            group[2] = max(group[2], score)
            group[3].append(chunk_id)
        else:
            groups.append([start, end, score, [chunk_id]])
    return groups


def _unify(index: TfidfIndex, hits: list[Hit]) -> list[Passage]:
    """Chunk khớp -> đoạn văn bản (đã gộp chunk gối nhau của cùng bản số)."""
    hits_by_copy: dict[int, list[Hit]] = {}
    for row, score in hits:
        hits_by_copy.setdefault(int(index.chunk_copy[row]), []).append((row, score))

    passages: list[Passage] = []
    for copy_idx, rows in hits_by_copy.items():
        copy = index.copies[copy_idx]
        data = copy_store.load(copy["copyId"])
        positions = {cid: i for i, cid in enumerate(data.chunk_ids)} if data else {}

        # Tách chunk có dữ liệu vị trí (gộp được) và chunk không có (lấy từ DB)
        intervals = []
        missing = []
        for row, score in rows:
            i = positions.get(index.chunk_ids[row])
            if i is None:
                missing.append((row, score))
            else:
                intervals.append((data.chunk_starts[i], data.chunk_ends[i], score, index.chunk_ids[row]))
        if missing:
            passages.extend(_fallback_passages(index, missing))

        for start, end, score, chunk_ids in _merge_overlapping(intervals):
            chapter, section = data.heading_at(start)
            passages.append(Passage(copy["documentId"], copy["copyId"], chunk_ids, score, start, end,
                                    data.pages[start], data.pages[end - 1], chapter, section, ""))
    return passages


# ---------------------------------------------------------------- Xếp hạng chunk

def reciprocal_rank_fusion(rankings: list[list[Hit]], k: int) -> list[Hit]:
    """
    RRF: điểm chunk = tổng 1 / (k + hạng) trên các luồng. Chỉ dùng thứ hạng nên không cần đưa cosine TF-IDF và
    cosine embedding về cùng thang. Chia cho điểm tối đa để kết quả nằm trong [0, 1] như các chế độ khác.
    """
    scores: dict[int, float] = {}
    for ranking in rankings:
        for rank, (row, _) in enumerate(ranking, start=1):
            scores[row] = scores.get(row, 0.0) + 1 / (k + rank)
    best_possible = len(rankings) / (k + 1)
    normalized = ((row, score / best_possible) for row, score in scores.items())
    return sorted(normalized, key=lambda hit: -hit[1])


def _vector_hits(index: TfidfIndex, text: str, allowed: set[int] | None) -> list[Hit]:
    copy_ids = [index.copies[i]["copyId"] for i in allowed] if allowed is not None else None
    hits = embedder.search(text, config.HYBRID_CANDIDATE_CHUNKS, copy_ids)
    # Chunk ngoài mô hình đang dùng (chưa lập chỉ mục lại) thì không gộp và định vị được
    return [(index.chunk_rows[chunk_id], score) for chunk_id, score in hits
            if chunk_id in index.chunk_rows and score >= config.VECTOR_MIN_SCORE]


def _rank_chunks(index: TfidfIndex, text: str, allowed: set[int] | None, min_score: float,
                 mode: str) -> tuple[list[Hit], str]:
    """Trả về (hàng chunk, điểm) giảm dần và chế độ thực sự đã dùng."""
    tfidf_hits: list[Hit] = []
    if mode != "vector":
        candidates = index.search_chunks(text, config.SEARCH_CANDIDATE_CHUNKS, allowed)
        tfidf_hits = [(row, score) for row, score in candidates if score >= min_score]
    if mode == "tfidf":
        return tfidf_hits, mode

    try:
        vector_hits = _vector_hits(index, text, allowed)
    except Exception as ex:  # noqa: BLE001 - hybrid vẫn trả được kết quả TF-IDF khi model hoặc DB lỗi
        if mode == "vector":
            raise
        log.warning("Khong tim duoc bang vector, chi dung TF-IDF: %s", ex)
        return tfidf_hits, "tfidf"
    if mode == "vector":
        return vector_hits, mode

    fused = reciprocal_rank_fusion([tfidf_hits[:config.HYBRID_CANDIDATE_CHUNKS], vector_hits], config.RRF_K)
    return fused, mode


# ---------------------------------------------------------------- Tìm kiếm

def _locate(passage: Passage, highlight: list[list[str]], max_locations: int, mode: str) -> None:
    """Điền vị trí khớp, chương/mục, trích đoạn và từ tô sáng cho đoạn có dữ liệu vị trí."""
    data = copy_store.load(passage.digital_copy_id)
    spans = _find_spans(data, passage.word_start, passage.word_end, highlight)
    term_locations = _locations(data, spans, max_locations)

    if term_locations:
        passage.locations = term_locations
    elif mode != "tfidf":
        # Khớp theo nghĩa có thể không chứa từ nào của truy vấn: trả về vị trí cả đoạn để vẫn tô được trên trang
        whole_passage = [(passage.word_start, passage.word_end - 1)]
        passage.locations = _locations(data, whole_passage, max_locations)
    else:
        passage.locations = []

    if passage.locations:
        # Chương/mục theo vị trí khớp đầu tiên (đoạn có thể bắt đầu ngay trước tiêu đề mục)
        passage.chapter, passage.section = data.heading_at(passage.locations[0].word_start)
    passage.snippet = _snippet(data, passage.word_start, passage.word_end, term_locations)
    passage.highlight_terms = sorted({syllable.lower() for loc in term_locations
                                      for syllable in LETTERS_RE.findall(loc.text)})


def search(index: TfidfIndex, query: str, limit: int, best_per_document: bool,
           document_ids: set[str] | None, min_score: float, max_locations: int,
           mode: str | None = None) -> tuple[list[Passage], ParsedQuery, str]:
    """Trả về (các đoạn khớp, truy vấn đã phân tích, chế độ thực sự đã dùng)."""
    mode = mode or config.SEARCH_MODE
    parsed = parse(query)

    # Phạm vi bản số được phép: theo document_ids, rồi lọc tiếp bằng Boolean
    allowed = index.copies_of_documents(document_ids) if document_ids is not None else None
    if parsed.tree is not None:
        mode = "tfidf"
        universe = allowed if allowed is not None else set(range(len(index.copies)))
        allowed = _evaluate(parsed.tree, index, universe)
    if not parsed.ranking_text.strip() or (allowed is not None and not allowed):
        return [], parsed, mode

    hits, mode = _rank_chunks(index, parsed.ranking_text, allowed, min_score, mode)
    passages = sorted(_unify(index, hits), key=lambda p: p.score, reverse=True)

    results: list[Passage] = []
    seen_documents: set[str] = set()
    for passage in passages:
        if best_per_document and passage.document_id in seen_documents:
            continue
        seen_documents.add(passage.document_id)
        if passage.word_start is not None:
            _locate(passage, parsed.highlight, max_locations, mode)
        results.append(passage)
        if len(results) >= limit:
            break
    return results, parsed, mode
