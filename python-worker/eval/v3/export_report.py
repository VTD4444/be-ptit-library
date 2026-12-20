"""
Gom báo cáo đánh giá v3 vào một thư mục riêng: Markdown đầy đủ + bảng LaTeX để dán vào file tex.

  python eval/v3/export_report.py "<thư mục đích>"
"""
import json
import re
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "out"

# Ký tự đặc biệt của LaTeX
TEX_ESC = {"\\": r"\textbackslash{}", "&": r"\&", "%": r"\%", "$": r"\$", "#": r"\#", "_": r"\_", "{": r"\{",
           "}": r"\}", "~": r"\textasciitilde{}", "^": r"\textasciicircum{}"}


def tex(cell: str) -> str:
    """Ô bảng Markdown -> LaTeX: escape ký tự đặc biệt, bỏ **in đậm**, `mã` -> \\texttt."""
    cell = cell.strip()
    code = re.fullmatch(r"`(.*)`", cell)
    body = "".join(TEX_ESC.get(ch, ch) for ch in (code.group(1) if code else cell))
    body = body.replace("**", "")
    if code:
        return r"\texttt{" + body.replace('"', "''") + "}"
    return body


def md_tables(md: str) -> list[tuple[str, list[str]]]:
    """Trả về (tiêu đề mục gần nhất, các dòng bảng) cho mỗi bảng Markdown."""
    heading, block, tables = "", [], []
    for line in md.splitlines() + [""]:
        if line.startswith("#"):
            heading = line.lstrip("#").strip()
        if line.startswith("|"):
            block.append(line)
        elif block:
            tables.append((heading, block))
            block = []
    return tables


def to_latex(heading: str, rows: list[str], label: str) -> str:
    """Bảng Markdown (dòng tiêu đề, dòng căn lề, các dòng dữ liệu) -> môi trường table của LaTeX."""
    cells = [[c for c in r.strip().strip("|").split("|")] for r in rows]
    header, align, body = cells[0], cells[1], cells[2:]
    spec = "".join("r" if a.strip().endswith(":") else "l" for a in align)
    lines = [r"\begin{table}[H]", r"\centering", r"\small", rf"\caption{{{tex(heading)}}}", rf"\label{{tab:{label}}}",
             r"\resizebox{\textwidth}{!}{%", rf"\begin{{tabular}}{{{spec}}}", r"\hline",
             " & ".join(r"\textbf{" + tex(h) + "}" for h in header) + r" \\", r"\hline"]
    lines += [" & ".join(tex(c) for c in r) + r" \\" for r in body]
    lines += [r"\hline", r"\end{tabular}}", r"\end{table}"]
    return "\n".join(lines)


def read_jsonl(path: Path) -> list[dict]:
    return [json.loads(x) for x in path.read_text(encoding="utf-8").splitlines() if x.strip()]


def export_reports(dest: Path) -> None:
    """Báo cáo xếp hạng + Boolean: gộp thành một file Markdown và tách bảng sang LaTeX."""
    parts = []
    for name, src, prefix in (("Xếp hạng", OUT / "report.md", "ir"), ("Boolean", OUT / "bool_report.md", "bool")):
        md = src.read_text(encoding="utf-8")
        parts.append(md)
        latex = [f"% Bang LaTeX sinh tu {src.name} (danh gia {name}); can goi \\usepackage{{graphicx,float}}", ""]
        for i, (heading, rows) in enumerate(md_tables(md), 1):
            latex += [f"% --- {heading}", to_latex(heading, rows, f"{prefix}-{i}"), ""]
        (dest / f"bang-{prefix}.tex").write_text("\n".join(latex), encoding="utf-8")
    (dest / "bao-cao-chi-tiet.md").write_text("\n\n---\n\n".join(parts), encoding="utf-8")


def export_query_list(dest: Path) -> None:
    """Danh sách 100 truy vấn (70 xếp hạng + 30 Boolean) dạng bảng Markdown."""
    topics = read_jsonl(ROOT / "topics.jsonl")
    bools = read_jsonl(ROOT / "bool_topics.jsonl")
    lines = ["# Danh sách 100 truy vấn đánh giá (bộ v3)", "", f"## {len(topics)} chủ đề xếp hạng", "",
             "| Mã | Nhóm | Lĩnh vực | Truy vấn | Tiêu chí liên quan |", "|---|---|---|---|---|"]
    lines += [f"| {t['id']} | {t['group']} | {t['domain']} | {t['query']} | {t['narrative']} |" for t in topics]
    lines += ["", f"## {len(bools)} truy vấn Boolean", "", "| Mã | Loại | Truy vấn | Ý định |", "|---|---|---|---|"]
    lines += [f"| {t['id']} | {t['category']} | `{t['query']}` | {t['intent']} |" for t in bools]
    (dest / "danh-sach-truy-van.md").write_text("\n".join(lines) + "\n", encoding="utf-8")


def copy_data_files(dest: Path) -> None:
    for f in ("per_topic.tsv", "bool_per_topic.tsv", "bool_errors.json", "qrels.trec", "latency.json"):
        if (OUT / f).exists():
            shutil.copy(OUT / f, dest / f)
    for f in ("topics.jsonl", "bool_topics.jsonl", "qrels.tsv"):
        shutil.copy(ROOT / f, dest / f)


def main() -> None:
    dest = Path(sys.argv[1])
    dest.mkdir(parents=True, exist_ok=True)
    export_reports(dest)
    export_query_list(dest)
    copy_data_files(dest)
    print("Đã xuất vào", dest)


if __name__ == "__main__":
    main()
