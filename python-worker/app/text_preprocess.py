"""
Tiền xử lý văn bản (XLVB mục 1.3, Lecture 8 "Text Preprocessing Pipeline"), điều chỉnh cho tiếng Việt.

- Tách từ bằng pyvi: tiếng Việt viết cách theo âm tiết, một từ thường gồm nhiều âm tiết ("học máy" -> "học_máy").
- Mỗi token giữ khoảng từ gốc [start, end] trong dòng từ của tài liệu để định vị chính xác (positional index).
- Chuẩn hoá dạng từ (lemma) chỉ cho từ tiếng Anh xen lẫn; tiếng Việt không biến hình.
- Đồng nghĩa được gom ở bước sinh đặc trưng (ngrams), nên sửa từ điển đồng nghĩa chỉ cần lập chỉ mục lại,
  không phải bóc tách lại PDF.

Dùng CHUNG cho cả lúc lập chỉ mục lẫn lúc xử lý truy vấn.
"""
import re
import unicodedata
from dataclasses import dataclass
from functools import lru_cache

import simplemma
from pyvi import ViTokenizer

from app.stopwords import STOPWORDS
from app.synonyms import canonical_terms

# Một âm tiết = dãy chữ cái liên tiếp (bỏ chữ số, dấu câu, ký tự đặc biệt)
LETTERS_RE = re.compile(r"[^\W\d_]+")
ASCII_RE = re.compile(r"^[a-z]+$")


@dataclass(frozen=True)
class Token:
    term: str
    start: int  # chỉ số từ gốc đầu tiên (bao gồm)
    end: int  # chỉ số từ gốc cuối cùng (bao gồm)


@lru_cache(maxsize=100_000)
def _lemmatize(syllable: str) -> str:
    """Chuẩn hoá dạng từ, chỉ cho từ tiếng Anh (vd: "networks" -> "network")."""
    if ASCII_RE.match(syllable):
        return simplemma.lemmatize(syllable, lang="en").lower()
    return syllable


def _split_syllables(words: list[str]) -> tuple[list[str], list[int]]:
    """
    Tách các từ gốc thành âm tiết chỉ gồm chữ cái ("nơ-ron" -> "nơ", "ron").
    Trả về (danh sách âm tiết, chỉ số từ gốc chứa từng âm tiết).
    """
    syllables: list[str] = []
    owners: list[int] = []
    for word_index, word in enumerate(words):
        for syllable in LETTERS_RE.findall(unicodedata.normalize("NFC", word)):
            syllables.append(syllable)
            owners.append(word_index)
    return syllables, owners


def _group_sizes(syllables: list[str]) -> list[int]:
    """Số âm tiết của từng từ do pyvi gom lại. pyvi tách lệch thì coi mỗi âm tiết là một từ."""
    groups = ViTokenizer.tokenize(" ".join(syllables)).split()
    sizes = [len(group.split("_")) for group in groups]
    if sum(sizes) != len(syllables):
        sizes = [1] * len(syllables)
    return sizes


def tokenize_words(words: list[str]) -> list[Token]:
    """
    Danh sách từ gốc (như trong văn bản, còn dấu câu) -> token đã tiền xử lý kèm vị trí từ gốc.
    Nên gọi theo từng câu để pyvi có ngữ cảnh.
    """
    syllables, owners = _split_syllables(words)
    if not syllables:
        return []

    tokens: list[Token] = []
    first = 0  # vị trí âm tiết đầu của từ đang xét
    for size in _group_sizes(syllables):
        last = first + size - 1
        parts = [syllable.lower() for syllable in syllables[first:last + 1]]
        start, end = owners[first], owners[last]
        first = last + 1

        # Bỏ từ dừng (so trên dạng chữ thường, trước khi lemma)
        if "_".join(parts) in STOPWORDS:
            continue
        term = "_".join(_lemmatize(part) for part in parts)
        tokens.append(Token(term, start, end))
    return tokens


def preprocess(text: str) -> list[str]:
    """Văn bản -> danh sách từ gốc (chưa áp dụng đồng nghĩa)."""
    return [token.term for token in tokenize_words(text.split())]


def ngrams(tokens: list[str]) -> list[str]:
    """Từ gốc -> đặc trưng unigram + bigram, sau khi gom đồng nghĩa về từ đại diện."""
    terms = canonical_terms(tokens)
    bigrams = [f"{left} {right}" for left, right in zip(terms, terms[1:])]
    return terms + bigrams


def analyze(text: str) -> list[str]:
    """Văn bản -> đặc trưng TF-IDF (dùng cho cả văn bản lẫn truy vấn)."""
    return ngrams(preprocess(text))
