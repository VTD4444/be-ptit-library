"""
Danh gia tim kiem noi dung theo phuong phap Cranfield/TREC (bo v2, thu muc eval/v2).

  python -m eval.ir_eval run       # moi chu de x 3 che do: lay top-100 tai lieu, ghi out/runs.json + out/run.<mode>.trec
  python -m eval.ir_eval pool      # gop top-10 cua 3 che do (pool depth 10) -> out/pool.tsv: cac cap can cham (chua co trong qrels)
  python -m eval.ir_eval latency   # (tuy chon) do thoi gian: REPEATS lan goi top-10 moi chu de x che do -> out/latency.json
  python -m eval.ir_eval score [bao_cao.md]   # chi so trec_eval (pytrec_eval) + kiem dinh + bao cao Markdown
  python -m eval.ir_eval kappa qrels_nguoi2.tsv  # do dong thuan giua 2 nguoi cham (Cohen's kappa) tren cac cap chung

Du lieu (eval/v2):
  topics.jsonl  chu de: id, group, domain, query, narrative (tieu chi lien quan), target (nhom G: tai lieu dich)
  titles.json   document_id -> nhan de (cac tai lieu co ban so da chi muc)
  qrels.tsv     topic_id <TAB> document_id <TAB> grade <TAB> ghi chu  (0 khong lien quan, 1 lien quan, 2 rat lien quan)
                cap khong co trong qrels = khong lien quan (quy uoc pooling TREC)
"""
import json
import math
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

ROOT = Path(os.getenv("EVAL_DIR") or Path(__file__).resolve().parent / "v2").resolve()
OUT = ROOT / "out"
WORKER = os.getenv("WORKER_URL", "http://127.0.0.1:8000")
MODES = ("tfidf", "vector", "hybrid")
DEPTH = 100          # do sau run (de tinh MAP, R@100)
POOL_DEPTH = 10      # do sau pool de cham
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
MAIN = "nDCG@10"


# ---------------------------------------------------------------- du lieu

def topics() -> list[dict]:
    return [json.loads(x) for x in (ROOT / "topics.jsonl").read_text(encoding="utf-8").splitlines() if x.strip()]


def titles() -> dict[str, str]:
    return json.loads((ROOT / "titles.json").read_text(encoding="utf-8"))


def targets(t: dict, names: dict[str, str]) -> list[str]:
    ids = [d for d, name in names.items() if name in t.get("target", [])]
    if len(ids) != len(t.get("target", [])):
        sys.exit(f"{t['id']}: không ánh xạ được tài liệu đích {t['target']}")
    return ids


def load_qrels(path: Path | None = None) -> dict[str, dict[str, int]]:
    qrels: dict[str, dict[str, int]] = defaultdict(dict)
    path = path or ROOT / "qrels.tsv"
    if path.exists():
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.strip() and not line.startswith("#"):
                qid, doc, grade = line.split("\t")[:3]
                qrels[qid][doc] = int(grade)
    return qrels


def load_runs() -> dict:
    return json.loads((OUT / "runs.json").read_text(encoding="utf-8"))


def call(query: str, mode: str, limit: int) -> tuple[dict, float]:
    body = json.dumps({"query": query, "limit": limit, "bestPerDocument": True, "searchMode": mode,
                       "maxLocations": 1}).encode()
    req = urllib.request.Request(WORKER + "/api/search", data=body, headers={"Content-Type": "application/json"})
    t0 = time.perf_counter()
    with urllib.request.urlopen(req, timeout=600) as resp:
        data = json.loads(resp.read())
    return data, (time.perf_counter() - t0) * 1000


def wait_worker() -> None:
    if sys.platform == "win32":  # khong cho may ngu giua chung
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
    runs = json.loads(path.read_text(encoding="utf-8")) if path.exists() else {}  # chay tiep phan con thieu
    for t in topics():
        for mode in MODES:
            key = f"{t['id']}|{mode}"
            if key in runs:
                continue
            data, ms = call(t["query"], mode, DEPTH)
            runs[key] = {"usedMode": data["searchMode"], "ms": ms,
                         "results": [{"documentId": p["documentId"], "score": p["score"], "page": p["pageStart"],
                                      "snippet": p["snippet"]} for p in data["passages"]]}
            print(t["id"], mode, len(data["passages"]), f"{ms:.0f} ms", flush=True)
            path.write_text(json.dumps(runs, ensure_ascii=False, indent=1), encoding="utf-8")
    write_trec_runs(runs)


def write_trec_runs(runs: dict) -> None:
    """Dinh dang run chuan TREC: qid Q0 docid rank score tag (de kiem lai bang trec_eval goc)."""
    for mode in MODES:
        lines = []
        for t in topics():
            for rank, r in enumerate(runs.get(f"{t['id']}|{mode}", {}).get("results", []), 1):
                lines.append(f"{t['id']} Q0 {r['documentId']} {rank} {r['score']:.6f} {mode}")
        (OUT / f"run.{mode}.trec").write_text("\n".join(lines) + "\n", encoding="utf-8")


def cmd_pool() -> None:
    runs, names, judged = load_runs(), titles(), load_qrels()
    lines, n = [], 0
    for t in topics():
        seen: dict[str, dict] = {}
        for mode in MODES:
            for r in runs[f"{t['id']}|{mode}"]["results"][:POOL_DEPTH]:
                seen.setdefault(r["documentId"], r)
        for d in targets(t, names):
            seen.setdefault(d, {"snippet": "(tài liệu đích)", "page": None})
        todo = {d: r for d, r in seen.items() if d not in judged.get(t["id"], {})}
        if not todo:
            continue
        lines.append(f"### {t['id']} [{t['group']}] {t['query'][:200]}\n### tiêu chí: {t['narrative']}")
        for d, r in todo.items():
            snip = r["snippet"].replace("<mark>", "[").replace("</mark>", "]").replace("\n", " ")[:260]
            lines.append(f"{t['id']}\t{d}\t{names.get(d, '?')}\tp{r.get('page')}\t{snip}")
            n += 1
    (OUT / "pool.tsv").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(n, "cặp cần chấm ->", OUT / "pool.tsv")


def cmd_latency() -> None:
    wait_worker()
    path = OUT / "latency.json"
    lat = json.loads(path.read_text(encoding="utf-8")) if path.exists() else {}
    for t in topics():
        for mode in MODES:
            key = f"{t['id']}|{mode}"
            if key not in lat:
                lat[key] = [call(t["query"], mode, 10)[1] for _ in range(REPEATS)]
        path.write_text(json.dumps(lat, indent=0), encoding="utf-8")
        print(t["id"], flush=True)


# ---------------------------------------------------------------- thong ke

def randomization_test(a: list[float], b: list[float], n: int = 100000, seed: int = 7) -> float:
    """Phep thu hoan vi ghep cap hai phia (Smucker et al., CIKM 2007)."""
    d = np.array(a) - np.array(b)
    obs = abs(d.mean())
    rng = np.random.default_rng(seed)
    signs = rng.choice((-1.0, 1.0), size=(n, len(d)))
    return float(((np.abs((signs * d).mean(axis=1)) >= obs - 1e-12).sum() + 1) / (n + 1))


def bootstrap_ci(diffs: list[float], n: int = 10000, seed: int = 7) -> tuple[float, float]:
    rnd = random.Random(seed)
    means = sorted(statistics.fmean(rnd.choices(diffs, k=len(diffs))) for _ in range(n))
    return means[int(0.025 * n)], means[int(0.975 * n)]


def holm(pvals: dict) -> dict:
    order = sorted(pvals, key=pvals.get)
    adj, running = {}, 0.0
    for i, k in enumerate(order):
        running = max(running, min(1.0, (len(order) - i) * pvals[k]))
        adj[k] = running
    return adj


def kappa(pairs: list[tuple[int, int]], cats: list[int]) -> float:
    n = len(pairs)
    po = sum(a == b for a, b in pairs) / n
    pe = sum((sum(a == c for a, _ in pairs) / n) * (sum(b == c for _, b in pairs) / n) for c in cats)
    return (po - pe) / (1 - pe) if pe < 1 else 1.0


def cmd_kappa(other: str) -> None:
    a, b = load_qrels(), load_qrels(Path(other))
    pairs = [(a[q][d], b[q][d]) for q in b for d in b[q] if d in a.get(q, {})]
    if not pairs:
        sys.exit("Không có cặp chung")
    print(f"{len(pairs)} cặp chung; kappa 3 mức = {kappa(pairs, [0, 1, 2]):.3f}; "
          f"kappa nhị phân (>=1) = {kappa([(int(x >= 1), int(y >= 1)) for x, y in pairs], [0, 1]):.3f}")


# ---------------------------------------------------------------- score

def cmd_score(report: str) -> None:
    runs, names, qrels = load_runs(), titles(), load_qrels()
    tps = topics()
    for t in tps:  # tai lieu dich nhom G luon la muc 2
        for d in targets(t, names):
            qrels[t["id"]][d] = 2
    answerable = [t for t in tps if t["group"] != "F"]
    no_rel = [t["id"] for t in answerable if not any(g >= 1 for g in qrels[t["id"]].values())]
    evaluated = [t for t in answerable if t["id"] not in no_rel]
    ids = [t["id"] for t in evaluated]
    unjudged = sum(1 for t in answerable for m in MODES for r in runs[f"{t['id']}|{m}"]["results"][:POOL_DEPTH]
                   if r["documentId"] not in qrels[t["id"]])

    qrels_ir = {q: dict(v) for q, v in qrels.items() if q in ids}
    per: dict[str, dict[str, dict[str, float]]] = {}
    for mode in MODES:
        run = {q: {r["documentId"]: float(DEPTH - i) for i, r in enumerate(runs[f"{q}|{mode}"]["results"])} for q in ids}
        vals = defaultdict(dict)
        for m in ir_measures.iter_calc(MEASURES, qrels_ir, {q: v for q, v in run.items() if v}):
            vals[str(m.measure)][m.query_id] = m.value
        per[mode] = {str(ms): {q: vals[str(ms)].get(q, 0.0) for q in ids} for ms in MEASURES}
    mean = lambda mode, ms, qs=ids: statistics.fmean(per[mode][ms][q] for q in qs) if qs else float("nan")

    # trec format cho kiem lai
    (OUT / "qrels.trec").write_text("".join(f"{q} 0 {d} {g}\n" for q in sorted(qrels) for d, g in qrels[q].items()),
                                    encoding="utf-8")
    write_trec_runs(runs)
    with (OUT / "per_topic.tsv").open("w", encoding="utf-8") as f:
        f.write("topic\tgroup\tdomain\tmode\t" + "\t".join(LABELS[str(m)] for m in MEASURES) + "\n")
        for t in evaluated:
            for mode in MODES:
                f.write(f"{t['id']}\t{t['group']}\t{t['domain']}\t{mode}\t"
                        + "\t".join(f"{per[mode][str(m)][t['id']]:.4f}" for m in MEASURES) + "\n")

    out: list[str] = []
    w = out.append
    best = max(MODES, key=lambda m: mean(m, MAIN))
    n_judg = sum(len(v) for q, v in qrels.items())
    w(f"# Đánh giá hiệu quả truy hồi – tìm kiếm nội dung (bộ {ROOT.name})")
    w("")
    w(f"Ngày chạy: {time.strftime('%d/%m/%Y %H:%M')} · {len(tps)} chủ đề ({len(answerable)} có đáp án, "
      f"{len(tps) - len(answerable)} không có đáp án) · {len(titles())} tài liệu trong kho · {n_judg} nhãn "
      f"({sum(1 for v in qrels.values() for g in v.values() if g >= 1)} cặp liên quan)")
    w("")
    w("## Tóm tắt")
    w("")
    w(f"- Chỉ số chính nDCG@10: **{best.upper()} cao nhất ({mean(best, MAIN):.3f})**; "
      + ", ".join(f"{m.upper()} {mean(m, MAIN):.3f}" for m in MODES if m != best) + ".")
    w(f"- MAP@100: " + ", ".join(f"{m.upper()} {mean(m, 'AP@100'):.3f}" for m in MODES)
      + f"; MRR@10: " + ", ".join(f"{m.upper()} {mean(m, 'RR@10'):.3f}" for m in MODES) + ".")
    if no_rel:
        w(f"- {len(no_rel)} chủ đề không có tài liệu liên quan nào trong pool, bị loại khỏi trung bình (quy ước TREC): "
          + ", ".join(no_rel) + ".")
    w("")

    w("## 1. Phương pháp")
    w("")
    w("Theo mô hình đánh giá Cranfield / TREC:")
    w("")
    w(f"- **Bộ kiểm thử**: kho = {len(titles())} tài liệu có bản số đã chỉ mục; {len(tps)} chủ đề trong "
      f"`eval/{ROOT.name}/topics.jsonl`, mỗi chủ đề có truy vấn và *tiêu chí liên quan* (narrative) viết trước khi chạy. "
      "Chủ đề trải đều các lĩnh vực của kho và 7 kiểu truy vấn (bảng 3, 4).")
    w(f"- **Run**: mỗi chế độ trả top-{DEPTH} tài liệu (mỗi tài liệu lấy đoạn khớp nhất, `bestPerDocument`), "
      "lưu ở định dạng run TREC `out/run.<chế độ>.trec`.")
    w(f"- **Nhãn liên quan (qrels)**: gộp top-{POOL_DEPTH} của cả ba chế độ (pooling depth {POOL_DEPTH}), chấm theo "
      "tài liệu ở 3 mức: 2 = rất liên quan (trình bày trực tiếp chủ đề), 1 = liên quan một phần, 0 = không. "
      + ("Để giảm thiên lệch pool, bổ sung (1) một *lượt tìm thủ công* bằng từ khóa trên toàn bộ chunk "
         f"(`eval/{ROOT.name}/judgments.py`, `OUTSIDE_POOL`) và (2) gộp nhãn giữa các chủ đề cùng nhu cầu thông tin "
         "nhưng khác cách hỏi (`SAME_AS`). " if (ROOT / "judgments.py").exists() and "OUTSIDE_POOL = {}" not in
         (ROOT / "judgments.py").read_text(encoding="utf-8") else
         f"Nhãn chỉ lấy từ pool (`eval/{ROOT.name}/judgments.py`), không bổ sung lượt tìm thủ công ngoài pool. ")
      + "Tài liệu chưa chấm coi là không liên quan, nên Recall@100 và MAP là ước lượng theo pool. "
      f"Nhóm G có tài liệu đích xác định trước (luôn mức 2). Số cặp chưa chấm trong top-{POOL_DEPTH}: {unjudged}.")
    w("- **Chỉ số**: tính bằng `pytrec_eval` (bản C của `trec_eval`) qua `ir-measures`: nDCG@10 (chỉ số chính, "
      "dùng nhãn nhiều mức), MAP@100, P@5, P@10, MRR@10, Recall@100, R-Prec, Success@1; Judged@10 kiểm tra độ phủ nhãn "
      "(< 1 khi chế độ trả ít hơn 10 tài liệu). "
      "Với nhãn nhị phân, mức ≥ 1 là liên quan.")
    w("- **Kiểm định**: phép thử hoán vị ghép cặp hai phía (100.000 hoán vị) trên điểm từng chủ đề, "
      "hiệu chỉnh Holm cho 3 phép so sánh; khoảng tin cậy 95% của chênh lệch bằng bootstrap.")
    w("- Kiểm lại độc lập: `trec_eval -m ndcg_cut.10 -m map -m P.5,10 -m recip_rank out/qrels.trec out/run.hybrid.trec`.")
    w("")

    w("## 2. Kết quả tổng hợp")
    w("")
    w(f"Trung bình trên {len(ids)} chủ đề có đáp án.")
    w("")
    w("| Chỉ số | " + " | ".join(m.upper() for m in MODES) + " |")
    w("|---|" + "---:|" * len(MODES))
    for ms in MEASURES:
        k = str(ms)
        vals = {m: mean(m, k) for m in MODES}
        top = max(vals.values())
        w(f"| {LABELS[k]} | " + " | ".join(f"**{v:.3f}**" if v == top and k != "Judged@10" else f"{v:.3f}"
                                         for v in vals.values()) + " |")
    w("")

    w("### Kiểm định ý nghĩa (nDCG@10 và MAP@100)")
    w("")
    w("| Chỉ số | So sánh | Chênh lệch TB | KTC 95% | p (hoán vị) | p (Holm) | Kết luận (α = 0,05) |")
    w("|---|---|---:|---|---:|---:|---|")
    for k in (MAIN, "AP@100"):
        comps = (("hybrid", "tfidf"), ("hybrid", "vector"), ("vector", "tfidf"))
        raw = {c: randomization_test([per[c[0]][k][q] for q in ids], [per[c[1]][k][q] for q in ids]) for c in comps}
        adj = holm(raw)
        for a, b in comps:
            diffs = [per[a][k][q] - per[b][k][q] for q in ids]
            lo, hi = bootstrap_ci(diffs)
            w(f"| {LABELS[k]} | {a.upper()} − {b.upper()} | {statistics.fmean(diffs):+.3f} | [{lo:+.3f}, {hi:+.3f}] | "
              f"{raw[(a, b)]:.4f} | {adj[(a, b)]:.4f} | {'khác biệt có ý nghĩa' if adj[(a, b)] < 0.05 else 'chưa đủ bằng chứng'} |")
    w("")

    w("## 3. Theo kiểu truy vấn (nDCG@10 / MRR@10)")
    w("")
    w("| Nhóm | Số chủ đề | " + " | ".join(m.upper() for m in MODES) + " |")
    w("|---|---:|" + "---|" * len(MODES))
    for g, label in GROUPS.items():
        qs = [t["id"] for t in evaluated if t["group"] == g]
        if qs:
            w(f"| {g}. {label} | {len(qs)} | " + " | ".join(f"{mean(m, MAIN, qs):.3f} / {mean(m, 'RR@10', qs):.3f}"
                                                         for m in MODES) + " |")
    w("")

    w("## 4. Theo lĩnh vực (nDCG@10)")
    w("")
    w("| Lĩnh vực | Số chủ đề | " + " | ".join(m.upper() for m in MODES) + " |")
    w("|---|---:|" + "---:|" * len(MODES))
    for d, label in DOMAINS.items():
        qs = [t["id"] for t in evaluated if t["domain"] == d]
        if qs:
            w(f"| {label} | {len(qs)} | " + " | ".join(f"{mean(m, MAIN, qs):.3f}" for m in MODES) + " |")
    w("")

    w("## 5. Tìm đúng tài liệu (nhóm G)")
    w("")
    w("Thứ hạng của tài liệu đích (– = ngoài top-100).")
    w("")
    w("| Mã | Truy vấn | Tài liệu đích | " + " | ".join(m.upper() for m in MODES) + " |")
    w("|---|---|---|" + "---:|" * len(MODES))
    ki = {m: [] for m in MODES}
    for t in [t for t in tps if t["group"] == "G"]:
        tg = targets(t, names)
        cells = []
        for m in MODES:
            ranked = [r["documentId"] for r in runs[f"{t['id']}|{m}"]["results"]]
            rank = min((ranked.index(d) + 1 for d in tg if d in ranked), default=None)
            ki[m].append(rank)
            cells.append(str(rank) if rank else "–")
        w(f"| {t['id']} | {t['query'][:55]} | {names[tg[0]][:40]} | " + " | ".join(cells) + " |")
    w("")
    w("| Chế độ | MRR tài liệu đích | Hit@1 | Hit@5 | Hit@10 |")
    w("|---|---:|---:|---:|---:|")
    for m in MODES:
        r = ki[m]
        w(f"| {m.upper()} | {statistics.fmean(1 / x if x else 0 for x in r):.3f} | "
          + " | ".join(f"{sum(1 for x in r if x and x <= k)}/{len(r)}" for k in (1, 5, 10)) + " |")
    w("")

    w("## 6. Truy vấn không có đáp án (nhóm F)")
    w("")
    w("Các chế độ đều luôn trả kết quả, nên đánh giá khả năng *từ chối* qua điểm top-1: nếu điểm top-1 của câu "
      "không có đáp án thấp hơn hẳn câu có đáp án thì có thể đặt ngưỡng cắt.")
    w("")
    base = len(answerable) / len(tps)
    w(f"Mốc so sánh: coi mọi câu là có đáp án đã đúng {base:.0%}; ngưỡng chỉ có ích nếu vượt mốc này.")
    w("")
    w("| Chế độ | Có đáp án: trung vị [min–max] | Không đáp án: trung vị [min–max] | Ngưỡng tốt nhất | Độ chính xác phân loại |")
    w("|---|---|---|---:|---:|")
    noans = [t for t in tps if t["group"] == "F"]
    for m in MODES:
        top1 = lambda ts: [runs[f"{t['id']}|{m}"]["results"][0]["score"] if runs[f"{t['id']}|{m}"]["results"] else 0.0
                           for t in ts]
        a, n = top1(answerable), top1(noans)
        best_thr, best_acc = 0.0, 0.0
        for thr in sorted(set(a + n)):
            acc = (sum(x >= thr for x in a) + sum(x < thr for x in n)) / (len(a) + len(n))
            if acc > best_acc:
                best_thr, best_acc = thr, acc
        fmt = lambda v: f"{statistics.median(v):.3f} [{min(v):.3f}–{max(v):.3f}]"
        if best_acc <= base + 1e-9:
            w(f"| {m.upper()} | {fmt(a)} | {fmt(n)} | – | không tốt hơn mốc ({base:.0%}) |")
        else:
            w(f"| {m.upper()} | {fmt(a)} | {fmt(n)} | {best_thr:.3f} | {best_acc:.0%} |")
    w("")
    w("Ghi chú: ngưỡng chọn trên chính bộ này (lạc quan); điểm HYBRID là RRF chuẩn hoá theo thứ hạng, không phải xác suất.")
    w("")

    lat_path = OUT / "latency.json"
    w("## 7. Thời gian phản hồi tại worker (ms, top-10)")
    w("")
    if lat_path.exists():
        lat = json.loads(lat_path.read_text(encoding="utf-8"))
        w(f"Mỗi (chủ đề, chế độ) gọi {REPEATS} lần; lần đầu là cache lạnh. Đo trên máy dev (CPU), chưa gồm Spring và mạng.")
        w("")
        w("| Chế độ | Lạnh p50 | Lạnh p95 | Nóng p50 | Nóng p95 | Max |")
        w("|---|---:|---:|---:|---:|---:|")
        for m in MODES:
            v = [lat[f"{t['id']}|{m}"] for t in tps if f"{t['id']}|{m}" in lat]
            cold, warm = [x[0] for x in v], [y for x in v for y in x[1:]]
            pc = lambda xs, p: float(np.percentile(xs, p)) if xs else float("nan")
            w(f"| {m.upper()} | {pc(cold, 50):.0f} | {pc(cold, 95):.0f} | {pc(warm, 50):.0f} | {pc(warm, 95):.0f} | "
              f"{max(cold + warm):.0f} |")
    else:
        p50 = {m: statistics.median(runs[t["id"] + "|" + m]["ms"] for t in tps) for m in MODES}
        w("Chưa đo (`python -m eval.ir_eval latency`). Thời gian của lượt chạy top-100 (một lần gọi, gồm cache lạnh): "
          + ", ".join(f"{m.upper()} p50 {p50[m]:.0f} ms" for m in MODES) + ".")
    w("")

    w("## 8. Chi tiết từng chủ đề (nDCG@10)")
    w("")
    w("| Mã | Truy vấn | Số TL liên quan (mức 2) | " + " | ".join(m.upper() for m in MODES) + " |")
    w("|---|---|---:|" + "---:|" * len(MODES))
    for t in evaluated:
        rel = qrels[t["id"]]
        w(f"| {t['id']} | {t['query'][:60]}{'…' if len(t['query']) > 60 else ''} | "
          f"{sum(g >= 1 for g in rel.values())} ({sum(g == 2 for g in rel.values())}) | "
          + " | ".join(f"{per[m][MAIN][t['id']]:.2f}" for m in MODES) + " |")
    w("")

    w("## 9. Giới hạn")
    w("")
    w("- Nhãn do một người chấm (Claude) dựa trên nhan đề và đoạn trích khớp nhất; cần người rà lại, nên cho người thứ hai "
      "chấm lại một mẫu và tính Cohen's kappa (`python -m eval.ir_eval kappa <qrels người 2>`).")
    w(f"- Pool chỉ gồm 3 chế độ của cùng hệ thống, độ sâu {POOL_DEPTH}: tài liệu liên quan mà cả ba đều bỏ sót không được "
      "tính, nên Recall bị ước lượng cao.")
    w("- Chấm theo tài liệu, chưa đánh giá độ chính xác của trang/đoạn được định vị.")
    w(f"- {len(ids)} chủ đề cho độ nhạy thống kê vừa phải: chênh lệch nDCG@10 dưới khoảng 0,03–0,05 khó phát hiện.")
    w("")
    w("Tệp: `out/run.<chế độ>.trec`, `out/qrels.trec`, `out/per_topic.tsv`.")
    Path(report).write_text("\n".join(out) + "\n", encoding="utf-8")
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
