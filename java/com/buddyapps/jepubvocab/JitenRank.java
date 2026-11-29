package com.buddyapps.jepubvocab;

import android.content.Context;

import java.util.HashMap;

/**
 * Word frequency ranks from Jiten's global frequency dictionary (CC BY-SA 4.0).
 * Lower rank means more frequent; rank_weight grows with rank so rare words
 * contribute more to the similarity matcher than common ones. Ranks are read
 * from the same precompiled trie as JMdict—no separate text file. Ranks are
 * cached because the full trie's sibling lists make repeated lookups costly.
 */
final class JitenRank {

    // Above the highest rank in the full Jiten global list (~412k), so words
    // the list does not cover sort as rare rather than mid-frequency.
    private static final int DEFAULT_RANK = 413000;
    private static final int OOV_RANK = 30000;
    private static final HashMap<String, Integer> CACHE = new HashMap<String, Integer>();

    private JitenRank() { }

    static void load(Context c) {
        JMDict.load(c);
    }

    static int rank(String word) {
        DictBin d = JMDict.dict();
        if (d == null || word == null) return DEFAULT_RANK;
        synchronized (CACHE) {
            Integer cached = CACHE.get(word);
            if (cached != null) return cached;
        }
        int node = d.lookup(word);
        int result;
        if (node < 0 || !d.isWord(node)) {
            result = OOV_RANK;
        } else {
            int r = d.rank[node];
            result = r > 0 ? r : DEFAULT_RANK; // JMdict-only word
        }
        synchronized (CACHE) {
            if (CACHE.size() >= 131072) CACHE.clear();
            CACHE.put(word, result);
        }
        return result;
    }

    static double weight(String word) {
        return Math.log(rank(word) + 2.0);
    }
}
