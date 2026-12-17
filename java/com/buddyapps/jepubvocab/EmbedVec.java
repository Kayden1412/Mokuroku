package com.buddyapps.jepubvocab;

import android.content.Context;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Compact semantic vectors for JMdict words, generated from English glosses by
 * scripts/gen_embed_bin.py. Each vector is 96 signed int8 values scaled so its
 * peak component is 127; cosine similarity is unaffected by that scaling.
 * Stored in flat primitive arrays + open-addressed hash table to avoid
 * ~300k per-entry heap objects.
 */
final class EmbedVec {

    static final int DIM = 96;

    private static final int MAGIC = 0x4D4B4531; // "MKE1"
    private static byte[] vectors;
    private static byte[] keyBytes;
    private static int[] keyOffsets;
    private static int[] table;
    private static int tableMask;

    private EmbedVec() { }

    static synchronized void load(Context c) {
        if (vectors != null) return;
        try {
            InputStream is = c.getAssets().open("embed.bin");
            DataInputStream in = new DataInputStream(is);
            try {
                if (in.readInt() != MAGIC) return;
                int dim = in.readInt();
                int count = in.readInt();
                if (dim != DIM || count <= 0) return;

                byte[] vecs = new byte[count * DIM];
                int[] offsets = new int[count + 1];
                byte[] keys = new byte[Math.max(1024, count * 12)];
                int keyPos = 0;

                int cap = 1;
                while (cap < count * 2) cap <<= 1;
                int[] ht = new int[cap];
                Arrays.fill(ht, -1);
                int mask = cap - 1;

                for (int i = 0; i < count; i++) {
                    int len = in.readUnsignedShort();
                    if (keyPos + len > keys.length) {
                        keys = Arrays.copyOf(keys, Math.max(keys.length * 2, keyPos + len));
                    }
                    in.readFully(keys, keyPos, len);
                    offsets[i] = keyPos;
                    int h = hashBytes(keys, keyPos, len);
                    keyPos += len;
                    in.readFully(vecs, i * DIM, DIM);

                    int slot = h & mask;
                    while (ht[slot] != -1) {
                        slot = (slot + 1) & mask;
                    }
                    ht[slot] = i;
                }
                offsets[count] = keyPos;
                keyBytes = Arrays.copyOf(keys, keyPos);
                keyOffsets = offsets;
                table = ht;
                tableMask = mask;
                vectors = vecs;
            } finally {
                in.close();
            }
        } catch (IOException e) {
            // Leave vectors null on failure.
        }
    }

    static boolean isLoaded() {
        return vectors != null;
    }

    private static int hashBytes(byte[] b, int off, int len) {
        int h = 0x811c9dc5;
        for (int i = 0; i < len; i++) {
            h ^= (b[off + i] & 0xff);
            h *= 0x01000193;
        }
        h ^= (h >>> 16);
        return h;
    }

    private static int findIndex(String word) {
        if (vectors == null || word == null) return -1;
        byte[] target = word.getBytes(StandardCharsets.UTF_8);
        int len = target.length;
        int slot = hashBytes(target, 0, len) & tableMask;
        while (true) {
            int idx = table[slot];
            if (idx == -1) return -1;
            int off = keyOffsets[idx];
            int klen = keyOffsets[idx + 1] - off;
            if (klen == len && bytesEqual(keyBytes, off, target, len)) {
                return idx;
            }
            slot = (slot + 1) & tableMask;
        }
    }

    private static boolean bytesEqual(byte[] a, int aOff, byte[] b, int len) {
        for (int i = 0; i < len; i++) {
            if (a[aOff + i] != b[i]) return false;
        }
        return true;
    }

    /** Semantic vector of a dictionary-form word, or null when not covered. */
    static byte[] get(String word) {
        int idx = findIndex(word);
        if (idx < 0) return null;
        int start = idx * DIM;
        return Arrays.copyOfRange(vectors, start, start + DIM);
    }

    /** Allocation-free accumulation of {@code weight * vec(word)} into {@code out}. */
    static boolean accumulateInto(String word, double weight, double[] out) {
        int idx = findIndex(word);
        if (idx < 0) return false;
        int base = idx * DIM;
        for (int d = 0; d < DIM; d++) {
            out[d] += weight * vectors[base + d];
        }
        return true;
    }
}
