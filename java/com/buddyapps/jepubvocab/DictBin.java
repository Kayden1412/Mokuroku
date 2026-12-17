package com.buddyapps.jepubvocab;

import android.content.Context;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Loads the precompiled LOUDS trie and JMdict entry table from
 * {@code assets/dict.bin}. This replaces the runtime parsing of
 * {@code jmdict.txt} and {@code jiten_rank.txt} and eliminates any large
 * HashMap allocation on cold start.
 *
 * <p>Nodes are numbered in breadth-first order, with each node's children
 * occupying one contiguous id range sorted by label. A LOUDS bitvector plus a
 * sampled select0 index recovers that range in a few word reads, so the old
 * {@code firstChild}/{@code nextSibling} int arrays (6 MB) are gone. Per-node
 * data is a 16-bit label, one flags/POS byte, and a 24-bit Jiten rank.
 *
 * <p>The JMDict entry table is offset-indexed: forms map to entry ids through
 * a sorted uint24 array and a packed {@code entryBlob}, and entry data is only
 * decoded when a lookup actually needs it. The full JMdict (219k entries,
 * 467k forms) needs 24-bit form→entry ids and 32-bit blob offsets.
 */
final class DictBin {

    private static final int MAGIC = 0x4D4B4435; // "MKD5"
    static final byte FLAG_WORD = 1;
    static final byte FLAG_STEM = 2;

    // --- LOUDS trie ---
    int[] root;        // root[65536]: BFS node id for each UTF-16 char, or -1
    int[] louds;       // LOUDS bitvector, MSB first, one bit per child + 0 per node
    int[] select;      // select0 sample positions (zero #1, #(1+SAMPLE), ...)
    int selectSample;  // nodes between select samples
    char[] labels;     // labels[nodeCount]: character label per node
    byte[] meta;       // meta[nodeCount]: bit0 word, bit1 stem, bits2..5 POS
    byte[] rank24;     // rank24[nodeCount * 3]: Jiten rank as uint24

    // --- JMDict entry table ---
    byte[] formNodeId24;   // sorted uint24 trie node ids for JMdict forms
    int[] formToEntry;     // entry id for each JMdict form
    short[] entryConds;    // deinflection conditions bitmask per entry
    byte[] entryContent;   // one bit per entry: 1 = has a content POS
    int[] entryOffsets;    // byte offsets into entryBlob
    byte[] entryBlob;      // packed UTF-8: word\0reading\0pos\0glosses

    int nodeCount;
    int formCount;
    int entryCount;

    private DictBin() { }

    /**
     * Loads {@code assets/dict.bin}. Returns null on failure rather than
     * crashing, so the app can keep working without the precompiled data.
     */
    static DictBin load(Context c) {
        try {
            InputStream is = c.getAssets().open("dict.bin");
            // Buffered: the loader does ~10M small reads on the full JMdict.
            DataInputStream in = new DataInputStream(
                    new java.io.BufferedInputStream(is, 1 << 16));
            try {
                return read(in);
            } finally {
                in.close();
            }
        } catch (IOException e) {
            return null;
        }
    }

    private static int u24(byte[] a, int i) {
        return ((a[i] & 0xFF) << 16) | ((a[i + 1] & 0xFF) << 8) | (a[i + 2] & 0xFF);
    }

    private static int[] readInts(DataInputStream in, int count) throws IOException {
        byte[] buf = new byte[count * 4];
        in.readFully(buf);
        int[] out = new int[count];
        ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN).asIntBuffer().get(out);
        return out;
    }

    private static char[] readChars(DataInputStream in, int count) throws IOException {
        byte[] buf = new byte[count * 2];
        in.readFully(buf);
        char[] out = new char[count];
        ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN).asCharBuffer().get(out);
        return out;
    }

    private static short[] readShorts(DataInputStream in, int count) throws IOException {
        byte[] buf = new byte[count * 2];
        in.readFully(buf);
        short[] out = new short[count];
        ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN).asShortBuffer().get(out);
        return out;
    }

    static DictBin read(DataInputStream in) throws IOException {
        int magic = in.readInt();
        if (magic != MAGIC) throw new IOException("Bad dict.bin magic");

        DictBin d = new DictBin();

        // -- Section 1: LOUDS trie --
        d.nodeCount = in.readInt();
        int rootSize = in.readInt(); // always 65536

        d.root = readInts(in, rootSize);

        int loudsWords = in.readInt();
        d.louds = readInts(in, loudsWords);

        int selectCount = in.readInt();
        d.selectSample = in.readInt();
        d.select = readInts(in, selectCount);

        d.labels = readChars(in, d.nodeCount);

        d.meta = new byte[d.nodeCount];
        in.readFully(d.meta);

        d.rank24 = new byte[d.nodeCount * 3];
        in.readFully(d.rank24);

        // -- Section 2: JMDict entry table --
        d.formCount = in.readInt();
        d.formNodeId24 = new byte[d.formCount * 3];
        in.readFully(d.formNodeId24);

        d.formToEntry = new int[d.formCount];
        byte[] fe = new byte[d.formCount * 3];
        in.readFully(fe);
        for (int i = 0, p = 0; i < d.formCount; i++, p += 3) {
            d.formToEntry[i] = ((fe[p] & 0xFF) << 16) | ((fe[p + 1] & 0xFF) << 8) | (fe[p + 2] & 0xFF);
        }

        d.entryCount = in.readInt();
        d.entryConds = readShorts(in, d.entryCount);

        d.entryContent = new byte[(d.entryCount + 7) / 8];
        in.readFully(d.entryContent);

        d.entryOffsets = readInts(in, d.entryCount + 1);

        int blobLen = in.readInt();
        d.entryBlob = new byte[blobLen];
        in.readFully(d.entryBlob);

        return d;
    }

    // ---- LOUDS traversal ----

    /** Position of the k-th zero bit (1-based) in the LOUDS bitvector. */
    private int select0(int k) {
        int j = (k - 1) / selectSample;
        int pos = select[j];
        int need = (k - 1) - j * selectSample;
        while (need > 0) {
            pos = nextZero(pos + 1);
            need--;
        }
        return pos;
    }

    /** First zero bit at or after {@code from}, or -1 past the end. */
    private int nextZero(int from) {
        int wi = from >>> 5;
        int off = from & 31;
        while (wi < louds.length) {
            int z = Integer.numberOfLeadingZeros(~louds[wi] << off);
            if (z < 32) return (wi << 5) + off + z;
            wi++;
            off = 0;
        }
        return -1;
    }

    /**
     * Returns the child of {@code node} labeled {@code c}, or -1. Children of a
     * node occupy {@code [first, first + count)} in the BFS id space and are
     * sorted by label, so this is a binary search.
     */
    int child(int node, char c) {
        if (node <= 0 || node >= nodeCount) return -1;
        int zCur = select0(node);
        int zNext = nextZero(zCur + 1);
        int first = zCur - node + 2;
        int count = zNext - zCur - 1;
        if (count <= 0) return -1;
        if (count <= 16) {
            int end = first + count;
            for (int i = first; i < end; i++) {
                char lc = labels[i];
                if (lc == c) return i;
                if (lc > c) return -1;
            }
            return -1;
        }
        int lo = first;
        int hi = first + count - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            char mc = labels[mid];
            if (mc < c) lo = mid + 1;
            else if (mc > c) hi = mid - 1;
            else return mid;
        }
        return -1;
    }

    /** Returns the trie node for the full string, or -1 if not in the trie. */
    int lookup(String word) {
        if (word == null || word.isEmpty()) return -1;
        int node = root[word.charAt(0)];
        for (int i = 1; i < word.length() && node > 0; i++) {
            node = child(node, word.charAt(i));
        }
        return node;
    }

    int rootNode(char c) {
        return c < root.length ? root[c] : -1;
    }

    /** Packed flags byte: bit0 = word, bit1 = stem. */
    byte flags(int node) {
        return node > 0 && node < nodeCount ? meta[node] : 0;
    }

    boolean isWord(int node) {
        return node > 0 && node < nodeCount && (meta[node] & FLAG_WORD) != 0;
    }

    boolean isStem(int node) {
        return node > 0 && node < nodeCount && (meta[node] & FLAG_STEM) != 0;
    }

    /** Coarse POS class for a node (0 = unknown). */
    byte pos(int node) {
        return node > 0 && node < nodeCount ? (byte) ((meta[node] >>> 2) & 0x0F) : 0;
    }

    /** Jiten frequency rank for a node (0 = unranked). */
    int rank(int node) {
        return node > 0 && node < nodeCount ? u24(rank24, node * 3) : 0;
    }

    // ---- JMDict queries ----

    /**
     * Returns the JMDict entry index for a trie node, or -1 if the node
     * has no associated entry. formNodeId24 is sorted by the generator.
     */
    int entryFor(int node) {
        int lo = 0;
        int hi = formCount - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int mn = u24(formNodeId24, mid * 3);
            if (mn < node) lo = mid + 1;
            else if (mn > node) hi = mid - 1;
            else return formToEntry[mid];
        }
        return -1;
    }

    boolean isContentEntry(int eid) {
        return eid >= 0 && eid < entryCount
                && (entryContent[eid >> 3] & (0x80 >>> (eid & 7))) != 0;
    }

    int entryConditions(int eid) {
        return eid >= 0 && eid < entryCount ? entryConds[eid] & 0xFFFF : 0;
    }

    /**
     * Decodes the entry blob into 4 strings: [word, reading, pos, glosses].
     * Returns null if the entry id is invalid.
     */
    String[] entryFields(int eid) {
        if (eid < 0 || eid >= entryCount) return null;
        int from = entryOffsets[eid];
        int to = entryOffsets[eid + 1];
        if (from >= to || to > entryBlob.length) return null;
        try {
            String raw = new String(entryBlob, from, to - from, "UTF-8");
            return raw.split("\0", -1);
        } catch (Exception e) {
            return null;
        }
    }
}
