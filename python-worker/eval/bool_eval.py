"""
Đánh giá truy vấn Boolean (AND, OR, NOT, "cụm từ", ngoặc) của /api/search.

Hai phần:
  1. Đúng đắn (set-based, như đánh giá mô hình Boolean trong IR): tập tài liệu hệ thống trả về so với tập đáp án
     tính độc lập từ văn bản gốc (data/eval_text, tải từ search_document_chunks). Chỉ số: Precision, Recall, F1
     của tập, tỷ lệ khớp tuyệt đối.
  2. Xếp hạng trong tập lọc (chủ đề R*, gắn với chủ đề bộ v3): nDCG@10, P@10 trên qrels v3 (+ nhãn bổ sung
     BOOL_EXTRA cho tài liệu chưa chấm), so với truy vấn tự do TF-IDF của chủ đề gốc chạy trên cùng phạm vi.

Phạm vi: chỉ các tài liệu có dữ liệu vị trí (positional index) ở data/copies, liệt kê trong v3/positional_docs.json.
Mỗi truy vấn gửi kèm documentIds = phạm vi này; đáp án và NOT cũng tính trên phạm vi này.
Lập lại danh sách: python -m eval.bool_eval scope

Ngữ nghĩa đáp án (oracle), viết độc lập với app/boolean_query.py:
  - văn bản và truy vấn được chuẩn hoá: NFC, chữ thường, chỉ giữ âm tiết chữ cái (giống lúc tải văn bản);
  - từ không ngoặc kép = một vế AND riêng; "cụm từ" = các âm tiết liên tiếp đúng thứ tự;
  - đồng nghĩa theo app/synonyms.txt (thiết kế của hệ thống); từ tiếng Anh khớp cả dạng số ít/số nhiều;
  - toán tử AND/OR/NOT viết hoa; NOT một mình = phần bù trên toàn kho.

Lệnh (chạy từ python-worker):
  python -m eval.bool_eval scope    # ghi v3/positional_docs.json từ data/copies hiện có
  python -m eval.bool_eval run      # gọi worker, lưu out/bool_runs.json
  python -m eval.bool_eval score    # tính chỉ số, ghi out/bool_report.md, out/bool_per_topic.tsv
"""
import json
import re
import sys
import time
import unicodedata
import urllib.error
import urllib.request

import ir_measures
from ir_measures import P, Judged, nDCG

from eval.ir_eval import OUT, ROOT, WORKER, load_qrels, titles
from eval.ir_eval import topics as base_topics

TOPICS = ROOT / "bool_topics.jsonl"
TEXT_DIR = ROOT.parent.parent / "data" / "eval_text"
SYNONYMS = ROOT.parent.parent / "app" / "synonyms.txt"
RUNS = OUT / "bool_runs.json"
SCOPE = ROOT / "positional_docs.json"
DATA = ROOT.parent.parent / "data"
LIMIT = 200
SYLLABLE_RE = re.compile(r"[^\W\d_]+")
LEXER_RE = re.compile(r'"([^"]*)"|(\()|(\))|([^\s()"]+)')


def topics() -> list[dict]:
    return [json.loads(x) for x in TOPICS.read_text(encoding="utf-8").splitlines() if x.strip()]


def judgments():
    """Nhãn bổ sung của bộ đang đánh giá (ROOT/bool_judgments.py: CAUSES, BOOL_EXTRA)."""
    import importlib.util
    spec = importlib.util.spec_from_file_location("bool_judgments", ROOT / "bool_judgments.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def norm(text: str) -> str:
    """NFC, chữ thường, chỉ giữ âm tiết chữ cái, nối bằng một dấu cách."""
    return " ".join(SYLLABLE_RE.findall(unicodedata.normalize("NFC", text).lower()))


# ---------------------------------------------------------------- Đáp án (oracle)

def synonym_groups() -> list[list[str]]:
    """Mỗi dòng của synonyms.txt -> [đại diện, biến thể...] đã chuẩn hoá."""
    groups = []
    for line in SYNONYMS.read_text(encoding="utf-8").splitlines():
        line = line.split("#", 1)[0].strip()
        if ":" in line:
            representative, variants = line.split(":", 1)
            groups.append([norm(representative)] + [norm(v) for v in variants.split(",") if norm(v)])
    return groups


def english_forms(word: str) -> set[str]:
    """Dạng số ít/số nhiều của từ tiếng Anh (từ tiếng Việt giữ nguyên)."""
    if not word.isascii():
        return {word}
    forms = {word, word + "s", word + "es"}
    if len(word) >= 5 and word.endswith("es"):  # từ ngắn như "dfs", "bfs" là viết tắt, không phải số nhiều
        forms.add(word[:-2])
    if len(word) >= 5 and word.endswith("s") and not word.endswith("ss"):
        forms.add(word[:-1])
    return forms


class Oracle:
    """Tính tập tài liệu đúng của truy vấn Boolean bằng tìm chuỗi trực tiếp trên văn bản gốc."""

    def __init__(self):
        # Văn bản mỗi tài liệu được bao bởi dấu cách để tìm " cụm từ " không khớp giữa chừng một âm tiết
        self.docs = {d: " " + (TEXT_DIR / f"{d}.txt").read_text(encoding="utf-8").replace("\n", " \n ") + " "
                     for d in scope()}
        self.universe = set(self.docs)
        self.groups = synonym_groups()
        self.cache: dict[str, set[str]] = {}

    def variants(self, phrase: str) -> set[str]:
        """Các cách viết tương đương của cụm: đồng nghĩa + dạng số ít/số nhiều tiếng Anh."""
        out = english_forms(phrase) if " " not in phrase else {phrase}  # dạng gốc trước, rồi mới đồng nghĩa
        for group in self.groups:  # thay một thành viên nhóm đồng nghĩa bằng các thành viên khác
            for member in group:
                for base in list(out):
                    if f" {member} " in f" {base} ":
                        out |= {f" {base} ".replace(f" {member} ", f" {other} ").strip() for other in group}
        result = set()
        for variant in out:
            words = variant.split()
            if len(words) == 1:
                result |= english_forms(words[0])
            else:
                result.add(variant)
        return result

    def match(self, phrase: str) -> set[str]:
        """Tài liệu chứa cụm (hoặc một biến thể của nó)."""
        if phrase not in self.cache:
            needles = [f" {v} " for v in self.variants(phrase)]
            self.cache[phrase] = {d for d, text in self.docs.items() if any(n in text for n in needles)}
        return self.cache[phrase]

    def evaluate(self, query: str) -> set[str]:
        tokens = _lex(query)
        return _OracleParser(self, tokens).parse() if tokens else set()


def _lex(query: str) -> list:
    """Toán tử/ngoặc giữ dạng chuỗi; từ và cụm từ thành ("t", văn bản đã chuẩn hoá)."""
    tokens = []
    for phrase, left_paren, right_paren, word in LEXER_RE.findall(query):
        if left_paren or right_paren:
            tokens.append(left_paren or right_paren)
        elif word in ("AND", "OR", "NOT"):
            tokens.append(word)
        elif word:
            tokens.append(("t", norm(word)))
        else:
            tokens.append(("t", norm(phrase)))
    return tokens


class _OracleParser:
    """Phân tích đệ quy xuống: expr := and (OR and)*; and := not ((AND)? not)*; not := NOT not | atom."""

    def __init__(self, oracle: Oracle, tokens: list):
        self.oracle = oracle
        self.tokens = tokens
        self.pos = 0

    def current(self):
        return self.tokens[self.pos] if self.pos < len(self.tokens) else None

    def parse(self) -> set[str]:
        return self.expr()

    def expr(self) -> set[str]:
        result = self.and_expr()
        while self.current() == "OR":
            self.pos += 1
            result = result | self.and_expr()
        return result

    def and_expr(self) -> set[str]:
        result = self.not_expr()
        while self.pos < len(self.tokens) and self.tokens[self.pos] not in ("OR", ")"):
            if self.tokens[self.pos] == "AND":
                self.pos += 1
            result = result & self.not_expr()
        return result

    def not_expr(self) -> set[str]:
        if self.current() == "NOT":
            self.pos += 1
            return self.oracle.universe - self.not_expr()
        return self.atom()

    def atom(self) -> set[str]:
        token = self.tokens[self.pos]
        self.pos += 1
        if token == "(":
            result = self.expr()
            self.pos += 1  # ")"
            return result
        text = token[1]
        return self.oracle.match(text) if text else set(self.oracle.universe)


# ---------------------------------------------------------------- Phạm vi / chạy

def scope() -> list[str]:
    return json.loads(SCOPE.read_text(encoding="utf-8"))


def cmd_scope() -> None:
    copies = json.loads((DATA / "tfidf" / "documents.json").read_text(encoding="utf-8"))["copies"]
    have = {p.name.split(".")[0] for p in (DATA / "copies").iterdir()}
    # Tài liệu được chọn khi mọi bản số của nó đều có dữ liệu vị trí
    docs = {}
    for c in copies:
        docs.setdefault(c["documentId"], []).append(c["copyId"] in have)
    chosen = sorted(d for d, ok in docs.items() if all(ok) and d in titles())
    SCOPE.write_text(json.dumps(chosen, indent=0), encoding="utf-8")
    print(len(chosen), "tài liệu có dữ liệu vị trí")

    # Văn bản gốc cho đáp án: tải lại từ search_document_chunks (bản số hiện hành), mỗi chunk một dòng
    from app.db import pool
    TEXT_DIR.mkdir(parents=True, exist_ok=True)
    pool.open()
    with pool.connection() as conn:
        for d in chosen:
            rows = conn.execute(
                "select c.chunk_text from search_document_chunks c join digital_copies dc on dc.id = c.digital_copy_id "
                "where c.document_id = %s and dc.is_current order by c.chunk_index", (d,)).fetchall()
            (TEXT_DIR / f"{d}.txt").write_text(chr(10).join(norm(r[0]) for r in rows), encoding="utf-8")
    print("đã tải văn bản gốc vào", TEXT_DIR)


def call(query: str, mode: str = "tfidf") -> tuple[dict, float]:
    body = json.dumps({"query": query, "limit": LIMIT, "bestPerDocument": True, "searchMode": mode,
                       "maxLocations": 1, "documentIds": scope()}).encode()
    req = urllib.request.Request(WORKER + "/api/search", data=body, headers={"Content-Type": "application/json"})
    started = time.perf_counter()
    with urllib.request.urlopen(req, timeout=600) as resp:
        data = json.loads(resp.read())
    return data, (time.perf_counter() - started) * 1000


def keep(data: dict, ms: float) -> dict:
    """Phần cần lưu của một phản hồi tìm kiếm."""
    return {"booleanQuery": data["booleanQuery"], "usedMode": data["searchMode"], "ms": ms,
            "results": [{"documentId": p["documentId"], "score": p["score"], "snippet": p["snippet"]}
                        for p in data["passages"]]}


def cmd_run() -> None:
    for _ in range(120):
        try:
            call("khởi động")
            break
        except (urllib.error.HTTPError, urllib.error.URLError):
            time.sleep(2)
    else:
        sys.exit("Worker không phản hồi")
    free = {t["id"]: t["query"] for t in base_topics()}
    runs = {}
    for t in topics():
        data, ms = call(t["query"])
        runs[t["id"]] = keep(data, ms)
        print(t["id"], data["booleanQuery"], len(data["passages"]), f"{ms:.0f} ms", flush=True)
        if "link" in t:  # truy vấn tự do của chủ đề gốc, cùng phạm vi, để so sánh xếp hạng
            data, ms = call(free[t["link"]])
            runs[f"{t['id']}|free"] = keep(data, ms)
    RUNS.write_text(json.dumps(runs, ensure_ascii=False, indent=1), encoding="utf-8")


# ---------------------------------------------------------------- Chỉ số

def prf(system: set[str], truth: set[str]) -> tuple[float | None, float | None, float]:
    """(Precision, Recall, F1) của tập; None khi mẫu số bằng 0."""
    if not system and not truth:
        return 1.0, 1.0, 1.0
    tp = len(system & truth)
    precision = tp / len(system) if system else None
    recall = tp / len(truth) if truth else None
    return precision, recall, 2 * tp / (len(system) + len(truth))


def fmt(v: float | None) -> str:
    return "–" if v is None else f"{v:.2f}".replace(".", ",")


def mean(values: list) -> float:
    """Trung bình, bỏ qua giá trị None."""
    values = [v for v in values if v is not None]
    return sum(values) / len(values)


class Diagnosis:
    """Phân loại nguyên nhân từng tài liệu sai, dùng chính mã nguồn worker (chỉ để giải thích, không dùng làm đáp án)."""

    def __init__(self, universe: set[str]):
        from app.boolean_query import parse
        from app.text_preprocess import analyze

        self.copies = json.loads((DATA / "tfidf" / "documents.json").read_text(encoding="utf-8"))["copies"]
        self.inverted = json.loads((DATA / "tfidf" / "inverted.json").read_text(encoding="utf-8"))
        self.vocabulary = json.loads((DATA / "tfidf" / "vocabulary.json").read_text(encoding="utf-8"))
        self.universe = {i for i, c in enumerate(self.copies) if c["documentId"] in universe}
        self.parse, self.analyze = parse, analyze

    def postings(self, term: str) -> set[int]:
        # Cùng giao diện với TfidfIndex để dùng được searcher._evaluate
        return set(self.inverted.get(term, ()))

    def classify(self, t: dict, run: dict, missed: set[str], extra: set[str]) -> dict[str, list[str]]:
        """missed: đáp án mà hệ thống bỏ sót; extra: hệ thống trả thừa. Trả về nguyên nhân -> tài liệu."""
        from app import searcher

        causes: dict[str, list[str]] = {}

        def add(cause: str, doc: str) -> None:
            causes.setdefault(cause, []).append(doc)

        if t.get("category") == "Biên: gõ không dấu":
            for d in missed:
                add("Gõ không dấu: không khớp chữ có dấu", d)
            return causes
        if not run["booleanQuery"]:
            for d in missed | extra:
                add("Không nhận là Boolean (không có toán tử viết hoa / ngoặc kép): xếp hạng tự do", d)
            return causes
        parsed = self.parse(t["query"])
        if not parsed.ranking_text.strip():
            for d in missed:
                add("Chỉ có NOT: không còn từ để xếp hạng nên trả rỗng", d)
            return causes

        # Tài liệu qua được bộ lọc Boolean của worker
        passed = {self.copies[i]["documentId"] for i in searcher._evaluate(parsed.tree, self, set(self.universe))}
        in_vocab = any(f in self.vocabulary for f in self.analyze(parsed.ranking_text))
        for d in missed:
            if d not in passed:
                add("Tách từ: cụm nằm trong từ ghép khác hoặc dính với từ bên cạnh", d)
            elif not in_vocab:
                add("Từ hiếm bị cắt khỏi từ điển TF-IDF (min_df) nên điểm xếp hạng = 0", d)
            else:
                add("Vượt giới hạn 300 đoạn ứng viên khi xếp hạng", d)
        for d in extra:
            add("Tách từ / đồng nghĩa: hệ thống khớp rộng hơn đáp án", d)

        # Nhãn nguyên nhân đã kiểm tra tay theo ngữ cảnh (bool_judgments.CAUSES) thay cho nhãn tự động
        checked = judgments().CAUSES
        names = titles()
        fixed: dict[str, list[str]] = {}
        for cause, docs in causes.items():
            for d in docs:
                fixed.setdefault(checked.get((t["id"], names.get(d, d)), cause), []).append(d)
        return fixed


# ---------------------------------------------------------------- score

def score_sets(ts: list[dict], runs: dict, oracle: Oracle, diagnosis: Diagnosis) -> list[dict]:
    """Phần 1: so tập kết quả với đáp án cho từng truy vấn."""
    rows = []
    for t in ts:
        truth = oracle.evaluate(t.get("oracle", t["query"]))
        ranked = [r["documentId"] for r in runs[t["id"]]["results"]]
        system = set(ranked)
        p, r, f = prf(system, truth)
        rows.append({"t": t, "truth": truth, "system": system, "P": p, "R": r, "F1": f,
                     "exact": system == truth, "outside": system - oracle.universe,
                     "causes": diagnosis.classify(t, runs[t["id"]], truth - system, system - truth),
                     "capped": len(ranked) >= LIMIT, "run": runs[t["id"]]})
    return rows


def score_ranking(ts: list[dict], runs: dict, universe: set[str]) -> list[dict]:
    """Phần 2: xếp hạng (R*) bằng qrels v3 + nhãn bổ sung, giới hạn trong phạm vi."""
    qrels = load_qrels()
    for (link, doc), grade in judgments().BOOL_EXTRA.items():
        qrels[link].setdefault(doc, grade)
    measures = [nDCG @ 10, P @ 10, Judged @ 10]

    rank_rows = []
    for t in ts:
        if "link" not in t:
            continue
        link = t["link"]
        qr = [ir_measures.Qrel(link, d, g) for d, g in qrels[link].items() if d in universe]
        row = {"t": t, "n": len(runs[t["id"]]["results"]),
               "rel": sum(1 for q in qr if q.relevance > 0)}
        for name, key in (("BOOLEAN", t["id"]), ("TFIDF", f"{t['id']}|free")):
            results = runs[key]["results"]
            run = {d["documentId"]: float(len(results) - i) for i, d in enumerate(results)}
            values = {str(m): 0.0 for m in measures}
            if run:
                for m in ir_measures.iter_calc(measures, qr, {link: run}):
                    values[str(m.measure)] = m.value
            row[name] = values
        rank_rows.append(row)
    return rank_rows


def write_detail_files(rows: list[dict], names: dict[str, str]) -> None:
    with (OUT / "bool_per_topic.tsv").open("w", encoding="utf-8") as fh:
        fh.write("topic\tcategory\tquery\tboolean\tsystem\ttruth\ttp\tP\tR\tF1\texact\n")
        for x in rows:
            fh.write(f"{x['t']['id']}\t{x['t']['category']}\t{x['t']['query']}\t{x['run']['booleanQuery']}\t"
                     f"{len(x['system'])}\t{len(x['truth'])}\t{len(x['system'] & x['truth'])}\t{x['P']}\t{x['R']}\t"
                     f"{x['F1']:.4f}\t{x['exact']}\n")
    detail = {x["t"]["id"]: {cause: sorted(names.get(d, d) for d in docs) for cause, docs in x["causes"].items()}
              for x in rows}
    (OUT / "bool_errors.json").write_text(json.dumps(detail, ensure_ascii=False, indent=1), encoding="utf-8")


def summary_line(label: str, group: list) -> str:
    return (f"| {label} | {len(group)} | {sum(x['exact'] for x in group)}/{len(group)} | "
            f"{fmt(mean([x['P'] for x in group]))} | {fmt(mean([x['R'] for x in group]))} | "
            f"{fmt(mean([x['F1'] for x in group]))} |")


def id_span(group: list) -> str:
    """Khoảng mã truy vấn của nhóm, vd "H01–H19"."""
    return f"{group[0]['t']['id']}–{group[-1]['t']['id']}" if group else "–"


def build_report(ts: list[dict], rows: list[dict], rank_rows: list[dict], universe: set[str]) -> list[str]:
    # Tổng số tài liệu sai và các truy vấn bị ảnh hưởng theo từng nguyên nhân
    cause_count: dict[str, list] = {}
    for x in rows:
        for cause, docs in x["causes"].items():
            entry = cause_count.setdefault(cause, [0, set()])
            entry[0] += len(docs)
            entry[1].add(x["t"]["id"])
    core = [x for x in rows if x["t"]["category"] != "Xếp hạng" and not x["t"]["category"].startswith("Biên")]
    edge = [x for x in rows if x["t"]["category"].startswith("Biên")]
    rank = [x for x in rows if x["t"]["category"] == "Xếp hạng"]

    lines = [f"# Đánh giá truy vấn Boolean ({len(universe)} tài liệu có dữ liệu vị trí)", "",
             f"{len(ts)} truy vấn · phạm vi {len(universe)} tài liệu (truy vấn gửi kèm documentIds) · "
             f"đáp án tính độc lập từ văn bản gốc · giới hạn trả về {LIMIT} tài liệu/truy vấn · "
             f"tài liệu ngoài phạm vi bị trả về: {sum(len(x['outside']) for x in rows)}", "",
             "## Tổng hợp (đúng tập kết quả, trung bình macro)", "",
             "| Nhóm | Số truy vấn | Khớp tuyệt đối | Precision | Recall | F1 |", "|---|---:|---:|---:|---:|---:|",
             summary_line(f"Toán tử cơ bản ({id_span(core)})", core),
             summary_line(f"Trường hợp biên ({id_span(edge)})", edge),
             summary_line(f"Truy vấn xếp hạng ({id_span(rank)})", rank),
             summary_line("Tất cả", rows),
             "", "## Nguyên nhân sai", "", "| Nguyên nhân | Số tài liệu sai | Truy vấn bị ảnh hưởng |", "|---|---:|---|"]
    for cause, (n, ids) in sorted(cause_count.items(), key=lambda kv: -kv[1][0]):
        lines.append(f"| {cause} | {n} | {', '.join(sorted(ids))} |")

    lines += ["", "## Từng truy vấn", "",
              "| Mã | Loại | Truy vấn | Boolean | Hệ thống | Đáp án | Đúng | P | R | F1 |",
              "|---|---|---|---|---:|---:|---:|---:|---:|---:|"]
    for x in rows:
        query = x["t"]["query"].replace("|", "/")
        lines.append(f"| {x['t']['id']} | {x['t']['category']} | `{query}` | "
                     f"{'có' if x['run']['booleanQuery'] else 'không'} | "
                     f"{len(x['system'])}{'+' if x['capped'] else ''} | {len(x['truth'])} | "
                     f"{len(x['system'] & x['truth'])} | {fmt(x['P'])} | {fmt(x['R'])} | {fmt(x['F1'])} |")

    lines += ["", "## Xếp hạng trong tập lọc (nDCG@10 / P@10 / Judged@10, trong phạm vi)", "",
              "| Mã | Truy vấn Boolean | Chủ đề gốc | TL liên quan | Số KQ | BOOLEAN | TF-IDF tự do |",
              "|---|---|---|---:|---:|---|---|"]

    def cell(values: dict) -> str:
        return " / ".join(fmt(values[k]) for k in ("nDCG@10", "P@10", "Judged@10"))

    for x in rank_rows:
        lines.append(f"| {x['t']['id']} | `{x['t']['query']}` | {x['t']['link']} | {x['rel']} | {x['n']} | "
                     f"{cell(x['BOOLEAN'])} | {cell(x['TFIDF'])} |")
    lines.append("")
    for name in ("BOOLEAN", "TFIDF"):
        lines.append(f"- TB nDCG@10 {name}: {fmt(mean([x[name]['nDCG@10'] for x in rank_rows]))} · "
                     f"P@10: {fmt(mean([x[name]['P@10'] for x in rank_rows]))}")
    return lines


def cmd_score() -> None:
    names = titles()
    oracle = Oracle()
    diagnosis = Diagnosis(oracle.universe)
    runs = json.loads(RUNS.read_text(encoding="utf-8"))
    ts = topics()

    rows = score_sets(ts, runs, oracle, diagnosis)
    rank_rows = score_ranking(ts, runs, oracle.universe)
    write_detail_files(rows, names)
    lines = build_report(ts, rows, rank_rows, oracle.universe)
    (OUT / "bool_report.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))


if __name__ == "__main__":
    {"scope": cmd_scope, "run": cmd_run, "score": cmd_score}[sys.argv[1]]()
