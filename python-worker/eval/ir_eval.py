"""
Đánh giá tìm kiếm nội dung theo phương pháp Cranfield/TREC (bộ v3, thư mục eval/v3; đổi bằng biến EVAL_DIR).

  python -m eval.ir_eval run       # mỗi chủ đề x 3 chế độ: lấy top-100 tài liệu, ghi out/runs.json + out/run.<mode>.trec
  python -m eval.ir_eval pool      # gộp top-10 của 3 chế độ (pool depth 10) -> out/pool.tsv: các cặp cần chấm (chưa có trong qrels)
  python -m eval.ir_eval latency   # (tuỳ chọn) đo thời gian: REPEATS lần gọi top-10 mỗi chủ đề x chế độ -> out/latency.json
  python -m eval.ir_eval score [bao_cao.md]   # chỉ số trec_eval (pytrec_eval) + kiểm định + báo cáo Markdown
  python -m eval.ir_eval kappa qrels_nguoi2.tsv  # độ đồng thuận giữa 2 người chấm (Cohen's kappa) trên các cặp chung

Dữ liệu (eval/v3):
  topics.jsonl  chủ đề: id, group, domain, query, narrative (tiêu chí liên quan), target (nhóm G: tài liệu đích)
  titles.json   document_id -> nhan đề (các tài liệu có bản số đã chỉ mục)
  qrels.tsv     topic_id <TAB> document_id <TAB> grade <TAB> ghi chú  (0 không liên quan, 1 liên quan, 2 rất liên quan)
                cặp không có trong qrels = không liên quan (quy ước pooling TREC)
"""
import json
import os
import random
import statistics
import sys
import time
import urllib.error
import urllib.request
from collections import defaultdict
from pathlib import Path

import ir_measures
import numpy as np
from ir_measures import AP, P, R, RR, Judged, Rprec, Success, nDCG

ROOT = Path(os.getenv("EVAL_DIR") or Path(__file__).resolve().parent / "v3").resolve()
OUT = ROOT / "out"
WORKER = os.getenv("WORKER_URL", "http://127.0.0.1:8000")
MODES = ("tfidf", "vector", "hybrid")
DEPTH = 100          # độ sâu run (để tính MAP, R@100)
POOL_DEPTH = 10      # độ sâu pool để chấm
REPEATS = int(os.getenv("REPEATS", "3"))
GROUPS = {
    "A": "Tên riêng / từ hiếm",
    "B": "Thuật ngữ chuyên ngành",
    "C": "Câu hỏi tự nhiên",
    "D": "Tiếng Anh (đa ngôn ngữ)",
    "E": "Đoạn văn dài",
    "G": "Tìm đúng tài liệu (known-item)",
    "F": "Không có đáp án trong kho",
}
DOMAINS = {"cntt": "CNTT / KHMT", "attt": "An toàn thông tin", "dtvt": "Điện tử – Viễn thông",
           "kinhte": "Kinh tế – QTKD – Marketing – Kế toán", "coban": "Khoa học cơ bản / LLCT / Luật",
           "phothong": "Sách phổ thông"}
MEASURES = [nDCG @ 10, AP @ 100, P @ 5, P @ 10, RR @ 10, R @ 100, Rprec, Success @ 1, Judged @ 10]
LABELS = {"nDCG@10": "nDCG@10", "AP@100": "MAP@100", "P@5": "P@5", "P@10": "P@10", "RR@10": "MRR@10",
          "R@100": "Recall@100", "Rprec": "R-Prec", "Success@1": "Success@1", "Judged@10": "Judged@10"}
MAIN = "nDCG@10"  # chỉ số chính


# ---------------------------------------------------------------- Dữ liệu

def topics() -> list[dict]:
    return [json.loads(x) for x in (ROOT / "topics.jsonl").read_text(encoding="utf-8").splitlines() if x.strip()]


def titles() -> dict[str, str]:
    return json.loads((ROOT / "titles.json").read_text(encoding="utf-8"))


def targets(topic: dict, names: dict[str, str]) -> list[str]:
    """document_id của các tài liệu đích (nhóm G, khai báo theo nhan đề)."""
    wanted = topic.get("target", [])
    ids = [doc for doc, name in names.items() if name in wanted]
    if len(ids) != len(wanted):
        sys.exit(f"{topic['id']}: không ánh xạ được tài liệu đích {topic['target']}")
    return ids


def load_qrels(path: Path | None = None) -> dict[str, dict[str, int]]:
    """qrels.tsv -> {topic_id: {document_id: grade}}."""
    qrels: dict[str, dict[str, int]] = defaultdict(dict)
    path = path or ROOT / "qrels.tsv"
    if path.exists():
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.strip() and not line.startswith("#"):
                topic_id, doc, grade = line.split("\t")[:3]
                qrels[topic_id][doc] = int(grade)
    return qrels


def load_runs() -> dict:
    return json.loads((OUT / "runs.json").read_text(encoding="utf-8"))


# ---------------------------------------------------------------- Gọi worker

def call(query: str, mode: str, limit: int) -> tuple[dict, float]:
    """Gọi /api/search; trả về (phản hồi, thời gian ms)."""
    body = json.dumps({"query": query, "limit": limit, "bestPerDocument": True, "searchMode": mode,
                       "maxLocations": 1}).encode()
    req = urllib.request.Request(WORKER + "/api/search", data=body, headers={"Content-Type": "application/json"})
    started = time.perf_counter()
    with urllib.request.urlopen(req, timeout=600) as resp:
        data = json.loads(resp.read())
    return data, (time.perf_counter() - started) * 1000


def wait_worker() -> None:
    if sys.platform == "win32":  # không cho máy ngủ giữa chừng
        import ctypes
        ctypes.windll.kernel32.SetThreadExecutionState(0x80000000 | 0x00000001)
    for _ in range(90):
        try:
            call("khởi động", "vector", 1)
            return
        except (urllib.error.HTTPError, urllib.error.URLError):
            time.sleep(2)
    sys.exit("Worker không phản hồi")


# ---------------------------------------------------------------- run / pool / latency

def cmd_run() -> None:
    OUT.mkdir(exist_ok=True)
    wait_worker()
    path = OUT / "runs.json"
    runs = json.loads(path.read_text(encoding="utf-8")) if path.exists() else {}  # chạy tiếp phần còn thiếu
    for topic in topics():
        for mode in MODES:
            key = f"{topic['id']}|{mode}"
            if key in runs:
                continue
            data, ms = call(topic["query"], mode, DEPTH)
            runs[key] = {"usedMode": data["searchMode"], "ms": ms,
                         "results": [{"documentId": p["documentId"], "score": p["score"], "page": p["pageStart"],
                                      "snippet": p["snippet"]} for p in data["passages"]]}
            print(topic["id"], mode, len(data["passages"]), f"{ms:.0f} ms", flush=True)
            path.write_text(json.dumps(runs, ensure_ascii=False, indent=1), encoding="utf-8")
    write_trec_runs(runs)


def write_trec_runs(runs: dict) -> None:
    """Định dạng run chuẩn TREC: qid Q0 docid rank score tag (để kiểm lại bằng trec_eval gốc)."""
    for mode in MODES:
        lines = []
        for topic in topics():
            results = runs.get(f"{topic['id']}|{mode}", {}).get("results", [])
            for rank, r in enumerate(results, 1):
                lines.append(f"{topic['id']} Q0 {r['documentId']} {rank} {r['score']:.6f} {mode}")
        (OUT / f"run.{mode}.trec").write_text("\n".join(lines) + "\n", encoding="utf-8")


def cmd_pool() -> None:
    """Các cặp (chủ đề, tài liệu) trong top-POOL_DEPTH của 3 chế độ mà chưa có nhãn."""
    runs, names, judged = load_runs(), titles(), load_qrels()
    lines, count = [], 0
    for topic in topics():
        seen: dict[str, dict] = {}
        for mode in MODES:
            for r in runs[f"{topic['id']}|{mode}"]["results"][:POOL_DEPTH]:
                seen.setdefault(r["documentId"], r)
        for doc in targets(topic, names):
            seen.setdefault(doc, {"snippet": "(tài liệu đích)", "page": None})
        todo = {doc: r for doc, r in seen.items() if doc not in judged.get(topic["id"], {})}
        if not todo:
            continue
        lines.append(f"### {topic['id']} [{topic['group']}] {topic['query'][:200]}\n### tiêu chí: {topic['narrative']}")
        for doc, r in todo.items():
            snippet = r["snippet"].replace("<mark>", "[").replace("</mark>", "]").replace("\n", " ")[:260]
            lines.append(f"{topic['id']}\t{doc}\t{names.get(doc, '?')}\tp{r.get('page')}\t{snippet}")
            count += 1
    (OUT / "pool.tsv").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(count, "cặp cần chấm ->", OUT / "pool.tsv")


def cmd_latency() -> None:
    wait_worker()
    path = OUT / "latency.json"
    latency = json.loads(path.read_text(encoding="utf-8")) if path.exists() else {}
    for topic in topics():
        for mode in MODES:
            key = f"{topic['id']}|{mode}"
            if key not in latency:
                latency[key] = [call(topic["query"], mode, 10)[1] for _ in range(REPEATS)]
        path.write_text(json.dumps(latency, indent=0), encoding="utf-8")
        print(topic["id"], flush=True)


# ---------------------------------------------------------------- Thống kê

def randomization_test(a: list[float], b: list[float], n: int = 100000, seed: int = 7) -> float:
    """Phép thử hoán vị ghép cặp hai phía (Smucker et al., CIKM 2007)."""
    d = np.array(a) - np.array(b)
    observed = abs(d.mean())
    rng = np.random.default_rng(seed)
    signs = rng.choice((-1.0, 1.0), size=(n, len(d)))
    return float(((np.abs((signs * d).mean(axis=1)) >= observed - 1e-12).sum() + 1) / (n + 1))


def bootstrap_ci(diffs: list[float], n: int = 10000, seed: int = 7) -> tuple[float, float]:
    """Khoảng tin cậy 95% của trung bình chênh lệch bằng bootstrap."""
    rnd = random.Random(seed)
    means = sorted(statistics.fmean(rnd.choices(diffs, k=len(diffs))) for _ in range(n))
    return means[int(0.025 * n)], means[int(0.975 * n)]


def holm(pvals: dict) -> dict:
    """Hiệu chỉnh Holm cho nhiều phép so sánh."""
    order = sorted(pvals, key=pvals.get)
    adjusted, running = {}, 0.0
    for i, key in enumerate(order):
        running = max(running, min(1.0, (len(order) - i) * pvals[key]))
        adjusted[key] = running
    return adjusted


def kappa(pairs: list[tuple[int, int]], cats: list[int]) -> float:
    """Cohen's kappa trên các cặp nhãn (người 1, người 2)."""
    n = len(pairs)
    observed = sum(a == b for a, b in pairs) / n
    expected = sum((sum(a == c for a, _ in pairs) / n) * (sum(b == c for _, b in pairs) / n) for c in cats)
    return (observed - expected) / (1 - expected) if expected < 1 else 1.0


def cmd_kappa(other: str) -> None:
    a, b = load_qrels(), load_qrels(Path(other))
    pairs = [(a[q][d], b[q][d]) for q in b for d in b[q] if d in a.get(q, {})]
    if not pairs:
        sys.exit("Không có cặp chung")
    binary = [(int(x >= 1), int(y >= 1)) for x, y in pairs]
    print(f"{len(pairs)} cặp chung; kappa 3 mức = {kappa(pairs, [0, 1, 2]):.3f}; "
          f"kappa nhị phân (>=1) = {kappa(binary, [0, 1]):.3f}")


# ---------------------------------------------------------------- score

def fmt_range(values: list[float]) -> str:
    return f"{statistics.median(values):.3f} [{min(values):.3f}–{max(values):.3f}]"


def percentile(values: list[float], p: float) -> float:
    return float(np.percentile(values, p)) if values else float("nan")


class Scorer:
    """Tính chỉ số cho từng chế độ rồi viết báo cáo Markdown, mỗi mục một phương thức."""

    def __init__(self):
        self.runs, self.names, self.qrels = load_runs(), titles(), load_qrels()
        self.topics = topics()
        for topic in self.topics:  # tài liệu đích nhóm G luôn là mức 2
            for doc in targets(topic, self.names):
                self.qrels[topic["id"]][doc] = 2

        self.answerable = [t for t in self.topics if t["group"] != "F"]
        # Chủ đề không có tài liệu liên quan nào trong pool bị loại khỏi trung bình (quy ước TREC)
        self.no_rel = [t["id"] for t in self.answerable if not any(g >= 1 for g in self.qrels[t["id"]].values())]
        self.evaluated = [t for t in self.answerable if t["id"] not in self.no_rel]
        self.ids = [t["id"] for t in self.evaluated]
        self.unjudged = sum(1 for t in self.answerable for m in MODES
                            for r in self.runs[f"{t['id']}|{m}"]["results"][:POOL_DEPTH]
                            if r["documentId"] not in self.qrels[t["id"]])
        self.per = self.compute_measures()
        self.lines: list[str] = []

    def compute_measures(self) -> dict[str, dict[str, dict[str, float]]]:
        """per[chế độ][chỉ số][chủ đề] = giá trị (0 nếu chế độ không trả kết quả)."""
        qrels_ir = {q: dict(v) for q, v in self.qrels.items() if q in self.ids}
        per: dict[str, dict[str, dict[str, float]]] = {}
        for mode in MODES:
            # Điểm giảm dần theo thứ hạng để ir_measures giữ đúng thứ tự trả về
            run = {q: {r["documentId"]: float(DEPTH - i) for i, r in enumerate(self.runs[f"{q}|{mode}"]["results"])}
                   for q in self.ids}
            values = defaultdict(dict)
            for m in ir_measures.iter_calc(MEASURES, qrels_ir, {q: v for q, v in run.items() if v}):
                values[str(m.measure)][m.query_id] = m.value
            per[mode] = {str(ms): {q: values[str(ms)].get(q, 0.0) for q in self.ids} for ms in MEASURES}
        return per

    def mean(self, mode: str, measure: str, qs: list[str] | None = None) -> float:
        qs = self.ids if qs is None else qs
        return statistics.fmean(self.per[mode][measure][q] for q in qs) if qs else float("nan")

    def w(self, line: str) -> None:
        self.lines.append(line)

    # ---- tệp phụ

    def write_files(self) -> None:
        """qrels/run dạng TREC để kiểm lại và điểm từng chủ đề."""
        qrels = self.qrels
        (OUT / "qrels.trec").write_text("".join(f"{q} 0 {d} {g}\n" for q in sorted(qrels) for d, g in qrels[q].items()),
                                        encoding="utf-8")
        write_trec_runs(self.runs)
        with (OUT / "per_topic.tsv").open("w", encoding="utf-8") as f:
            f.write("topic\tgroup\tdomain\tmode\t" + "\t".join(LABELS[str(m)] for m in MEASURES) + "\n")
            for t in self.evaluated:
                for mode in MODES:
                    f.write(f"{t['id']}\t{t['group']}\t{t['domain']}\t{mode}\t"
                            + "\t".join(f"{self.per[mode][str(m)][t['id']]:.4f}" for m in MEASURES) + "\n")

    # ---- các mục của báo cáo

    def header(self) -> None:
        w, mean, qrels, tps = self.w, self.mean, self.qrels, self.topics
        best = max(MODES, key=lambda m: mean(m, MAIN))
        n_judged = sum(len(v) for q, v in qrels.items())
        n_relevant = sum(1 for v in qrels.values() for g in v.values() if g >= 1)
        w(f"# Đánh giá hiệu quả truy hồi – tìm kiếm nội dung (bộ {ROOT.name})")
        w("")
        w(f"Ngày chạy: {time.strftime('%d/%m/%Y %H:%M')} · {len(tps)} chủ đề ({len(self.answerable)} có đáp án, "
          f"{len(tps) - len(self.answerable)} không có đáp án) · {len(titles())} tài liệu trong kho · {n_judged} nhãn "
          f"({n_relevant} cặp liên quan)")
        w("")
        w("## Tóm tắt")
        w("")
        w(f"- Chỉ số chính nDCG@10: **{best.upper()} cao nhất ({mean(best, MAIN):.3f})**; "
          + ", ".join(f"{m.upper()} {mean(m, MAIN):.3f}" for m in MODES if m != best) + ".")
        w("- MAP@100: " + ", ".join(f"{m.upper()} {mean(m, 'AP@100'):.3f}" for m in MODES)
          + "; MRR@10: " + ", ".join(f"{m.upper()} {mean(m, 'RR@10'):.3f}" for m in MODES) + ".")
        if self.no_rel:
            w(f"- {len(self.no_rel)} chủ đề không có tài liệu liên quan nào trong pool, bị loại khỏi trung bình "
              "(quy ước TREC): " + ", ".join(self.no_rel) + ".")
        w("")

    def section_method(self) -> None:
        w = self.w
        judgments_file = ROOT / "judgments.py"
        has_outside_pool = (judgments_file.exists()
                            and "OUTSIDE_POOL = {}" not in judgments_file.read_text(encoding="utf-8"))
        if has_outside_pool:
            labels_note = ("Để giảm thiên lệch pool, bổ sung (1) một *lượt tìm thủ công* bằng từ khóa trên toàn bộ chunk "
                           f"(`eval/{ROOT.name}/judgments.py`, `OUTSIDE_POOL`) và (2) gộp nhãn giữa các chủ đề cùng "
                           "nhu cầu thông tin nhưng khác cách hỏi (`SAME_AS`). ")
        else:
            labels_note = (f"Nhãn chỉ lấy từ pool (`eval/{ROOT.name}/judgments.py`), không bổ sung lượt tìm thủ công "
                           "ngoài pool. ")

        w("## 1. Phương pháp")
        w("")
        w("Theo mô hình đánh giá Cranfield / TREC:")
        w("")
        w(f"- **Bộ kiểm thử**: kho = {len(titles())} tài liệu có bản số đã chỉ mục; {len(self.topics)} chủ đề trong "
          f"`eval/{ROOT.name}/topics.jsonl`, mỗi chủ đề có truy vấn và *tiêu chí liên quan* (narrative) viết trước "
          "khi chạy. Chủ đề trải đều các lĩnh vực của kho và 7 kiểu truy vấn (bảng 3, 4).")
        w(f"- **Run**: mỗi chế độ trả top-{DEPTH} tài liệu (mỗi tài liệu lấy đoạn khớp nhất, `bestPerDocument`), "
          "lưu ở định dạng run TREC `out/run.<chế độ>.trec`.")
        w(f"- **Nhãn liên quan (qrels)**: gộp top-{POOL_DEPTH} của cả ba chế độ (pooling depth {POOL_DEPTH}), chấm theo "
          "tài liệu ở 3 mức: 2 = rất liên quan (trình bày trực tiếp chủ đề), 1 = liên quan một phần, 0 = không. "
          + labels_note
          + "Tài liệu chưa chấm coi là không liên quan, nên Recall@100 và MAP là ước lượng theo pool. "
          f"Nhóm G có tài liệu đích xác định trước (luôn mức 2). Số cặp chưa chấm trong top-{POOL_DEPTH}: "
          f"{self.unjudged}.")
        w("- **Chỉ số**: tính bằng `pytrec_eval` (bản C của `trec_eval`) qua `ir-measures`: nDCG@10 (chỉ số chính, "
          "dùng nhãn nhiều mức), MAP@100, P@5, P@10, MRR@10, Recall@100, R-Prec, Success@1; Judged@10 kiểm tra độ phủ "
          "nhãn (< 1 khi chế độ trả ít hơn 10 tài liệu). "
          "Với nhãn nhị phân, mức ≥ 1 là liên quan.")
        w("- **Kiểm định**: phép thử hoán vị ghép cặp hai phía (100.000 hoán vị) trên điểm từng chủ đề, "
          "hiệu chỉnh Holm cho 3 phép so sánh; khoảng tin cậy 95% của chênh lệch bằng bootstrap.")
        w("- Kiểm lại độc lập: `trec_eval -m ndcg_cut.10 -m map -m P.5,10 -m recip_rank out/qrels.trec "
          "out/run.hybrid.trec`.")
        w("")

    def section_summary(self) -> None:
        w, mean = self.w, self.mean
        w("## 2. Kết quả tổng hợp")
        w("")
        w(f"Trung bình trên {len(self.ids)} chủ đề có đáp án.")
        w("")
        w("| Chỉ số | " + " | ".join(m.upper() for m in MODES) + " |")
        w("|---|" + "---:|" * len(MODES))
        for ms in MEASURES:
            key = str(ms)
            values = {m: mean(m, key) for m in MODES}
            top = max(values.values())
            # In đậm giá trị cao nhất (trừ Judged@10: chỉ là độ phủ nhãn)
            cells = [f"**{v:.3f}**" if v == top and key != "Judged@10" else f"{v:.3f}" for v in values.values()]
            w(f"| {LABELS[key]} | " + " | ".join(cells) + " |")
        w("")

    def section_significance(self) -> None:
        w, per, ids = self.w, self.per, self.ids
        w("### Kiểm định ý nghĩa (nDCG@10 và MAP@100)")
        w("")
        w("| Chỉ số | So sánh | Chênh lệch TB | KTC 95% | p (hoán vị) | p (Holm) | Kết luận (α = 0,05) |")
        w("|---|---|---:|---|---:|---:|---|")
        comparisons = (("hybrid", "tfidf"), ("hybrid", "vector"), ("vector", "tfidf"))
        for key in (MAIN, "AP@100"):
            raw = {(a, b): randomization_test([per[a][key][q] for q in ids], [per[b][key][q] for q in ids])
                   for a, b in comparisons}
            adjusted = holm(raw)
            for a, b in comparisons:
                diffs = [per[a][key][q] - per[b][key][q] for q in ids]
                lo, hi = bootstrap_ci(diffs)
                verdict = "khác biệt có ý nghĩa" if adjusted[(a, b)] < 0.05 else "chưa đủ bằng chứng"
                w(f"| {LABELS[key]} | {a.upper()} − {b.upper()} | {statistics.fmean(diffs):+.3f} | "
                  f"[{lo:+.3f}, {hi:+.3f}] | {raw[(a, b)]:.4f} | {adjusted[(a, b)]:.4f} | {verdict} |")
        w("")

    def section_by_group(self) -> None:
        w, mean = self.w, self.mean
        w("## 3. Theo kiểu truy vấn (nDCG@10 / MRR@10)")
        w("")
        w("| Nhóm | Số chủ đề | " + " | ".join(m.upper() for m in MODES) + " |")
        w("|---|---:|" + "---|" * len(MODES))
        for group, label in GROUPS.items():
            qs = [t["id"] for t in self.evaluated if t["group"] == group]
            if qs:
                cells = [f"{mean(m, MAIN, qs):.3f} / {mean(m, 'RR@10', qs):.3f}" for m in MODES]
                w(f"| {group}. {label} | {len(qs)} | " + " | ".join(cells) + " |")
        w("")

    def section_by_domain(self) -> None:
        w, mean = self.w, self.mean
        w("## 4. Theo lĩnh vực (nDCG@10)")
        w("")
        w("| Lĩnh vực | Số chủ đề | " + " | ".join(m.upper() for m in MODES) + " |")
        w("|---|---:|" + "---:|" * len(MODES))
        for domain, label in DOMAINS.items():
            qs = [t["id"] for t in self.evaluated if t["domain"] == domain]
            if qs:
                w(f"| {label} | {len(qs)} | " + " | ".join(f"{mean(m, MAIN, qs):.3f}" for m in MODES) + " |")
        w("")

    def section_known_item(self) -> None:
        w = self.w
        w("## 5. Tìm đúng tài liệu (nhóm G)")
        w("")
        w("Thứ hạng của tài liệu đích (– = ngoài top-100).")
        w("")
        w("| Mã | Truy vấn | Tài liệu đích | " + " | ".join(m.upper() for m in MODES) + " |")
        w("|---|---|---|" + "---:|" * len(MODES))
        ranks: dict[str, list[int | None]] = {m: [] for m in MODES}
        for t in [t for t in self.topics if t["group"] == "G"]:
            wanted = targets(t, self.names)
            cells = []
            for m in MODES:
                ranked = [r["documentId"] for r in self.runs[f"{t['id']}|{m}"]["results"]]
                rank = min((ranked.index(d) + 1 for d in wanted if d in ranked), default=None)
                ranks[m].append(rank)
                cells.append(str(rank) if rank else "–")
            w(f"| {t['id']} | {t['query'][:55]} | {self.names[wanted[0]][:40]} | " + " | ".join(cells) + " |")
        w("")
        w("| Chế độ | MRR tài liệu đích | Hit@1 | Hit@5 | Hit@10 |")
        w("|---|---:|---:|---:|---:|")
        for m in MODES:
            r = ranks[m]
            hits = [f"{sum(1 for x in r if x and x <= k)}/{len(r)}" for k in (1, 5, 10)]
            w(f"| {m.upper()} | {statistics.fmean(1 / x if x else 0 for x in r):.3f} | " + " | ".join(hits) + " |")
        w("")

    def section_no_answer(self) -> None:
        w = self.w
        w("## 6. Truy vấn không có đáp án (nhóm F)")
        w("")
        w("Các chế độ đều luôn trả kết quả, nên đánh giá khả năng *từ chối* qua điểm top-1: nếu điểm top-1 của câu "
          "không có đáp án thấp hơn hẳn câu có đáp án thì có thể đặt ngưỡng cắt.")
        w("")
        baseline = len(self.answerable) / len(self.topics)
        w(f"Mốc so sánh: coi mọi câu là có đáp án đã đúng {baseline:.0%}; ngưỡng chỉ có ích nếu vượt mốc này.")
        w("")
        w("| Chế độ | Có đáp án: trung vị [min–max] | Không đáp án: trung vị [min–max] | Ngưỡng tốt nhất "
          "| Độ chính xác phân loại |")
        w("|---|---|---|---:|---:|")
        no_answer = [t for t in self.topics if t["group"] == "F"]
        for m in MODES:
            answered_scores = self.top1_scores(self.answerable, m)
            no_answer_scores = self.top1_scores(no_answer, m)
            best_threshold, best_accuracy = self.best_threshold(answered_scores, no_answer_scores)
            if best_accuracy <= baseline + 1e-9:
                w(f"| {m.upper()} | {fmt_range(answered_scores)} | {fmt_range(no_answer_scores)} | – | "
                  f"không tốt hơn mốc ({baseline:.0%}) |")
            else:
                w(f"| {m.upper()} | {fmt_range(answered_scores)} | {fmt_range(no_answer_scores)} | "
                  f"{best_threshold:.3f} | {best_accuracy:.0%} |")
        w("")
        w("Ghi chú: ngưỡng chọn trên chính bộ này (lạc quan); điểm HYBRID là RRF chuẩn hoá theo thứ hạng, "
          "không phải xác suất.")
        w("")

    def top1_scores(self, topic_list: list[dict], mode: str) -> list[float]:
        """Điểm kết quả đầu tiên của từng chủ đề (0 nếu không có kết quả)."""
        scores = []
        for t in topic_list:
            results = self.runs[f"{t['id']}|{mode}"]["results"]
            scores.append(results[0]["score"] if results else 0.0)
        return scores

    @staticmethod
    def best_threshold(answered: list[float], no_answer: list[float]) -> tuple[float, float]:
        """Ngưỡng điểm top-1 phân loại có/không có đáp án chính xác nhất: (ngưỡng, độ chính xác)."""
        best_threshold, best_accuracy = 0.0, 0.0
        for threshold in sorted(set(answered + no_answer)):
            correct = sum(x >= threshold for x in answered) + sum(x < threshold for x in no_answer)
            accuracy = correct / (len(answered) + len(no_answer))
            if accuracy > best_accuracy:
                best_threshold, best_accuracy = threshold, accuracy
        return best_threshold, best_accuracy

    def section_latency(self) -> None:
        w = self.w
        latency_path = OUT / "latency.json"
        w("## 7. Thời gian phản hồi tại worker (ms, top-10)")
        w("")
        if latency_path.exists():
            latency = json.loads(latency_path.read_text(encoding="utf-8"))
            w(f"Mỗi (chủ đề, chế độ) gọi {REPEATS} lần; lần đầu là cache lạnh. Đo trên máy dev (CPU), chưa gồm "
              "Spring và mạng.")
            w("")
            w("| Chế độ | Lạnh p50 | Lạnh p95 | Nóng p50 | Nóng p95 | Max |")
            w("|---|---:|---:|---:|---:|---:|")
            for m in MODES:
                calls = [latency[f"{t['id']}|{m}"] for t in self.topics if f"{t['id']}|{m}" in latency]
                cold = [x[0] for x in calls]
                warm = [y for x in calls for y in x[1:]]
                w(f"| {m.upper()} | {percentile(cold, 50):.0f} | {percentile(cold, 95):.0f} | "
                  f"{percentile(warm, 50):.0f} | {percentile(warm, 95):.0f} | {max(cold + warm):.0f} |")
        else:
            p50 = {m: statistics.median(self.runs[t["id"] + "|" + m]["ms"] for t in self.topics) for m in MODES}
            w("Chưa đo (`python -m eval.ir_eval latency`). Thời gian của lượt chạy top-100 (một lần gọi, gồm cache "
              "lạnh): " + ", ".join(f"{m.upper()} p50 {p50[m]:.0f} ms" for m in MODES) + ".")
        w("")

    def section_per_topic(self) -> None:
        w = self.w
        w("## 8. Chi tiết từng chủ đề (nDCG@10)")
        w("")
        w("| Mã | Truy vấn | Số TL liên quan (mức 2) | " + " | ".join(m.upper() for m in MODES) + " |")
        w("|---|---|---:|" + "---:|" * len(MODES))
        for t in self.evaluated:
            relevant = self.qrels[t["id"]]
            query = t["query"][:60] + ("…" if len(t["query"]) > 60 else "")
            n_relevant = sum(g >= 1 for g in relevant.values())
            n_highly = sum(g == 2 for g in relevant.values())
            w(f"| {t['id']} | {query} | {n_relevant} ({n_highly}) | "
              + " | ".join(f"{self.per[m][MAIN][t['id']]:.2f}" for m in MODES) + " |")
        w("")

    def section_limitations(self) -> None:
        w = self.w
        w("## 9. Giới hạn")
        w("")
        w("- Nhãn do một người chấm (Claude) dựa trên nhan đề và đoạn trích khớp nhất; cần người rà lại, nên cho người "
          "thứ hai chấm lại một mẫu và tính Cohen's kappa (`python -m eval.ir_eval kappa <qrels người 2>`).")
        w(f"- Pool chỉ gồm 3 chế độ của cùng hệ thống, độ sâu {POOL_DEPTH}: tài liệu liên quan mà cả ba đều bỏ sót "
          "không được tính, nên Recall bị ước lượng cao.")
        w("- Chấm theo tài liệu, chưa đánh giá độ chính xác của trang/đoạn được định vị.")
        w(f"- {len(self.ids)} chủ đề cho độ nhạy thống kê vừa phải: chênh lệch nDCG@10 dưới khoảng 0,03–0,05 khó "
          "phát hiện.")
        w("")
        w("Tệp: `out/run.<chế độ>.trec`, `out/qrels.trec`, `out/per_topic.tsv`.")

    def report(self) -> str:
        self.header()
        self.section_method()
        self.section_summary()
        self.section_significance()
        self.section_by_group()
        self.section_by_domain()
        self.section_known_item()
        self.section_no_answer()
        self.section_latency()
        self.section_per_topic()
        self.section_limitations()
        return "\n".join(self.lines) + "\n"


def cmd_score(report: str) -> None:
    scorer = Scorer()
    scorer.write_files()
    Path(report).write_text(scorer.report(), encoding="utf-8")
    print("Đã ghi", report)


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else ""
    if cmd == "score":
        cmd_score(sys.argv[2] if len(sys.argv) > 2 else str(OUT / "report.md"))
    elif cmd == "kappa":
        cmd_kappa(sys.argv[2])
    elif cmd in ("run", "pool", "latency"):
        {"run": cmd_run, "pool": cmd_pool, "latency": cmd_latency}[cmd]()
    else:
        print(__doc__)
