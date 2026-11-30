"""Score hypothesis transcripts against a reference: WER plus recall of key terms.

Usage: python score.py reference.txt terms.txt hyp1.txt [hyp2.txt ...]
Normalisation: lower case, accents folded, punctuation removed, digits kept.
"""
import json, re, sys, unicodedata
from pathlib import Path


def norm(text: str) -> list[str]:
    text = unicodedata.normalize("NFKD", text.lower())
    text = "".join(c for c in text if not unicodedata.combining(c))
    text = re.sub(r"[^\w\s]", " ", text)
    return text.split()


def wer(ref: list[str], hyp: list[str]) -> tuple[float, int, int, int]:
    prev = list(range(len(hyp) + 1))
    ops = [(0, 0, j) for j in range(len(hyp) + 1)]  # (sub, del, ins)
    for i, r in enumerate(ref, 1):
        cur, cops = [i], [(0, i, 0)]
        for j, h in enumerate(hyp, 1):
            cands = [
                (prev[j - 1] + (r != h), (ops[j - 1][0] + (r != h), ops[j - 1][1], ops[j - 1][2])),
                (prev[j] + 1, (ops[j][0], ops[j][1] + 1, ops[j][2])),
                (cur[j - 1] + 1, (cops[j - 1][0], cops[j - 1][1], cops[j - 1][2] + 1)),
            ]
            d, o = min(cands, key=lambda c: c[0])
            cur.append(d); cops.append(o)
        prev, ops = cur, cops
    s, d, i = ops[-1]
    return prev[-1] / max(len(ref), 1), s, d, i


def main() -> None:
    ref = norm(Path(sys.argv[1]).read_text(encoding="utf-8"))
    terms = [t for t in Path(sys.argv[2]).read_text(encoding="utf-8").splitlines() if t.strip()]
    rows = []
    for path in sys.argv[3:]:
        text = Path(path).read_text(encoding="utf-8")
        hyp = norm(text)
        w, s, d, i = wer(ref, hyp)
        joined = " " + " ".join(hyp) + " "
        hits = [t for t in terms if " " + " ".join(norm(t)) + " " in joined]
        rows.append({"hyp": Path(path).stem, "wer": round(100 * w, 1), "sub": s, "del": d, "ins": i,
                     "words": len(hyp), "terms": f"{len(hits)}/{len(terms)}",
                     "missed": [t for t in terms if t not in hits]})
    print(json.dumps({"ref_words": len(ref), "rows": rows}, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
