"""Gom bao cao danh gia v3 vao mot thu muc rieng: Markdown day du + bang LaTeX de dan vao file tex.

  python eval/v3/export_report.py "<thu muc dich>"
"""
import json
import re
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "out"
DEST = Path(sys.argv[1])
DEST.mkdir(parents=True, exist_ok=True)

TEX_ESC = {"\\": r"\textbackslash{}", "&": r"\&", "%": r"\%", "$": r"\$", "#": r"\#", "_": r"\_", "{": r"\{",
           "}": r"\}", "~": r"\textasciitilde{}", "^": r"\textasciicircum{}"}


def tex(cell: str) -> str:
    cell = cell.strip()
    code = re.fullmatch(r"`(.*)`", cell)
    body = "".join(TEX_ESC.get(ch, ch) for ch in (code.group(1) if code else cell))
    body = body.replace("**", "")
    body = body.replace('"', "''") if code else body
    return r"\texttt{" + body + "}" if code else body


def md_tables(md: str):
    """Tra ve (tieu de muc gan nhat, cac dong bang) cho moi bang Markdown."""
    heading, block, out = "", [], []
    for line in md.splitlines() + [""]:
        if line.startswith("#"):
            heading = line.lstrip("#").strip()
        if line.startswith("|"):
            block.append(line)
        elif block:
            out.append((heading, block))
            block = []
    return out


def to_latex(heading: str, rows: list[str], label: str) -> str:
    cells = [[c for c in r.strip().strip("|").split("|")] for r in rows]
    header, align, body = cells[0], cells[1], cells[2:]
    spec = "".join("r" if a.strip().endswith(":") else "l" for a in align)
    lines = [r"\begin{table}[H]", r"\centering", r"\small", rf"\caption{{{tex(heading)}}}", rf"\label{{tab:{label}}}",
             r"\resizebox{\textwidth}{!}{%", rf"\begin{{tabular}}{{{spec}}}", r"\hline",
             " & ".join(r"\textbf{" + tex(h) + "}" for h in header) + r" \\", r"\hline"]
    lines += [" & ".join(tex(c) for c in r) + r" \\" for r in body]
    lines += [r"\hline", r"\end{tabular}}", r"\end{table}"]
    return "\n".join(lines)


parts = []
for name, src, prefix in (("Xếp hạng", OUT / "report.md", "ir"), ("Boolean", OUT / "bool_report.md", "bool")):
    md = src.read_text(encoding="utf-8")
    parts.append(md)
    latex = [f"% Bang LaTeX sinh tu {src.name} (danh gia {name}); can goi \\usepackage{{graphicx,float}}", ""]
    for i, (heading, rows) in enumerate(md_tables(md), 1):
        latex += [f"% --- {heading}", to_latex(heading, rows, f"{prefix}-{i}"), ""]
    (DEST / f"bang-{prefix}.tex").write_text("\n".join(latex), encoding="utf-8")

(DEST / "bao-cao-chi-tiet.md").write_text("\n\n---\n\n".join(parts), encoding="utf-8")

topics = [json.loads(x) for x in (ROOT / "topics.jsonl").read_text(encoding="utf-8").splitlines() if x.strip()]
bools = [json.loads(x) for x in (ROOT / "bool_topics.jsonl").read_text(encoding="utf-8").splitlines() if x.strip()]
lst = ["# Danh sách 100 truy vấn đánh giá (bộ v3)", "", f"## {len(topics)} chủ đề xếp hạng", "",
       "| Mã | Nhóm | Lĩnh vực | Truy vấn | Tiêu chí liên quan |", "|---|---|---|---|---|"]
lst += [f"| {t['id']} | {t['group']} | {t['domain']} | {t['query']} | {t['narrative']} |" for t in topics]
lst += ["", f"## {len(bools)} truy vấn Boolean", "", "| Mã | Loại | Truy vấn | Ý định |", "|---|---|---|---|"]
lst += [f"| {t['id']} | {t['category']} | `{t['query']}` | {t['intent']} |" for t in bools]
(DEST / "danh-sach-truy-van.md").write_text("\n".join(lst) + "\n", encoding="utf-8")

for f in ("per_topic.tsv", "bool_per_topic.tsv", "bool_errors.json", "qrels.trec", "latency.json"):
    if (OUT / f).exists():
        shutil.copy(OUT / f, DEST / f)
for f in ("topics.jsonl", "bool_topics.jsonl", "qrels.tsv"):
    shutil.copy(ROOT / f, DEST / f)
print("Đã xuất vào", DEST)
