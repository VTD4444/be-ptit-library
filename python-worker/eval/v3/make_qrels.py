"""Chuyen nhan cham (eval/v3/judgments.py, theo vi tri trong out/pool.tsv) thanh eval/v3/qrels.tsv."""
import importlib.util
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("judgments", ROOT / "judgments.py")
J = importlib.util.module_from_spec(spec)
spec.loader.exec_module(J)


def main() -> None:
    import json
    names = json.loads((ROOT / "titles.json").read_text(encoding="utf-8"))
    by_title = defaultdict(list)
    for d, t in names.items():
        by_title[t].append(d)
    qrels: dict[str, dict[str, int]] = defaultdict(dict)
    # vong 1: out/pool.r1.tsv + GRADES; vong 2 (sau khi bo sung du embedding): out/pool.r2.tsv + GRADES2 (chi cap moi)
    for fname, grades in (("pool.r1.tsv", J.GRADES), ("pool.r2.tsv", getattr(J, "GRADES2", {}))):
        path = ROOT / "out" / fname
        if not path.exists():
            continue
        pool: dict[str, list[str]] = defaultdict(list)
        for line in path.read_text(encoding="utf-8").splitlines():
            if line and not line.startswith("#"):
                q, d = line.split("\t")[:2]
                pool[q].append(d)
        for q, docs in pool.items():
            given = grades[q]
            assert max(given, default=-1) < len(docs), (fname, q)
            for i, d in enumerate(docs):
                qrels[q].setdefault(d, given.get(i, 0))
    for q, extra in J.OUTSIDE_POOL.items():
        for title, g in extra.items():
            for d in by_title[title]:
                qrels[q][d] = max(qrels[q].get(d, 0), g)
    base = {q: dict(v) for q, v in qrels.items()}
    for q, others in J.SAME_AS.items():
        for o in others:
            for d, g in base[o].items():
                if g > qrels[q].get(d, 0):
                    qrels[q][d] = g
    lines = ["# topic\tdocument_id\tgrade\tnhan de (Claude cham theo pool top-10 cua 3 che do + luot tim thu cong; can nguoi ra soat)"]
    for q in sorted(qrels):
        for d, g in sorted(qrels[q].items(), key=lambda kv: -kv[1]):
            lines.append(f"{q}\t{d}\t{g}\t{names.get(d, '?')}")
    (ROOT / "qrels.tsv").write_text("\n".join(lines) + "\n", encoding="utf-8")
    n = sum(len(v) for v in qrels.values())
    print(n, "nhan;", sum(1 for v in qrels.values() for g in v.values() if g >= 1), "lien quan")


if __name__ == "__main__":
    main()
