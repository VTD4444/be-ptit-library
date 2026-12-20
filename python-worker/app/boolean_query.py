"""
Mô hình truy vấn Boolean (Lecture 8): AND, OR, NOT, cụm từ chính xác "..." (các token phải liền kề) và ngoặc đơn.
Hai từ đứng cạnh nhau không có toán tử => AND ngầm định.

  expr     := and_expr (OR and_expr)*
  and_expr := not_expr ((AND)? not_expr)*
  not_expr := NOT not_expr | atom
  atom     := "phrase" | words | ( expr )

Truy vấn không có toán tử/ngoặc kép (câu hỏi, đoạn văn) => không lọc Boolean, chỉ xếp hạng TF-IDF.
Theo Lecture 8 phần "hybrid retrieval": Boolean dùng để LỌC tài liệu, TF-IDF + cosine dùng để XẾP HẠNG.
"""
import re
from dataclasses import dataclass, field

from app.synonyms import canonical_terms
from app.text_preprocess import preprocess

OPERATORS = {"AND", "OR", "NOT"}
# Mỗi lần khớp đúng một nhóm: "cụm từ" | ( | ) | từ
LEXER_RE = re.compile(r'"([^"]*)"|(\()|(\))|([^\s()"]+)')


# ---------------------------------------------------------------- Cây truy vấn

@dataclass
class Terms:
    terms: list[str]  # AND của các từ (đã tiền xử lý + đồng nghĩa); rỗng => không ràng buộc


@dataclass
class Phrase:
    terms: list[str]  # các token phải liền kề theo đúng thứ tự


@dataclass
class And:
    left: object
    right: object


@dataclass
class Or:
    left: object
    right: object


@dataclass
class Not:
    operand: object


@dataclass
class ParsedQuery:
    tree: object | None  # None => không lọc Boolean
    ranking_text: str  # phần khẳng định của truy vấn, dùng để xếp hạng TF-IDF
    highlight: list[list[str]] = field(default_factory=list)  # chuỗi term cần định vị (1 phần tử = từ đơn)


# ---------------------------------------------------------------- Phân tích

def _canonical_terms(text: str) -> list[str]:
    return canonical_terms(preprocess(text))


def _lex(query: str) -> list[tuple[str, str]]:
    """Truy vấn -> danh sách (loại, giá trị); loại là "(", ")", "op", "word" hoặc "phrase"."""
    lexemes: list[tuple[str, str]] = []
    for phrase, left_paren, right_paren, word in LEXER_RE.findall(query):
        if left_paren:
            lexemes.append(("(", left_paren))
        elif right_paren:
            lexemes.append((")", right_paren))
        elif word in OPERATORS:
            lexemes.append(("op", word))
        elif word:
            lexemes.append(("word", word))
        else:
            lexemes.append(("phrase", phrase))
    return lexemes


class _Parser:
    """
    Phân tích đệ quy xuống theo văn phạm ở đầu file.
    Đồng thời gom các phần KHẲNG ĐỊNH (không nằm dưới NOT) để xếp hạng và tô sáng.
    """

    def __init__(self, lexemes: list[tuple[str, str]]):
        self.lexemes = lexemes
        self.pos = 0
        self.positive_texts: list[str] = []
        self.highlight: list[list[str]] = []

    def has_more(self) -> bool:
        return self.pos < len(self.lexemes)

    def peek(self, kind: str, value: str | None = None) -> bool:
        if not self.has_more():
            return False
        current_kind, current_value = self.lexemes[self.pos]
        return current_kind == kind and (value is None or current_value == value)

    def parse_query(self):
        tree = self.parse_expr(False)
        # Phần còn lại sau ")" thừa: bỏ ")" và AND với phần tiếp theo
        while self.has_more():
            if self.peek(")"):
                self.pos += 1
                continue
            tree = And(tree, self.parse_expr(False))
        return tree

    def parse_expr(self, negated: bool):
        node = self.parse_and(negated)
        while self.peek("op", "OR"):
            self.pos += 1
            node = Or(node, self.parse_and(negated))
        return node

    def parse_and(self, negated: bool):
        node = self.parse_not(negated)
        while self.has_more() and not self.peek(")") and not self.peek("op", "OR"):
            if self.peek("op", "AND"):
                self.pos += 1  # AND tường minh; không có thì là AND ngầm định
            node = And(node, self.parse_not(negated))
        return node

    def parse_not(self, negated: bool):
        if self.peek("op", "NOT"):
            self.pos += 1
            return Not(self.parse_not(not negated))
        return self.parse_atom(negated)

    def parse_atom(self, negated: bool):
        if not self.has_more():
            return Terms([])
        kind, value = self.lexemes[self.pos]

        if kind == "(":
            self.pos += 1
            node = self.parse_expr(negated)
            if self.peek(")"):
                self.pos += 1
            return node

        if kind == "phrase":
            self.pos += 1
            terms = _canonical_terms(value)
            if not negated and terms:
                self.positive_texts.append(value)
                self.highlight.append(terms)
            return Phrase(terms)

        if kind == "word":
            # Gom các từ liền nhau thành một nhóm AND
            words = []
            while self.peek("word"):
                words.append(self.lexemes[self.pos][1])
                self.pos += 1
            text = " ".join(words)
            terms = _canonical_terms(text)
            if not negated and terms:
                self.positive_texts.append(text)
                self.highlight.extend([term] for term in terms)
            return Terms(terms)

        # Toán tử đặt sai chỗ (vd: "AND" ở đầu, ")" thừa): bỏ qua
        self.pos += 1
        return Terms([])


def parse(query: str) -> ParsedQuery:
    lexemes = _lex(query)

    is_boolean = any(kind in ("op", "phrase", "(") for kind, _ in lexemes)
    if not is_boolean:
        # Câu hỏi / đoạn văn: chỉ xếp hạng, tô sáng từng từ (không trùng lặp)
        terms = _canonical_terms(query)
        return ParsedQuery(None, query, [[term] for term in dict.fromkeys(terms)])

    parser = _Parser(lexemes)
    tree = parser.parse_query()
    return ParsedQuery(tree, " ".join(parser.positive_texts), parser.highlight)
