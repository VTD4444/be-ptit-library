"""
Danh gia truy van Boolean (AND, OR, NOT, "cum tu", ngoac) cua /api/search.

Hai phan:
  1. Dung dan (set-based, nhu danh gia mo hinh Boolean trong IR): tap tai lieu he thong tra ve so voi tap dap an
     tinh doc lap tu van ban goc (data/eval_text, tai tu search_document_chunks). Chi so: Precision, Recall, F1
     cua tap, ty le khop tuyet doi.
  2. Xep hang trong tap loc (chu de R*, gan voi chu de bo v2): nDCG@10, P@10 tren qrels v2 (+ nhan bo sung
     BOOL_EXTRA cho tai lieu chua cham), so voi truy van tu do TF-IDF cua chu de goc chay tren cung pham vi.

Pham vi: chi cac tai lieu co du lieu vi tri (positional index) o data/copies, liet ke trong v2/positional_docs.json
(74 tai lieu). Moi truy van gui kem documentIds = pham vi nay; dap an va NOT cung tinh tren pham vi nay.
Lap lai danh sach: python -m eval.bool_eval scope

Ngu nghia dap an (oracle), viet doc lap voi app/boolean_query.py:
  - van ban va truy van duoc chuan hoa: NFC, chu thuong, chi giu am tiet chu cai (giong luc tai van ban);
  - tu khong ngoac kep = mot vế AND rieng; "cum tu" = cac am tiet lien tiep dung thu tu;
  - dong nghia theo app/synonyms.txt (thiet ke cua he thong); tu tieng Anh khop ca dang so it/so nhieu;
  - toan tu AND/OR/NOT viet hoa; NOT mot minh = phan bu tren toan kho.

Lenh (chay tu python-worker):
  python -m eval.bool_eval scope    # ghi v2/positional_docs.json tu data/copies hien co
  python -m eval.bool_eval run      # goi worker, luu out/bool_runs.json
  python -m eval.bool_eval score    # tinh chi so, ghi out/bool_report.md, out/bool_per_topic.tsv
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
from eval.ir_eval import topics as v2_topics

TOPICS = ROOT / "bool_topics.jsonl"
TEXT_DIR = ROOT.parent.parent / "data" / "eval_text"
SYNONYMS = ROOT.parent.parent / "app" / "synonyms.txt"
RUNS = OUT / "bool_runs.json"
SCOPE = ROOT / "positional_docs.json"
DATA = ROOT.parent.parent / "data"
LIMIT = 200
SYL = re.compile(r"[^\W\d_]+")
LEX = re.compile(r'"([^"]*)"|(\()|(\))|([^\s()"]+)')


def topics() -> list[dict]:
    return [json.loads(x) for x in TOPICS.read_text(encoding="utf-8").splitlines() if x.strip()]


def judgments():
    """Nhan bo sung cua bo dang danh gia (ROOT/bool_judgments.py: CAUSES, BOOL_EXTRA)."""
    import importlib.util
    spec = importlib.util.spec_from_file_location("bool_judgments", ROOT / "bool_judgments.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def norm(text: str) -> str:
    return " ".join(SYL.findall(unicodedata.normalize("NFC", text).lower()))


# ---------------------------------------------------------------- oracle

def synonym_groups() -> list[list[str]]:
    groups = []
    for line in SYNONYMS.read_text(encoding="utf-8").splitlines():
        line = line.split("#", 1)[0].strip()
        if ":" in line:
            rep, variants = line.split(":", 1)
            groups.append([norm(rep)] + [norm(v) for v in variants.split(",") if norm(v)])
    return groups


def english_forms(word: str) -> set[str]:
    if not word.isascii():
        return {word}
    forms = {word, word + "s", word + "es"}
    if len(word) >= 5 and word.endswith("es"):  # tu ngan nhu "dfs", "bfs" la viet tat, khong phai so nhieu
        forms.add(word[:-2])
    if len(word) >= 5 and word.endswith("s") and not word.endswith("ss"):
        forms.add(word[:-1])
    return forms


class Oracle:
    def __init__(self):
        self.docs = {d: " " + (TEXT_DIR / f"{d}.txt").read_text(encoding="utf-8").replace("\n", " \n ") + " "
                     for d in scope()}
        self.universe = set(self.docs)
        self.groups = synonym_groups()
        self.cache: dict[str, set[str]] = {}

    def variants(self, phrase: str) -> set[str]:
        out = english_forms(phrase) if " " not in phrase else {phrase}  # dang goc truoc, roi moi dong nghia
        for group in self.groups:  # thay mot thanh vien nhom dong nghia bang cac thanh vien khac
            for member in group:
                for base in list(out):
                    if f" {member} " in f" {base} ":
                        out |= {f" {base} ".replace(f" {member} ", f" {other} ").strip() for other in group}
        words_out = set()
        for v in out:
            words = v.split()
            if len(words) == 1:
                words_out |= english_forms(words[0])
            else:
                words_out.add(v)
        return words_out

    def match(self, phrase: str) -> set[str]:
        if phrase not in self.cache:
            needles = [f" {v} " for v in self.variants(phrase)]
            self.cache[phrase] = {d for d, t in self.docs.items() if any(n in t for n in needles)}
        return self.cache[phrase]

    def evaluate(self, query: str) -> set[str]:
        tokens = []
        for phrase, lpar, rpar, word in LEX.findall(query):
            if lpar or rpar:
                tokens.append(lpar or rpar)
            elif word in ("AND", "OR", "NOT"):
                tokens.append(word)
            elif word:
                tokens.append(("t", norm(word)))
            else:
                tokens.append(("t", norm(phrase)))
        pos = 0

        def expr():
            nonlocal pos
            s = and_expr()
            while pos < len(tokens) and tokens[pos] == "OR":
                pos += 1
                s = s | and_expr()
            return s

        def and_expr():
            nonlocal pos
            s = not_expr()
            while pos < len(tokens) and tokens[pos] not in ("OR", ")"):
                if tokens[pos] == "AND":
                    pos += 1
                s = s & not_expr()
            return s

        def not_expr():
            nonlocal pos
            if pos < len(tokens) and tokens[pos] == "NOT":
                pos += 1
                return self.universe - not_expr()
            return atom()

        def atom():
            nonlocal pos
            tok = tokens[pos]
            pos += 1
            if tok == "(":
                s = expr()
                pos += 1  # ")"
                return s
            return self.match(tok[1]) if tok[1] else set(self.universe)

        return expr() if tokens else set()


# ---------------------------------------------------------------- scope / run

def scope() -> list[str]:
    return json.loads(SCOPE.read_text(encoding="utf-8"))


def cmd_scope() -> None:
    copies = json.loads((DATA / "tfidf" / "documents.json").read_text(encoding="utf-8"))["copies"]
    have = {p.name.split(".")[0] for p in (DATA / "copies").iterdir()}
    docs = {}
    for c in copies:
        docs.setdefault(c["documentId"], []).append(c["copyId"] in have)
    chosen = sorted(d for d, ok in docs.items() if all(ok) and d in titles())
    SCOPE.write_text(json.dumps(chosen, indent=0), encoding="utf-8")
    print(len(chosen), "tài liệu có dữ liệu vị trí")
    # Van ban goc cho dap an: tai lai tu search_document_chunks (ban so hien hanh), moi chunk mot dong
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
    t0 = time.perf_counter()
    with urllib.request.urlopen(req, timeout=600) as resp:
        data = json.loads(resp.read())
    return data, (time.perf_counter() - t0) * 1000


def keep(data: dict, ms: float) -> dict:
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
    free = {t["id"]: t["query"] for t in v2_topics()}
    runs = {}
    for t in topics():
        data, ms = call(t["query"])
        runs[t["id"]] = keep(data, ms)
        print(t["id"], data["booleanQuery"], len(data["passages"]), f"{ms:.0f} ms", flush=True)
        if "link" in t:  # truy van tu do cua chu de goc, cung pham vi, de so sanh xep hang
            data, ms = call(free[t["link"]])
            runs[f"{t['id']}|free"] = keep(data, ms)
    RUNS.write_text(json.dumps(runs, ensure_ascii=False, indent=1), encoding="utf-8")


# ---------------------------------------------------------------- score

def prf(system: set[str], truth: set[str]) -> tuple[float | None, float | None, float]:
    if not system and not truth:
        return 1.0, 1.0, 1.0
    tp = len(system & truth)
    precision = tp / len(system) if system else None
    recall = tp / len(truth) if truth else None
    return precision, recall, 2 * tp / (len(system) + len(truth))


def fmt(v: float | None) -> str:
    return "–" if v is None else f"{v:.2f}".replace(".", ",")


def mean(values: list) -> float:
    values = [v for v in values if v is not None]
    return sum(values) / len(values)


class Diagnosis:
    """Phan loai nguyen nhan tung tai lieu sai, dung chinh ma nguon worker (chi de giai thich, khong dung lam dap an)."""

    def __init__(self, universe: set[str]):
        from app.boolean_query import parse
        from app.text_preprocess import analyze

        self.copies = json.loads((DATA / "tfidf" / "documents.json").read_text(encoding="utf-8"))["copies"]
        self.inverted = json.loads((DATA / "tfidf" / "inverted.json").read_text(encoding="utf-8"))
        self.vocabulary = json.loads((DATA / "tfidf" / "vocabulary.json").read_text(encoding="utf-8"))
        self.universe = {i for i, c in enumerate(self.copies) if c["documentId"] in universe}
        self.parse, self.analyze = parse, analyze

    def postings(self, term: str) -> set[int]:
        return set(self.inverted.get(term, ()))

    def classify(self, t: dict, run: dict, fn: set[str], fp: set[str]) -> dict[str, list[str]]:
        from app import searcher

        causes: dict[str, list[str]] = {}
        add = lambda cause, doc: causes.setdefault(cause, []).append(doc)
        if t.get("category") == "Biên: gõ không dấu":
            for d in fn:
                add("Gõ không dấu: không khớp chữ có dấu", d)
            return causes
        if not run["booleanQuery"]:
            for d in fn | fp:
                add("Không nhận là Boolean (không có toán tử viết hoa / ngoặc kép): xếp hạng tự do", d)
            return causes
        parsed = self.parse(t["query"])
        if not parsed.ranking_text.strip():
            for d in fn:
                add("Chỉ có NOT: không còn từ để xếp hạng nên trả rỗng", d)
            return causes
        passed = {self.copies[i]["documentId"] for i in searcher._evaluate(parsed.tree, self, set(self.universe))}
        in_vocab = any(f in self.vocabulary for f in self.analyze(parsed.ranking_text))
        for d in fn:
            if d not in passed:
                add("Tách từ: cụm nằm trong từ ghép khác hoặc dính với từ bên cạnh", d)
            else:
                add("Từ hiếm bị cắt khỏi từ điển TF-IDF (min_df) nên điểm xếp hạng = 0" if not in_vocab
                    else "Vượt giới hạn 300 đoạn ứng viên khi xếp hạng", d)
        for d in fp:
            add("Tách từ / đồng nghĩa: hệ thống khớp rộng hơn đáp án", d)
        # Nhan nguyen nhan da kiem tra tay theo ngu canh (bool_judgments.CAUSES) thay cho nhan tu dong
        CAUSES = judgments().CAUSES
        names = titles()
        fixed: dict[str, list[str]] = {}
        for cause, docs in causes.items():
            for d in docs:
                fixed.setdefault(CAUSES.get((t["id"], names.get(d, d)), cause), []).append(d)
        return fixed


def cmd_score() -> None:
    BOOL_EXTRA = judgments().BOOL_EXTRA

    names = titles()
    oracle = Oracle()
    diag = Diagnosis(oracle.universe)
    runs = json.loads(RUNS.read_text(encoding="utf-8"))
    ts = topics()
    rows = []
    for t in ts:
        truth = oracle.evaluate(t.get("oracle", t["query"]))
        ranked = [r["documentId"] for r in runs[t["id"]]["results"]]
        system = set(ranked)
        p, r, f = prf(system, truth)
        rows.append({"t": t, "truth": truth, "system": system, "P": p, "R": r, "F1": f,
                     "exact": system == truth, "outside": system - oracle.universe,
                     "causes": diag.classify(t, runs[t["id"]], truth - system, system - truth),
                     "capped": len(ranked) >= LIMIT, "run": runs[t["id"]]})

    # ---- xep hang (R*): qrels v2 + nhan bo sung, gioi han trong pham vi
    qrels = load_qrels()
    for (link, doc), grade in BOOL_EXTRA.items():
        qrels[link].setdefault(doc, grade)
    measures = [nDCG @ 10, P @ 10, Judged @ 10]
    rank_rows = []
    for t in ts:
        if "link" not in t:
            continue
        link = t["link"]
        qr = [ir_measures.Qrel(link, d, g) for d, g in qrels[link].items() if d in oracle.universe]
        out = {"t": t, "n": len(runs[t["id"]]["results"]),
               "rel": sum(1 for q in qr if q.relevance > 0)}
        for name, key in (("BOOLEAN", t["id"]), ("TFIDF", f"{t['id']}|free")):
            res = runs[key]["results"]
            run = {d["documentId"]: float(len(res) - i) for i, d in enumerate(res)}
            vals = {str(m): 0.0 for m in measures}
            if run:
                for m in ir_measures.iter_calc(measures, qr, {link: run}):
                    vals[str(m.measure)] = m.value
            out[name] = vals
        rank_rows.append(out)

    # ---- ghi file
    with (OUT / "bool_per_topic.tsv").open("w", encoding="utf-8") as fh:
        fh.write("topic\tcategory\tquery\tboolean\tsystem\ttruth\ttp\tP\tR\tF1\texact\n")
        for x in rows:
            fh.write(f"{x['t']['id']}\t{x['t']['category']}\t{x['t']['query']}\t{x['run']['booleanQuery']}\t"
                     f"{len(x['system'])}\t{len(x['truth'])}\t{len(x['system'] & x['truth'])}\t{x['P']}\t{x['R']}\t"
                     f"{x['F1']:.4f}\t{x['exact']}\n")
    detail = {x["t"]["id"]: {cause: sorted(names.get(d, d) for d in docs) for cause, docs in x["causes"].items()}
              for x in rows}
    (OUT / "bool_errors.json").write_text(json.dumps(detail, ensure_ascii=False, indent=1), encoding="utf-8")

    cause_count: dict[str, list] = {}
    for x in rows:
        for cause, docs in x["causes"].items():
            c = cause_count.setdefault(cause, [0, set()])
            c[0] += len(docs)
            c[1].add(x["t"]["id"])
    core = [x for x in rows if x["t"]["category"] != "Xếp hạng" and not x["t"]["category"].startswith("Biên")]
    edge = [x for x in rows if x["t"]["category"].startswith("Biên")]
    rank = [x for x in rows if x["t"]["category"] == "Xếp hạng"]

    def line(label: str, group: list) -> str:
        return (f"| {label} | {len(group)} | {sum(x['exact'] for x in group)}/{len(group)} | "
                f"{fmt(mean([x['P'] for x in group]))} | {fmt(mean([x['R'] for x in group]))} | "
                f"{fmt(mean([x['F1'] for x in group]))} |")

    span = lambda g: f"{g[0]['t']['id']}–{g[-1]['t']['id']}" if g else "–"
    lines = [f"# Đánh giá truy vấn Boolean ({len(oracle.universe)} tài liệu có dữ liệu vị trí)", "",
             f"{len(ts)} truy vấn · phạm vi {len(oracle.universe)} tài liệu (truy vấn gửi kèm documentIds) · "
             f"đáp án tính độc lập từ văn bản gốc · giới hạn trả về {LIMIT} tài liệu/truy vấn · "
             f"tài liệu ngoài phạm vi bị trả về: {sum(len(x['outside']) for x in rows)}", "",
             "## Tổng hợp (đúng tập kết quả, trung bình macro)", "",
             "| Nhóm | Số truy vấn | Khớp tuyệt đối | Precision | Recall | F1 |", "|---|---:|---:|---:|---:|---:|",
             line(f"Toán tử cơ bản ({span(core)})", core), line(f"Trường hợp biên ({span(edge)})", edge),
             line(f"Truy vấn xếp hạng ({span(rank)})", rank), line("Tất cả", rows),
             "", "## Nguyên nhân sai", "", "| Nguyên nhân | Số tài liệu sai | Truy vấn bị ảnh hưởng |", "|---|---:|---|"]
    for cause, (n, ids) in sorted(cause_count.items(), key=lambda kv: -kv[1][0]):
        lines.append(f"| {cause} | {n} | {', '.join(sorted(ids))} |")
    lines += ["", "## Từng truy vấn", "",
              "| Mã | Loại | Truy vấn | Boolean | Hệ thống | Đáp án | Đúng | P | R | F1 |",
              "|---|---|---|---|---:|---:|---:|---:|---:|---:|"]
    for x in rows:
        q = x["t"]["query"].replace("|", "/")
        lines.append(f"| {x['t']['id']} | {x['t']['category']} | `{q}` | {'có' if x['run']['booleanQuery'] else 'không'} | "
                     f"{len(x['system'])}{'+' if x['capped'] else ''} | {len(x['truth'])} | "
                     f"{len(x['system'] & x['truth'])} | {fmt(x['P'])} | {fmt(x['R'])} | {fmt(x['F1'])} |")
    lines += ["", "## Xếp hạng trong tập lọc (nDCG@10 / P@10 / Judged@10, trong phạm vi)", "",
              "| Mã | Truy vấn Boolean | Chủ đề gốc | TL liên quan | Số KQ | BOOLEAN | TF-IDF tự do |",
              "|---|---|---|---:|---:|---|---|"]
    cell = lambda v: " / ".join(fmt(v[k]) for k in ("nDCG@10", "P@10", "Judged@10"))
    for x in rank_rows:
        lines.append(f"| {x['t']['id']} | `{x['t']['query']}` | {x['t']['link']} | {x['rel']} | {x['n']} | "
                     f"{cell(x['BOOLEAN'])} | {cell(x['TFIDF'])} |")
    lines.append("")
    for name in ("BOOLEAN", "TFIDF"):
        lines.append(f"- TB nDCG@10 {name}: {fmt(mean([x[name]['nDCG@10'] for x in rank_rows]))} · "
                     f"P@10: {fmt(mean([x[name]['P@10'] for x in rank_rows]))}")
    (OUT / "bool_report.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))


if __name__ == "__main__":
    {"scope": cmd_scope, "run": cmd_run, "score": cmd_score}[sys.argv[1]]()
