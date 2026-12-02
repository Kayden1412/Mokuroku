#!/usr/bin/env python3
"""Build assets/dict.bin: a LOUDS trie + packed JMdict/JitenRank binary.

Inputs:
  data/jmdict.txt     (or assets/jmdict.txt if not moved yet)
  data/jiten_rank.txt (or assets/jiten_rank.txt if not moved yet)

Output:
  assets/dict.bin

The trie used to serialise a flat-array structure (int32 firstChild +
int32 nextSibling + uint16 label + int32 rank per node, ~20 bytes/node).
This version stores the same tree as a level-order LOUDS bitvector plus a
select0 sample index, with dense per-node payloads:

  * children are numbered in breadth-first order and sorted by label, so a
    node's children occupy one contiguous id range;
  * the LOUDS bitvector (2*N-1 bits) plus a select0 sample every SAMPLE
    nodes recovers (firstChild, childCount) with rank/select arithmetic;
  * flags+POS share one byte, Jiten rank is a 24-bit integer.
  * form -> entry ids are 24-bit and entry blob offsets are 32-bit, so the
    full JMdict (219k entries, 467k forms, ~19 MB of glosses) fits.

That shrinks the trie from ~12.5 MB to ~5 MB at runtime.

Binary layout (big-endian):
  magic:          "MKD4" (4 bytes)

  -- Section 1: Trie --
  nodeCount:      int32 (node 0 is unused sentinel)
  rootSize:       int32 (always 65536: one slot per UTF-16 code unit)
  root:           int32[rootSize]  (root[c] = BFS node id for char c, or -1)
  loudsWords:     int32 (number of 32-bit words in the bitvector)
  louds:          uint32[loudsWords]
  selectCount:    int32
  selectSample:   int32 (SAMPLE, nodes per select sample)
  select:         uint32[selectCount]  (positions of zero #1, #(1+SAMPLE), ...)
  labels:         uint16[nodeCount]    (label per node; index 0 unused)
  meta:           byte[nodeCount]      (bit0=word, bit1=stem, bits2..5=POS)
  rank:           uint24[nodeCount]    (Jiten frequency rank)

  -- Section 2: JMDict entry table --
  formCount:      int32
  formNodeId:     uint24[formCount]    (sorted ascending)
  formToEntry:    uint24[formCount]
  entryCount:     int32
  entryConds:     uint16[entryCount]   (deinflection bitmask)
  entryContent:   byte[(entryCount+7)/8] (bit per entry, MSB first)
  entryOffsets:   uint32[entryCount + 1]
  blobLen:        int32
  entryBlob:      byte[blobLen]  (UTF-8: word\0reading\0pos\0glosses per entry)
"""

import os
import struct
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

SAMPLE = 16  # select0 sample interval (nodes)

NON_CONTENT_POS = {
    "particle",
    "conjunction",
    "interjection (kandoushi)",
    "copula",
    "pronoun",
    "prefix",
    "suffix",
    "numeric",
}

IRREGULAR_STEMS = ("来", "き", "こ", "く", "し", "さ", "せ", "す", "よ", "い")

FLAG_WORD = 1
FLAG_STEM = 2

# JitenRank lists whole phrases ("本の", "となりの") and inflected forms next to
# ordinary words. They are useful as ranks but must not become tokenizer word
# edges. Person names are the exception: the tokenizer needs them as one token
# so a name is not split into two common kanji words. The JMnedict bloom filter
# already in assets/ tells the two apart without shipping the name list.
PARTICLE_CHARS = set("はがをにでともへやかの")
_NAME_BLOOM = None
_NAME_BITS = 0
_NAME_HASHES = 0


def load_name_bloom() -> None:
    global _NAME_BLOOM, _NAME_BITS, _NAME_HASHES
    path = os.path.join(ROOT, "assets", "jmnedict.bloom")
    try:
        with open(path, "rb") as f:
            data = f.read()
    except OSError:
        return
    if data[:4] != b"MNBL" or len(data) < 12:
        return
    _NAME_BITS, _NAME_HASHES = struct.unpack(">II", data[4:12])
    _NAME_BLOOM = data[12:]


def _h1(s: str) -> int:
    h = 0
    for ch in s:
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    return h


def _h2(s: str) -> int:
    h = 0
    for ch in s:
        h = (131 * h + ord(ch)) & 0xFFFFFFFF
    return h | 1


def is_person_name(form: str) -> bool:
    if _NAME_BLOOM is None or len(form) < 2 or len(form) > 20:
        return False
    a = _h1(form)
    b = _h2(form)
    for i in range(_NAME_HASHES):
        bit = (a + i * b) & (_NAME_BITS - 1)
        if not (_NAME_BLOOM[bit >> 3] & (1 << (bit & 7))):
            return False
    return True

# Coarse POS classes used by Tokenizer's transition model. Must match the
# constants in Tokenizer.java.
POS_UNKNOWN = 0
POS_NOUN = 1
POS_VERB = 2
POS_ADJ = 3
POS_PARTICLE = 4
POS_AUX = 5
POS_ADVERB = 6
POS_CONJ = 7
POS_PRONOUN = 8
POS_AFFIX = 9
POS_INTERJ = 10
POS_NUM = 11
POS_EXPR = 12


def pick_input(name: str) -> str:
    p1 = os.path.join(ROOT, "data", name)
    if os.path.isfile(p1):
        return p1
    return os.path.join(ROOT, "assets", name)


def utf16_units(text: str) -> list[int]:
    """Java char units. Python iterates code points, Java iterates UTF-16 units.

    Without this, supplementary-plane characters (e.g. 𠮟る) overflow the
    65536-slot root table and the trie no longer matches Tokenizer.java.
    """
    raw = text.encode("utf-16-be", errors="surrogatepass")
    return [raw[i] << 8 | raw[i + 1] for i in range(0, len(raw), 2)]


def pos_conditions(pos_list: list[str]) -> int:
    # Must match DeinflectorRules constants exactly.
    V1, V5, VK, VS, VZ, ADJ_I, V = 3, 28, 32, 64, 128, 256, 255
    c = 0
    for p in pos_list:
        if p.startswith("Ichidan verb - zuru verb"):
            c |= VZ
        elif p.startswith("Ichidan verb"):
            c |= V1
        elif p.startswith("Godan verb"):
            c |= V5
        elif p.startswith("Kuru verb"):
            c |= VK
        elif p.startswith("suru verb") or p.startswith("su verb") or "aux. verb suru" in p or p == "copula":
            c |= VS
        elif p.startswith("adjective (keiyoushi)"):
            c |= ADJ_I
        elif "verb" in p:
            c |= V
    return c


def has_content_pos(pos_list: list[str]) -> bool:
    if not pos_list:
        return True
    for p in pos_list:
        if p in NON_CONTENT_POS or p.startswith("auxiliary") or p.startswith(" "):
            continue
        return True
    return False


def is_kanji_unit(u: int) -> bool:
    return (0x4E00 <= u <= 0x9FFF) or (0x3400 <= u <= 0x4DBF) or (0xF900 <= u <= 0xFAFF)


def has_kanji(s: str) -> bool:
    return any(is_kanji_unit(ord(c)) for c in s)


def pos_class(pos_list: list[str]) -> int:
    """One coarse POS class per form, used for transition scoring."""
    if pos_list and pos_list[0].startswith("expressions"):
        return POS_EXPR
    cls = POS_UNKNOWN
    for p in pos_list:
        if p.startswith("particle"):
            return POS_PARTICLE
        if p.startswith("auxiliary"):
            return POS_AUX
        if p.startswith("conjunction"):
            return POS_CONJ
        if p.startswith("pronoun"):
            return POS_PRONOUN
        if p.startswith("prefix") or p.startswith("suffix"):
            return POS_AFFIX
        if p.startswith("interjection"):
            return POS_INTERJ
        if p.startswith("numeric") or p.startswith("counter"):
            return POS_NUM
        if p.startswith("adverb"):
            cls = POS_ADVERB
        elif p.startswith("adjective"):
            if cls == POS_UNKNOWN:
                cls = POS_ADJ
        elif "verb" in p:
            if cls == POS_UNKNOWN:
                cls = POS_VERB
        elif p.startswith("noun") or "noun" in p:
            if cls == POS_UNKNOWN:
                cls = POS_NOUN
        elif p.startswith("expression"):
            cls = POS_EXPR
    return cls


# ---- Flat-array trie builder (only used at generation time) ----

class Trie:
    """Flat-array trie with linked-list children, used to build the tree."""

    def __init__(self, capacity: int = 230000):
        self.root = [-1] * 65536
        self.ch = [0] * capacity
        self.first = [-1] * capacity
        self.nxt = [-1] * capacity
        self.flags = [0] * capacity
        self.pos = [0] * capacity
        self.rank = [0] * capacity
        self.size = 1  # node 0 is unused sentinel
        # JMdict entry_id per node (-1 = no entry)
        self.entry_id = [-1] * capacity

    def _alloc(self, c: int) -> int:
        nid = self.size
        self.size += 1
        if nid >= len(self.ch):
            grow = max(nid + 1, len(self.ch) + len(self.ch) // 2)
            self.ch.extend([0] * (grow - len(self.ch)))
            self.first.extend([-1] * (grow - len(self.first)))
            self.nxt.extend([-1] * (grow - len(self.nxt)))
            self.flags.extend([0] * (grow - len(self.flags)))
            self.pos.extend([0] * (grow - len(self.pos)))
            self.rank.extend([0] * (grow - len(self.rank)))
            self.entry_id.extend([-1] * (grow - len(self.entry_id)))
        self.ch[nid] = c
        self.first[nid] = -1
        self.nxt[nid] = -1
        self.flags[nid] = 0
        self.pos[nid] = 0
        self.rank[nid] = 0
        self.entry_id[nid] = -1
        return nid

    def insert(self, word, word_rank: int, is_word: bool, is_stem: bool,
               eid: int = -1, word_pos: int = 0) -> int:
        """Insert a word into the trie. Returns the terminal node id."""
        units = utf16_units(word) if isinstance(word, str) else word
        if not units:
            return -1
        c0 = units[0]
        node = self.root[c0]
        if node < 0:
            node = self._alloc(c0)
            self.root[c0] = node
        for i in range(1, len(units)):
            c = units[i]
            child = self.first[node]
            while child >= 0 and self.ch[child] != c:
                child = self.nxt[child]
            if child < 0:
                child = self._alloc(c)
                self.nxt[child] = self.first[node]
                self.first[node] = child
            node = child
        if is_word:
            self.flags[node] |= FLAG_WORD
            if self.rank[node] == 0 or word_rank < self.rank[node]:
                self.rank[node] = word_rank
        if is_stem:
            self.flags[node] |= FLAG_STEM
        if is_word and word_pos and self.pos[node] == 0:
            self.pos[node] = word_pos
        if eid >= 0 and self.entry_id[node] < 0:
            self.entry_id[node] = eid
        return node

    def find(self, word) -> int:
        """Look up an existing node without creating anything (-1 when absent)."""
        units = utf16_units(word) if isinstance(word, str) else word
        if not units:
            return -1
        node = self.root[units[0]]
        if node < 0:
            return -1
        for i in range(1, len(units)):
            c = units[i]
            child = self.first[node]
            while child >= 0 and self.ch[child] != c:
                child = self.nxt[child]
            if child < 0:
                return -1
            node = child
        return node

    def set_rank(self, word, word_rank: int) -> bool:
        """Attach a frequency rank to an existing JMdict word node."""
        node = self.find(word)
        if node < 0 or (self.flags[node] & FLAG_WORD) == 0:
            return False
        if self.rank[node] == 0 or word_rank < self.rank[node]:
            self.rank[node] = word_rank
        return True

    def has_phrase_prefix(self, word) -> bool:
        """True when a particle follows a complete word inside `word`.

        "木の" (木 + の), "ひとりが" (ひとり + が) and "あいさつはぬきで"
        are phrases, not lexical units.
        """
        units = utf16_units(word) if isinstance(word, str) else word
        for i in range(1, len(units)):
            if chr(units[i]) in PARTICLE_CHARS:
                if i + 1 < len(units) and chr(units[i + 1]) in PARTICLE_CHARS:
                    continue
                if i == 1 and not is_kanji_unit(units[0]) and i < len(units) - 1:
                    continue
                node = self.find(units[:i])
                if node >= 0 and (self.flags[node] & FLAG_WORD):
                    return True
        return False


class BitWriter:
    """MSB-first bit packer into uint32 words, tracking bit positions."""

    def __init__(self):
        self.words: list[int] = []
        self.cur = 0
        self.fill = 0
        self.pos = 0

    def bit(self, b: int) -> None:
        self.cur = (self.cur << 1) | b
        self.fill += 1
        self.pos += 1
        if self.fill == 32:
            self.words.append(self.cur)
            self.cur = 0
            self.fill = 0

    def finish(self) -> None:
        if self.fill:
            self.words.append(self.cur << (32 - self.fill))
            self.cur = 0
            self.fill = 0


class Louds:
    """Level-order LOUDS view of the flat trie."""

    def __init__(self, trie: Trie):
        n = trie.size
        # Children of every old node, sorted by label so the id range is
        # ordered and can be binary-searched.
        children: list = [None] * n
        for i in range(1, n):
            lst = []
            c = trie.first[i]
            while c >= 0:
                lst.append(c)
                c = trie.nxt[c]
            if lst:
                lst.sort(key=lambda x: trie.ch[x])
                children[i] = lst

        root_pairs = [(c, trie.root[c]) for c in range(65536) if trie.root[c] >= 0]
        root_pairs.sort()

        # Assign new ids in breadth-first order, children contiguous per node.
        order_old = [0]
        new_of = [0] * n
        nid = 1
        for _, old in root_pairs:
            new_of[old] = nid
            nid += 1
            order_old.append(old)
        head = 1
        while head < len(order_old):
            kids = children[order_old[head]]
            if kids:
                for k in kids:
                    new_of[k] = len(order_old)
                    order_old.append(k)
            head += 1
        assert len(order_old) == n, (len(order_old), n, "unreachable nodes")

        # Bitvector: one 1 per child, one 0 closing each node's list.
        bw = BitWriter()
        zeros: list[int] = []
        for new_id in range(n):
            if new_id == 0:
                deg = len(root_pairs)
            else:
                kids = children[order_old[new_id]]
                deg = len(kids) if kids else 0
            for _ in range(deg):
                bw.bit(1)
            zeros.append(bw.pos)
            bw.bit(0)
        bw.finish()

        self.n = n
        self.words = bw.words
        self.zeros = zeros
        self.samples = zeros[::SAMPLE]
        self.order_old = order_old
        self.new_of = new_of
        self.root = [-1] * 65536
        for c, old in root_pairs:
            self.root[c] = new_of[old]

        self.labels = [0] * n
        self.meta = [0] * n
        self.rank = [0] * n
        for i in range(1, n):
            old = order_old[i]
            self.labels[i] = trie.ch[old]
            self.meta[i] = (trie.flags[old] & 3) | ((trie.pos[old] & 0xF) << 2)
            self.rank[i] = trie.rank[old]

    # --- reference traversal over the stored arrays (generation checks) ---

    def child_range(self, node: int) -> tuple[int, int]:
        if node <= 0 or node >= self.n:
            return (-1, 0)
        # zeros[k-1] closes node k-1's list; zeros[k] closes node k's list.
        z_cur = self.zeros[node - 1]
        z_next = self.zeros[node]
        first = z_cur - node + 2
        count = z_next - z_cur - 1
        return (first, count)

    def child(self, node: int, c: int) -> int:
        first, count = self.child_range(node)
        if count <= 0:
            return -1
        lo, hi = first, first + count - 1
        while lo <= hi:
            mid = (lo + hi) >> 1
            mc = self.labels[mid]
            if mc < c:
                lo = mid + 1
            elif mc > c:
                hi = mid - 1
            else:
                return mid
        return -1

    def lookup(self, word: str) -> int:
        units = utf16_units(word)
        if not units:
            return -1
        node = self.root[units[0]]
        if node < 0:
            return -1
        for i in range(1, len(units)):
            node = self.child(node, units[i])
            if node < 0:
                return -1
        return node


def pack_u24(values) -> bytes:
    out = bytearray(len(values) * 3)
    for i, v in enumerate(values):
        out[3 * i] = (v >> 16) & 0xFF
        out[3 * i + 1] = (v >> 8) & 0xFF
        out[3 * i + 2] = v & 0xFF
    return bytes(out)


def main() -> int:
    jmdict_path = pick_input("jmdict.txt")
    jiten_path = pick_input("jiten_rank.txt")
    out_path = os.path.join(ROOT, "assets", "dict.bin")

    trie = Trie()
    entries_blob = bytearray()
    entry_offsets = [0]
    entry_conds: list[int] = []
    entry_content: list[int] = []
    seen_forms: set[str] = set()

    # --- Load JMDict ---
    form_node_ids: list[int] = []
    form_entry_ids: list[int] = []
    deferred_kana: list[tuple[str, int, int, int]] = []
    primary_kana_pos = {POS_PARTICLE, POS_AUX, POS_CONJ, POS_PRONOUN, POS_INTERJ}

    def add_jmdict_form(form: str, eid: int, cond: int, pcls: int) -> None:
        if form in seen_forms:
            return
        seen_forms.add(form)
        nid = trie.insert(form, 0, True, False, eid, pcls)
        form_node_ids.append(nid)
        form_entry_ids.append(eid)
        if cond != 0:
            stem = form[:-1] if len(form) >= 2 else form
            trie.insert(stem, 0, False, True, -1, pcls)

    with open(jmdict_path, encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            fields = line.split("\t")
            if len(fields) < 4:
                continue
            forms = [x for x in fields[0].split(",") if x]
            if not forms:
                continue
            reading = fields[1]
            pos_str = fields[2]
            pos_list = pos_str.split(",") if pos_str else []
            glosses_str = fields[3]
            kana_primary = (len(fields) >= 5 and fields[4] == "1") or not any(has_kanji(fm) for fm in forms)

            eid = len(entry_conds)
            cond = pos_conditions(pos_list)
            pcls = pos_class(pos_list)
            entry_conds.append(cond)
            entry_content.append(1 if has_content_pos(pos_list) else 0)

            payload = f"{forms[0]}\0{reading}\0{pos_str}\0{glosses_str}".encode("utf-8")
            entries_blob.extend(payload)
            entry_offsets.append(len(entries_blob))

            for form in forms:
                if has_kanji(form) or kana_primary or pcls in primary_kana_pos:
                    add_jmdict_form(form, eid, cond, pcls)
                else:
                    deferred_kana.append((form, eid, cond, pcls))

    # Secondary kana readings of kanji-written words (e.g. 野->の, 羽->は, 琴->こと)
    # only register if no kana-primary word or particle already claimed the form.
    for form, eid, cond, pcls in deferred_kana:
        add_jmdict_form(form, eid, cond, pcls)

    # --- Load JitenRank ---
    load_name_bloom()
    with open(jiten_path, encoding="utf-8") as f:
        for line in f:
            tab = line.find("\t")
            if tab <= 0:
                continue
            w = line[:tab]
            r = int(line[tab + 1:].strip())
            if trie.set_rank(w, r):
                continue
            # Names are the only JitenRank-only forms worth keeping as words.
            if is_person_name(w) and not trie.has_phrase_prefix(w):
                trie.insert(w, r, True, False)

    # --- Irregular stems ---
    for s in IRREGULAR_STEMS:
        trie.insert(s, 0, False, True, -1, POS_VERB)

    # --- Convert to LOUDS and remap ids ---
    louds = Louds(trie)
    node_count = louds.n
    form_pairs = sorted((louds.new_of[nid], eid) for nid, eid in zip(form_node_ids, form_entry_ids))
    form_node_ids = [p[0] for p in form_pairs]
    form_entry_ids = [p[1] for p in form_pairs]

    entry_count = len(entry_conds)
    form_count = len(form_node_ids)
    assert entry_count < (1 << 24), f"Too many entries: {entry_count}"
    assert form_count < (1 << 24), f"Too many forms: {form_count}"
    assert node_count < (1 << 24), "node count does not fit uint24 form ids"

    # --- Write binary ---
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "wb") as out:
        out.write(b"MKD5")

        # -- Section 1: LOUDS trie --
        out.write(struct.pack(">II", node_count, 65536))
        out.write(struct.pack(">65536i", *louds.root))
        out.write(struct.pack(">I", len(louds.words)))
        out.write(struct.pack(f">{len(louds.words)}I", *louds.words))
        out.write(struct.pack(">II", len(louds.samples), SAMPLE))
        out.write(struct.pack(f">{len(louds.samples)}I", *louds.samples))
        out.write(struct.pack(f">{node_count}H", *louds.labels))
        out.write(bytes(louds.meta))
        out.write(pack_u24(louds.rank))

        # -- Section 2: JMDict entry table --
        out.write(struct.pack(">I", form_count))
        out.write(pack_u24(form_node_ids))
        out.write(pack_u24(form_entry_ids))
        out.write(struct.pack(">I", entry_count))
        out.write(struct.pack(f">{entry_count}H", *entry_conds))
        content_bits = bytearray((entry_count + 7) // 8)
        for i, v in enumerate(entry_content):
            if v:
                content_bits[i >> 3] |= 0x80 >> (i & 7)
        out.write(content_bits)
        out.write(struct.pack(f">{len(entry_offsets)}I", *entry_offsets))
        out.write(struct.pack(">I", len(entries_blob)))
        out.write(entries_blob)

    raw_bytes = os.path.getsize(out_path)
    with open(out_path, "rb") as f:
        gz_bytes = len(zlib.compress(f.read(), level=9))

    # --- Verification against the reference trie ---
    test_words = ["猫", "食べる", "引っ越す", "人々", "ありがとう", "私", "走る", "美しい"]
    errors = 0
    for w in test_words:
        node = louds.lookup(w)
        if node < 0:
            print(f"  VERIFY FAIL: {w} - LOUDS miss")
            errors += 1
            continue
        units = utf16_units(w)
        old = trie.root[units[0]]
        for u in units[1:]:
            c = trie.first[old]
            while c >= 0 and trie.ch[c] != u:
                c = trie.nxt[c]
            old = c
        assert old >= 0
        same = (louds.labels[node] == trie.ch[old]
                and louds.meta[node] == ((trie.flags[old] & 3) | ((trie.pos[old] & 0xF) << 2))
                and louds.rank[node] == trie.rank[old])
        if not same:
            print(f"  VERIFY FAIL: {w} - payload mismatch")
            errors += 1
            continue
        first, count = louds.child_range(node)
        print(f"  VERIFY OK: {w} -> node={node} flags={louds.meta[node] & 3} "
              f"pos={(louds.meta[node] >> 2) & 0xF} rank={louds.rank[node]} "
              f"children={count}@{first}")

    # Random cross-check over the form table.
    import random
    rng = random.Random(1234)
    sample_forms = list(seen_forms)
    rng.shuffle(sample_forms)
    for w in sample_forms[:3000]:
        node = louds.lookup(w)
        units = utf16_units(w)
        old = trie.root[units[0]]
        for u in units[1:]:
            c = trie.first[old]
            while c >= 0 and trie.ch[c] != u:
                c = trie.nxt[c]
            old = c
        if node < 0 or old < 0 or louds.labels[node] != trie.ch[old]:
            print(f"  RANDOM FAIL: {w}")
            errors += 1
            break

    print(
        f"\ndict.bin: nodes={node_count} forms={form_count} entries={entry_count} "
        f"raw={raw_bytes} ({raw_bytes / 1024 / 1024:.2f} MB) "
        f"deflated={gz_bytes} ({gz_bytes / 1024 / 1024:.2f} MB)"
    )
    if errors > 0:
        print(f"WARNING: {errors} verification failures!")
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
