"""
Gom đồng nghĩa về một từ đại diện (Lecture 8: "Find synonyms, choose a representative word").

Từ điển đọc từ SYNONYMS_FILE, mỗi dòng viết tự nhiên:   đại diện: biến thể 1, biến thể 2
Cả hai vế được tiền xử lý bằng đúng pipeline (tách từ pyvi...) thành CHUỖI token, vì tiếng Việt một khái niệm
thường là nhiều token ("cơ sở dữ liệu" -> cơ_sở + dữ_liệu). Phép thay thế làm trên chuỗi token, mỗi token mới
vẫn trỏ về khoảng token gốc để định vị. Sửa tệp xong cần lập chỉ mục lại.
"""
import logging
from functools import lru_cache

from app import config

log = logging.getLogger(__name__)

# (chuỗi token biến thể, chuỗi token đại diện)
Rule = tuple[tuple[str, ...], tuple[str, ...]]


@lru_cache(maxsize=1)
def synonym_rules() -> list[Rule]:
    from app.text_preprocess import preprocess  # import trong hàm để tránh import vòng

    rules: list[Rule] = []
    try:
        lines = config.SYNONYMS_FILE.read_text(encoding="utf-8").splitlines()
    except FileNotFoundError:
        log.warning("Khong tim thay tu dien dong nghia %s", config.SYNONYMS_FILE)
        return rules

    for line in lines:
        line = line.split("#", 1)[0].strip()  # bỏ chú thích
        if ":" not in line:
            continue
        representative, variants = line.split(":", 1)
        target = tuple(preprocess(representative))
        if not target:
            continue
        for variant in variants.split(","):
            source = tuple(preprocess(variant))
            if source and source != target:
                rules.append((source, target))

    # Ưu tiên biến thể dài nhất khi nhiều quy tắc cùng khớp
    rules.sort(key=lambda rule: len(rule[0]), reverse=True)
    return rules


def canonical_sequence(terms: list[str]) -> list[tuple[str, int, int]]:
    """
    Chuỗi token -> chuỗi token đã gom đồng nghĩa, mỗi phần tử là (term, token_đầu, token_cuối) trỏ về chuỗi gốc.
    Vd: ["csdl", "quan_hệ"] -> [("cơ_sở", 0, 0), ("dữ_liệu", 0, 0), ("quan_hệ", 1, 1)]
    """
    rules = synonym_rules()
    result: list[tuple[str, int, int]] = []
    i = 0
    while i < len(terms):
        for source, target in rules:
            n = len(source)
            if tuple(terms[i:i + n]) == source:
                # Khớp quy tắc: thay n token gốc bằng chuỗi đại diện
                result.extend((term, i, i + n - 1) for term in target)
                i += n
                break
        else:
            # Không khớp quy tắc nào: giữ nguyên token
            result.append((terms[i], i, i))
            i += 1
    return result


def canonical_terms(terms: list[str]) -> list[str]:
    """Như canonical_sequence nhưng chỉ lấy term."""
    return [term for term, _, _ in canonical_sequence(terms)]
