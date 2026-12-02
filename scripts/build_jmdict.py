#!/usr/bin/env python3
"""Build the embedded JMdict table (all entries) for the app.

Entries are written most-common first. gen_dict_bin.py maps each surface form
to the first entry that carries it, so this ordering decides which homograph a
word gets: without it 僕 would resolve to 僕(しもべ, "servant") instead of
僕(ぼく, "I") and every common form with a rare homograph would inherit the
rare entry's part of speech and gloss.
"""
import gzip
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "JMdict_e.gz"
OUT = ROOT / "data" / "jmdict.txt"


def priority_score(pri: set[str], pos: list[str], readings: list[str], is_uk: bool) -> int:
    """Rough commonness of an entry, used to order homographs."""
    score = 0
    if "ichi1" in pri:
        score = max(score, 1000)
    if "news1" in pri:
        score = max(score, 900)
    if "spec1" in pri:
        # 1-kana grammar particles/auxiliaries (は, が, の, で, に, て, だ...)
        # use spec1 rather than ichi1; rank them above kanji nouns like 野/羽/出.
        is_grammar = any(
            p.startswith("particle") or p.startswith("auxiliary") or p == "copula"
            for p in pos
        )
        if is_grammar and any(len(r) == 1 for r in readings):
            score = max(score, 1100)
        else:
            score = max(score, 800)
    if "gai1" in pri:
        score = max(score, 700)
    for p in pri:
        if len(p) == 4 and p.startswith("nf") and p[2:].isdigit():
            score = max(score, 600 - int(p[2:]))
    if "ichi2" in pri:
        score = max(score, 500)
    if "news2" in pri:
        score = max(score, 400)
    if "spec2" in pri:
        score = max(score, 300)
    if "gai2" in pri:
        score = max(score, 200)
    # Within the same priority tier, prefer entries usually written in kana
    # (事/こと over 琴/こと, 物/もの over 者/もの).
    if is_uk and score > 0:
        score += 50
    return score


entries = []
with gzip.open(SRC, "rb") as src:
    for _, el in ET.iterparse(src, events=("end",)):
        if el.tag != "entry":
            continue
        forms = [k.text for k in el.findall("./k_ele/keb") if k.text]
        readings = [r.text for r in el.findall("./r_ele/reb") if r.text]
        if readings:
            pri = {p.text for p in el.iter("ke_pri") if p.text}
            pri |= {p.text for p in el.iter("re_pri") if p.text}
            pos = []
            glosses = []
            is_uk = False
            for sense in el.findall("./sense"):
                for p in sense.findall("./pos"):
                    if p.text and p.text not in pos:
                        pos.append(p.text)
                for m in sense.findall("./misc"):
                    if m.text == "word usually written using kana alone":
                        is_uk = True
                for g in sense.findall("./gloss"):
                    text = " ".join("".join(g.itertext()).split())
                    if text and text not in glosses:
                        glosses.append(text)
                    if len(glosses) >= 3:
                        break
                if len(glosses) >= 3:
                    break
            kana_primary = "1" if (is_uk or not forms) else "0"
            entries.append((priority_score(pri, pos, readings, is_uk), [
                ",".join(forms + readings),
                readings[0],
                ",".join(pos),
                "\x1f".join(glosses),
                kana_primary,
            ]))
        el.clear()

# Stable sort: common entries first, ties keep dictionary (ent_seq) order.
entries.sort(key=lambda e: -e[0])

OUT.parent.mkdir(parents=True, exist_ok=True)
with OUT.open("w", encoding="utf-8", newline="\n") as out:
    for _, fields in entries:
        out.write("\t".join(fields) + "\n")

print("entries=%d bytes=%d" % (len(entries), OUT.stat().st_size))
