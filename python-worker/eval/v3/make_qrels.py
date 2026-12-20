"""Chuyển nhãn chấm (eval/v3/judgments.py, theo vị trí trong out/pool.tsv) thành eval/v3/qrels.tsv."""
import importlib.util
import json
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("judgments", ROOT / "judgments.py")
J = importlib.util.module_from_spec(spec)
spec.loader.exec_module(J)

# Các vòng chấm: (tệp pool của vòng, nhãn theo vị trí trong pool đó)
#   vòng 1: pool ban đầu;
#   vòng 2: sau khi bổ sung đủ embedding (chỉ cặp mới);
#   vòng 3: sau khi nâng TFIDF_MAX_FEATURES lên 300000
ROUNDS = (("pool.r1.tsv", J.GRADES),
          ("pool.r2.tsv", getattr(J, "GRADES2", {})),
          ("pool.r3.tsv", getattr(J, "GRADES3", {})))


def read_pool(path: Path) -> dict[str, list[str]]:
    """pool.tsv -> {chủ đề: [document_id theo thứ tự]} (bỏ dòng tiêu đề "###")."""
    pool: dict[str, list[str]] = defaultdict(list)
    for line in path.read_text(encoding="utf-8").splitlines():
        if line and not line.startswith("#"):
            topic_id, doc = line.split("\t")[:2]
            pool[topic_id].append(doc)
    return pool


def main() -> None:
    names = json.loads((ROOT / "titles.json").read_text(encoding="utf-8"))
    by_title = defaultdict(list)
    for doc, title in names.items():
        by_title[title].append(doc)

    # 1) Nhãn trong pool: vị trí không được liệt kê = 0; vòng trước đã chấm thì giữ
    qrels: dict[str, dict[str, int]] = defaultdict(dict)
    for fname, grades in ROUNDS:
        path = ROOT / "out" / fname
        if not path.exists():
            continue
        for topic_id, docs in read_pool(path).items():
            given = grades[topic_id]
            assert max(given, default=-1) < len(docs), (fname, topic_id)
            for i, doc in enumerate(docs):
                qrels[topic_id].setdefault(doc, given.get(i, 0))

    # 2) Nhãn ngoài pool (khai báo theo nhan đề)
    for topic_id, extra in J.OUTSIDE_POOL.items():
        for title, grade in extra.items():
            for doc in by_title[title]:
                qrels[topic_id][doc] = max(qrels[topic_id].get(doc, 0), grade)

    # 3) Chủ đề cùng nhu cầu thông tin: lấy nhãn cao hơn của chủ đề kia
    base = {topic_id: dict(v) for topic_id, v in qrels.items()}
    for topic_id, others in J.SAME_AS.items():
        for other in others:
            for doc, grade in base[other].items():
                if grade > qrels[topic_id].get(doc, 0):
                    qrels[topic_id][doc] = grade

    lines = ["# topic\tdocument_id\tgrade\tnhan de (Claude cham theo pool top-10 cua 3 che do + luot tim thu cong; can nguoi ra soat)"]
    for topic_id in sorted(qrels):
        for doc, grade in sorted(qrels[topic_id].items(), key=lambda kv: -kv[1]):
            lines.append(f"{topic_id}\t{doc}\t{grade}\t{names.get(doc, '?')}")
    (ROOT / "qrels.tsv").write_text("\n".join(lines) + "\n", encoding="utf-8")

    n_labels = sum(len(v) for v in qrels.values())
    n_relevant = sum(1 for v in qrels.values() for g in v.values() if g >= 1)
    print(n_labels, "nhan;", n_relevant, "lien quan")


if __name__ == "__main__":
    main()
