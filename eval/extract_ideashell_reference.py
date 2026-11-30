"""Turn an ideaShell export (.md) into a plain reference transcript.

Keeps only the speaker turns (the blocks after a `**Speaker NN**` line) and
drops the generated summary above them.
"""
import re, sys
from pathlib import Path

src, dst = Path(sys.argv[1]), Path(sys.argv[2])
out, inside = [], False
for line in src.read_text(encoding="utf-8").splitlines():
    if re.fullmatch(r"\*\*Speaker \d+\*\*", line.strip()):
        inside = True
        continue
    if not inside or re.fullmatch(r"\d{1,2}:\d{2}(:\d{2})?", line.strip()) or not line.strip():
        continue
    out.append(re.sub(r"\.(?=\S)", ". ", line.strip()))
dst.write_text("\n".join(out) + "\n", encoding="utf-8")
print(f"{len(' '.join(out).split())} words")
