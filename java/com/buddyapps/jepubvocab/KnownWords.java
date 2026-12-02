package com.buddyapps.jepubvocab;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Known-word state: 0 unknown, 1 young, 2 mature. Manual overrides win over Anki. */
final class KnownWords {

    static final int UNKNOWN = 0;
    static final int YOUNG = 1;
    static final int MATURE = 2;

    private static final String PREFS = "mokuroku";
    private static final String KEY_DECK_IDS = "anki_deck_ids";
    private static final String KEY_DECK_NAMES = "anki_deck_names";
    private static final String KEY_WORD_FIELDS = "anki_word_fields";     // modelId:ord,ord;...
    private static final String KEY_READING_FIELDS = "anki_reading_fields";
    private static final String KEY_FIRST_FIELD = "anki_first_field_default";

    private static HashMap<String, Integer> manual; // word -> state
    private static HashMap<String, Integer> anki;   // word -> state
    private static HashMap<String, Integer> effective;

    private KnownWords() { }

    static synchronized void ensureLoaded(Context c) {
        if (manual != null && anki != null && effective != null) return;
        StorageDb db = new StorageDb(c.getApplicationContext());
        try {
            manual = db.loadKnownOverrides();
            anki = db.loadAnkiKnown();
        } finally {
            db.close();
        }
        rebuildEffective();
    }

    static synchronized void invalidate() {
        manual = null;
        anki = null;
        effective = null;
    }

    static synchronized int state(Context c, String word) {
        ensureLoaded(c);
        String w = normalize(word);
        Integer s = effective.get(w);
        if (s != null) return s;
        String sim = JMDict.similarityForm(w);
        if (sim != null) {
            s = effective.get(sim);
            if (s != null) return s;
        }
        return UNKNOWN;
    }

    static synchronized Map<String, Integer> snapshot(Context c) {
        ensureLoaded(c);
        return new HashMap<String, Integer>(effective);
    }

    /** Returns {mature, young, manual} counts for diagnostics. */
    static synchronized int[] counts(Context c) {
        ensureLoaded(c);
        int mature = 0, young = 0;
        for (Integer v : anki.values()) {
            if (v != null && v == MATURE) mature++;
            else if (v != null && v == YOUNG) young++;
        }
        return new int[]{mature, young, manual.size()};
    }

    static synchronized boolean hasAnyKnown(Context c) {
        ensureLoaded(c);
        return effective != null && !effective.isEmpty();
    }

    /** Read-only view for background computations; do not mutate. */
    static synchronized Map<String, Integer> effectiveMap(Context c) {
        ensureLoaded(c);
        return effective;
    }

    static int stateFromMap(Map<String, Integer> known, String word) {
        if (known == null || word == null) return UNKNOWN;
        String w = normalize(word);
        Integer s = known.get(w);
        if (s != null) return s;
        String sim = JMDict.similarityForm(w);
        if (sim != null) {
            s = known.get(sim);
            if (s != null) return s;
        }
        return UNKNOWN;
    }

    static synchronized void setManual(Context c, String word, int state) {
        ensureLoaded(c);
        String w = normalize(word);
        if (w.isEmpty()) return;
        if (state <= UNKNOWN) manual.remove(w); else manual.put(w, state);
        StorageDb db = new StorageDb(c.getApplicationContext());
        try {
            db.putKnownOverride(w, state);
        } finally {
            db.close();
        }
        rebuildEffective();
    }

    static synchronized int manualState(Context c, String word) {
        ensureLoaded(c);
        String w = normalize(word);
        Integer s = manual.get(w);
        if (s != null) return s;
        String sim = JMDict.similarityForm(w);
        if (sim != null) {
            s = manual.get(sim);
            if (s != null) return s;
        }
        return UNKNOWN;
    }

    static synchronized void replaceAnki(Context c, Map<String, Integer> states) {
        ensureLoaded(c);
        anki = new HashMap<String, Integer>();
        if (states != null) {
            for (Map.Entry<String, Integer> e : states.entrySet()) {
                String w = normalize(e.getKey());
                int s = e.getValue() == null ? UNKNOWN : e.getValue();
                if (!w.isEmpty() && s > UNKNOWN) {
                    Integer old = anki.get(w);
                    if (old == null || s > old) anki.put(w, s);
                }
            }
        }
        StorageDb db = new StorageDb(c.getApplicationContext());
        try {
            db.replaceAnkiKnown(anki);
        } finally {
            db.close();
        }
        rebuildEffective();
    }

    private static void rebuildEffective() {
        HashMap<String, Integer> out = new HashMap<String, Integer>();
        if (anki != null) out.putAll(anki);
        if (manual != null) {
            for (Map.Entry<String, Integer> e : manual.entrySet()) {
                if (e.getValue() > UNKNOWN) out.put(e.getKey(), e.getValue());
                else out.remove(e.getKey());
            }
        }
        effective = out;
    }

    static String normalize(String s) {
        return s == null ? "" : s.trim();
    }

    static Anki.Config loadConfig(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Anki.Config cfg = new Anki.Config();
        cfg.useFirstFieldWhenUnset = p.getBoolean(KEY_FIRST_FIELD, true);
        String ids = p.getString(KEY_DECK_IDS, "");
        String names = p.getString(KEY_DECK_NAMES, "");
        if (ids != null && !ids.isEmpty()) {
            for (String part : ids.split(",")) {
                try { cfg.deckIds.add(Long.parseLong(part.trim())); } catch (Throwable ignored) { }
            }
        }
        if (names != null && !names.isEmpty()) {
            for (String part : names.split("\u0001", -1)) {
                if (!part.isEmpty()) cfg.deckNames.add(part);
            }
        }
        parseFieldMap(p.getString(KEY_WORD_FIELDS, ""), cfg.wordFields);
        parseFieldMap(p.getString(KEY_READING_FIELDS, ""), cfg.readingFields);
        return cfg;
    }

    static void saveConfig(Context c, Anki.Config cfg) {
        SharedPreferences.Editor e = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        StringBuilder ids = new StringBuilder();
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < cfg.deckIds.size(); i++) {
            if (i > 0) { ids.append(','); names.append('\u0001'); }
            ids.append(cfg.deckIds.get(i));
            String n = i < cfg.deckNames.size() ? cfg.deckNames.get(i) : "";
            names.append(n == null ? "" : n);
        }
        e.putString(KEY_DECK_IDS, ids.toString());
        e.putString(KEY_DECK_NAMES, names.toString());
        e.putBoolean(KEY_FIRST_FIELD, cfg.useFirstFieldWhenUnset);
        e.putString(KEY_WORD_FIELDS, formatFieldMap(cfg.wordFields));
        e.putString(KEY_READING_FIELDS, formatFieldMap(cfg.readingFields));
        e.apply();
    }

    private static void parseFieldMap(String s, Map<Long, int[]> out) {
        out.clear();
        if (s == null || s.isEmpty()) return;
        for (String part : s.split(";")) {
            int colon = part.indexOf(':');
            if (colon <= 0) continue;
            try {
                long mid = Long.parseLong(part.substring(0, colon).trim());
                String[] ords = part.substring(colon + 1).split(",");
                ArrayListInt tmp = new ArrayListInt();
                for (String o : ords) {
                    if (o.trim().isEmpty()) continue;
                    tmp.add(Integer.parseInt(o.trim()));
                }
                if (tmp.size > 0) out.put(mid, tmp.toArray());
            } catch (Throwable ignored) { }
        }
    }

    private static String formatFieldMap(Map<Long, int[]> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Long, int[]> e : map.entrySet()) {
            if (e.getValue() == null || e.getValue().length == 0) continue;
            if (sb.length() > 0) sb.append(';');
            sb.append(e.getKey()).append(':');
            for (int i = 0; i < e.getValue().length; i++) {
                if (i > 0) sb.append(',');
                sb.append(e.getValue()[i]);
            }
        }
        return sb.toString();
    }

    private static final class ArrayListInt {
        int[] a = new int[4]; int size;
        void add(int v) { if (size == a.length) { int[] b = new int[a.length * 2]; System.arraycopy(a, 0, b, 0, size); a = b; } a[size++] = v; }
        int[] toArray() { int[] b = new int[size]; System.arraycopy(a, 0, b, 0, size); return b; }
    }
}
