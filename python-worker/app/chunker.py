"""
Chia dòng từ của tài liệu thành các chunk (XLVB mục 1.2: mỗi chunk là một văn bản của mô hình TF-IDF).
"""
import bisect
from dataclasses import dataclass

from app.pdf_extract import Heading, Word

# Đoạn quá ngắn (vd: chỉ có dòng tiêu đề) được gộp vào đoạn kế tiếp thay vì tạo chunk riêng
MIN_RUN_WORDS = 20


@dataclass
class Chunk:
    index: int
    start: int  # vị trí từ gốc đầu tiên (bao gồm)
    end: int  # vị trí từ gốc kết thúc (không bao gồm)
    page_number: int
    page_end: int
    chapter: str | None
    section: str | None
    text: str

    @property
    def token_count(self) -> int:
        return self.end - self.start


def chunk_words(words: list[Word], headings: list[Heading], chunk_size: int, overlap: int) -> list[Chunk]:
    """
    Chia dòng từ thành các khoảng [start, end) bằng cửa sổ trượt (chunk_size, overlap).

    Chunk không vắt qua ranh giới chương/mục. Các chunk kề nhau gối lên nhau `overlap` từ và đều tham chiếu
    cùng một vị trí từ gốc, nên khi tìm kiếm có thể gộp lại thành một đoạn thống nhất.
    """
    if not words:
        return []
    chunk_size = max(chunk_size, 10)
    overlap = min(max(overlap, 0), chunk_size // 2)
    step = chunk_size - overlap

    # "Run" = khoảng từ liên tiếp có cùng (chương, mục); ranh giới là vị trí bắt đầu các tiêu đề
    boundaries = sorted({0, len(words), *(h.start for h in headings if 0 < h.start < len(words))})
    runs = list(zip(boundaries, boundaries[1:]))
    heading_starts = [h.start for h in headings]

    def heading_at(position: int) -> tuple[str | None, str | None]:
        i = bisect.bisect_right(heading_starts, position) - 1
        return (headings[i].chapter, headings[i].section) if i >= 0 else (None, None)

    chunks: list[Chunk] = []
    carry_start: int | None = None  # đầu của run quá ngắn đang chờ gộp vào run sau
    for run_no, (run_start, run_end) in enumerate(runs):
        start = carry_start if carry_start is not None else run_start
        carry_start = None
        is_last_run = run_no == len(runs) - 1
        if run_end - start < MIN_RUN_WORDS and not is_last_run:
            carry_start = start
            continue

        chapter, section = heading_at(run_start)
        for offset in range(start, run_end, step):
            end = min(offset + chunk_size, run_end)
            # Phần đuôi chỉ toàn là vùng gối của chunk trước thì bỏ
            if offset > start and end - offset <= overlap:
                break
            pages = [word.page for word in words[offset:end]]
            chunks.append(Chunk(
                index=len(chunks),
                start=offset,
                end=end,
                page_number=min(pages),
                page_end=max(pages),
                chapter=chapter,
                section=section,
                text=" ".join(word.text for word in words[offset:end]),
            ))
    return chunks
