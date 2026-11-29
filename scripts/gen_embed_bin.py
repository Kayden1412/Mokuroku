#!/usr/bin/env python3
"""Build assets/embed.bin: compact int8 semantic vectors for JMdict words.

The vectors are derived from JMdict's English glosses with TF-IDF + a fixed
random projection. Words whose glosses share terms (eat/food, die/pass away)
end up close in vector space, which lets the offline book matcher catch
synonym/theme overlap without a server, a native library, or a large model
download. The projection is deterministic, so the asset is reproducible.

Source: JMdict_e.gz from https://www.edrdg.org/pub/Nihongo/JMdict_e.gz, plus
data/jmdict.txt (the original common-word subset, which fixes the projection
so existing vectors stay identical) and data/jiten_rank.txt (Jiten Global
frequency list) to pick the most useful entries when the cap is below the
full dictionary. JMdict_e.gz is not stored in the repo; download it before
regenerating.

Usage: python3 scripts/gen_embed_bin.py
"""

import gzip
import math
import os
import random
import re
import struct
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC_GZ = os.path.join(ROOT, "JMdict_e.gz")
BASE_TXT = os.path.join(ROOT, "data", "jmdict.txt")
RANKS = os.path.join(ROOT, "data", "jiten_rank.txt")
OUT = os.path.join(ROOT, "assets", "embed.bin")

MAGIC = b"MKE1"
DIM = 96
VOCAB = 2048
MIN_DF = 3
SEED = 20261128
MAX_VECTORS = 100000
PRIORITY = {"ichi1", "news1", "spec1", "gai1"}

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


def read_subset() -> list[tuple[str, str]]:
    """Original common-word subset; its glosses define the vector projection."""
    if not os.path.exists(BASE_TXT):
        print(f"missing {BASE_TXT}", file=sys.stderr)
        return []
    entries: list[tuple[str, str]] = []
    with open(BASE_TXT, encoding="utf-8") as f:
        for line in f:
            fields = line.rstrip("\n").split("\t")
            if len(fields) < 4:
                continue
            forms = [x for x in fields[0].split(",") if x]
            if forms and tokens_of(fields[3]):
                entries.append((forms[0], fields[3]))
    return entries


def load_ranks() -> dict[str, int]:
    ranks: dict[str, int] = {}
    if not os.path.exists(RANKS):
        return ranks
    with open(RANKS, encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 2:
                continue
            try:
                ranks[parts[0]] = int(parts[1])
            except ValueError:
                pass
    return ranks


def read_full() -> list[tuple[str, str, bool, int]]:
    """(lemma, glosses, priority_tag, jiten_rank) for every JMdict entry."""
    if not os.path.exists(SRC_GZ):
        print(f"missing {SRC_GZ}; download JMdict_e.gz first", file=sys.stderr)
        return []

    ranks = load_ranks()
    entries: list[tuple[str, str, bool, int]] = []
    with gzip.open(SRC_GZ, "rb") as src:
        for _, el in ET.iterparse(src, events=("end",)):
            if el.tag != "entry":
                continue
            forms = [k.text for k in el.findall("./k_ele/keb") if k.text]
            readings = [r.text for r in el.findall("./r_ele/reb") if r.text]
            if not readings:
                el.clear()
                continue
            pri = {p.text for p in el.findall("./ke_pri") + el.findall("./r_ele/re_pri")
                   if p.text}
            glosses: list[str] = []
            for sense in el.findall("./sense"):
                for g in sense.findall("./gloss"):
                    text = " ".join("".join(g.itertext()).split())
                    if text and text not in glosses:
                        glosses.append(text)
                    if len(glosses) >= 3:
                        break
                if len(glosses) >= 3:
                    break
            if glosses:
                # Match dict.bin's lemma: first kanji form, else first reading.
                lemma = (forms + readings)[0]
                best = min((ranks.get(f, 10**9) for f in forms + readings),
                           default=10**9)
                entries.append((lemma, "\x1f".join(glosses),
                                bool(pri & PRIORITY), best))
            el.clear()
    return entries


def main() -> int:
    base = read_subset()
    if not base:
        return 2

    # Build the exact same projection as the original 16k-vector asset: the
    # gloss term vocabulary and IDF are computed from the common-word subset.
    df: dict[str, int] = {}
    for _, glosses in base:
        for tok in tokens_of(glosses):
            df[tok] = df.get(tok, 0) + 1
    keep = sorted((t for t, n in df.items() if n >= MIN_DF),
                  key=lambda t: (-df[t], t))[:VOCAB]
    ids = {t: i for i, t in enumerate(keep)}
    idf = {t: math.log((len(base) + 1.0) / (1 + df[t])) + 1.0 for t in keep}

    rng = random.Random(SEED)
    scale = 1.0 / math.sqrt(DIM)
    proj = [[rng.gauss(0.0, 1.0) * scale for _ in range(DIM)] for _ in keep]

    def vector(glosses: str) -> bytes | None:
        counts = tokens_of(glosses)
        sparse = [(ids[t], (1.0 + math.log(c)) * idf[t])
                  for t, c in counts.items() if t in ids]
        if not sparse:
            return None
        out = [0.0] * DIM
        for idx, w in sparse:
            row = proj[idx]
            for d in range(DIM):
                out[d] += w * row[d]
        norm = math.sqrt(sum(v * v for v in out))
        if norm <= 0:
            return None
        peak = max(abs(v) for v in out)
        if peak <= 0:
            return None
        return bytes((max(-127, min(127, int(round(v / peak * 127)))) & 0xFF)
                     for v in out)

    # The original subset comes first, so its vectors are bit-for-bit unchanged.
    # Like EmbedVec.load, a duplicate lemma keeps its last vector in the file.
    base_vectors: dict[str, bytes] = {}
    for word, glosses in base:
        vec = vector(glosses)
        if vec is not None:
            base_vectors[word] = vec
    vectors: list[tuple[str, bytes]] = list(base_vectors.items())
    seen: set[str] = set(base_vectors)

    # Then add the rest of JMdict: frequency-tagged words first, then the
    # most frequent Jiten-ranked words, then everything else in dictionary
    # order. The cap keeps the asset small enough for a phone APK.
    full = read_full()
    ordered = sorted(range(len(full)),
                     key=lambda i: (not full[i][2], full[i][3], i))
    for i in ordered:
        if len(vectors) >= MAX_VECTORS:
            break
        word, glosses, _, _ = full[i]
        if word in seen:
            continue
        vec = vector(glosses)
        if vec is not None:
            vectors.append((word, vec))
            seen.add(word)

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
