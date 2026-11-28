#!/usr/bin/env python3
"""Build assets/embed.bin: compact int8 semantic vectors for JMdict words.

The vectors are derived from JMdict's English glosses with TF-IDF + a fixed
random projection. Words whose glosses share terms (eat/food, die/pass away)
end up close in vector space, which lets the offline book matcher catch
synonym/theme overlap without a server, a native library, or a large model
download. The projection is deterministic, so the asset is reproducible.

Usage: python3 scripts/gen_embed_bin.py
"""

import math
import os
import random
import re
import struct
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "data", "jmdict.txt")
OUT = os.path.join(ROOT, "assets", "embed.bin")

MAGIC = b"MKE1"
DIM = 96
VOCAB = 2048
MIN_DF = 3
SEED = 20261128

STOP = set("""
a an the to of in on at for with by from as is be been being are was were
and or but that this these those it its it's one two three first second
same also see also see ref refer reference word words japanese english
person people thing something someone anything anybody e.g esp especially
etc namely usually often sometimes may can will would should could
above below into out up down off over under again more most less very
much many few other another such only just even still yet here there
when where why how who whom whose which what while during after before
between through without within across around about against along behind
beyond despite except inside outside since until upon vs via per
""".split())

TOKEN = re.compile(r"[a-z][a-z'-]+")


def tokens_of(glosses: str) -> dict[str, int]:
    counts: dict[str, int] = {}
    for text in glosses.split("\x1f"):
        for raw in TOKEN.findall(text.lower()):
            w = raw.strip("'-")
            if len(w) < 3 or w in STOP:
                continue
            if w.endswith("ies") and len(w) > 5:
                w = w[:-3] + "y"
            elif w.endswith("s") and len(w) > 4 and not w.endswith("ss"):
                w = w[:-1]
            counts[w] = counts.get(w, 0) + 1
    return counts


def main() -> int:
    if not os.path.exists(SRC):
        print(f"missing {SRC}", file=sys.stderr)
        return 2

    entries: list[tuple[str, dict[str, int]]] = []
    df: dict[str, int] = {}
    with open(SRC, encoding="utf-8") as f:
        for line in f:
            fields = line.rstrip("\n").split("\t")
            if len(fields) < 4:
                continue
            forms = [x for x in fields[0].split(",") if x]
            if not forms:
                continue
            counts = tokens_of(fields[3])
            if not counts:
                continue
            entries.append((forms[0], counts))
            for tok in counts:
                df[tok] = df.get(tok, 0) + 1

    keep = sorted((t for t, n in df.items() if n >= MIN_DF),
                  key=lambda t: (-df[t], t))[:VOCAB]
    ids = {t: i for i, t in enumerate(keep)}
    n = len(entries)
    idf = {t: math.log((n + 1.0) / (1 + df[t])) + 1.0 for t in keep}

    rng = random.Random(SEED)
    scale = 1.0 / math.sqrt(DIM)
    proj = [[rng.gauss(0.0, 1.0) * scale for _ in range(DIM)] for _ in keep]

    vectors: list[tuple[str, bytes]] = []
    for word, counts in entries:
        sparse = [(ids[t], (1.0 + math.log(c)) * idf[t])
                  for t, c in counts.items() if t in ids]
        if not sparse:
            continue
        out = [0.0] * DIM
        for idx, w in sparse:
            row = proj[idx]
            for d in range(DIM):
                out[d] += w * row[d]
        norm = math.sqrt(sum(v * v for v in out))
        if norm <= 0:
            continue
        peak = max(abs(v) for v in out)
        if peak <= 0:
            continue
        quant = bytes((max(-127, min(127, int(round(v / peak * 127)))) & 0xFF)
                      for v in out)
        vectors.append((word, quant))

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "wb") as out:
        out.write(MAGIC)
        out.write(struct.pack(">ii", DIM, len(vectors)))
        for word, vec in vectors:
            raw = word.encode("utf-8")
            out.write(struct.pack(">H", len(raw)))
            out.write(raw)
            out.write(vec)

    size = os.path.getsize(OUT)
    print(f"wrote {len(vectors)} vectors ({DIM}d) to {OUT} "
          f"({size / 1024 / 1024:.2f} MB), gloss vocab={len(keep)}")

    # Sanity check: synonyms should be closer than unrelated words.
    by_word = {w: v for w, v in vectors}

    def cos(a: str, b: str) -> float:
        va, vb = by_word.get(a), by_word.get(b)
        if va is None or vb is None:
            return float("nan")
        sa = [x - 256 if x > 127 else x for x in va]
        sb = [x - 256 if x > 127 else x for x in vb]
        dot = sum(x * y for x, y in zip(sa, sb))
        na = math.sqrt(sum(x * x for x in sa))
        nb = math.sqrt(sum(y * y for y in sb))
        return dot / (na * nb) if na and nb else 0.0

    for a, b in [("死ぬ", "殺す"), ("食べる", "歩く"), ("美しい", "走る")]:
        print(f"  cos({a}, {b}) = {cos(a, b):.3f}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
