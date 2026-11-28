package com.buddyapps.jepubvocab;

import android.content.Context;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;

/**
 * Compact semantic vectors for JMdict words, generated from English glosses by
 * scripts/gen_embed_bin.py. Each vector is 96 signed int8 values scaled so its
 * peak component is 127; cosine similarity is unaffected by that scaling.
 * Everything is read from assets/embed.bin into a small lookup table—no model
 * runtime, native library or network access.
 */
final class EmbedVec {

    static final int DIM = 96;

    private static final int MAGIC = 0x4D4B4531; // "MKE1"
    private static HashMap<String, byte[]> vectors;

    private EmbedVec() { }

    static synchronized void load(Context c) {
        if (vectors != null) return;
        HashMap<String, byte[]> loaded = new HashMap<String, byte[]>();
        try {
            InputStream is = c.getAssets().open("embed.bin");
            DataInputStream in = new DataInputStream(is);
            try {
                if (in.readInt() != MAGIC) return;
                int dim = in.readInt();
                int count = in.readInt();
                if (dim != DIM || count <= 0) return;
                for (int i = 0; i < count; i++) {
                    int len = in.readUnsignedShort();
                    byte[] raw = new byte[len];
                    in.readFully(raw);
                    byte[] vec = new byte[DIM];
                    in.readFully(vec);
                    loaded.put(new String(raw, StandardCharsets.UTF_8), vec);
                }
            } finally {
                in.close();
            }
        } catch (IOException e) {
            return;
        }
        vectors = loaded;
    }

    static boolean isLoaded() {
        return vectors != null;
    }

    /** Semantic vector of a dictionary-form word, or null when not covered. */
    static byte[] get(String word) {
        return vectors == null || word == null ? null : vectors.get(word);
    }
}
