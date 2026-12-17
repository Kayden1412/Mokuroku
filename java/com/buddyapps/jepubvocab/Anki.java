package com.buddyapps.jepubvocab;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Reads decks, note types and card states from AnkiDroid's ContentProvider. */
final class Anki {

    static final String AUTHORITY = "com.ichi2.anki.flashcards";
    static final String PERMISSION = "com.ichi2.anki.permission.READ_WRITE_DATABASE";
    private static final Uri DECKS = Uri.parse("content://" + AUTHORITY + "/decks");
    private static final Uri MODELS = Uri.parse("content://" + AUTHORITY + "/models");
    private static final Uri NOTES = Uri.parse("content://" + AUTHORITY + "/notes");
    private static final Uri NOTES_V2 = Uri.parse("content://" + AUTHORITY + "/notes_v2");
    private static final Uri CARDS = Uri.parse("content://" + AUTHORITY + "/cards");

    private static final int NOTE_BATCH = 2500;
    private static final Pattern RE_BRACKET = Pattern.compile("\\[[^\\]]*\\]");
    private static final Pattern RE_PAREN_FULL = Pattern.compile("（[^）]*）");
    private static final Pattern RE_PAREN_HALF = Pattern.compile("\\([^)]*\\)");
    private static final Pattern RE_CURLY = Pattern.compile("【[^】]*】");
    private static final Pattern RE_SCRIPT_STYLE = Pattern.compile("(?is)<(script|style)[^>]*>.*?</\\1>");
    private static final Pattern RE_BR = Pattern.compile("(?is)<br\\s*/?>");
    private static final Pattern RE_TAG = Pattern.compile("(?is)<[^>]+>");
    private static final Pattern RE_SPLIT = Pattern.compile("[\\s,;、/|]+");

    static volatile String lastDiag = "";
    private static volatile int cardRows, noteRows, didFirst;
    private static volatile String lastError = "";
    private static volatile String cardTrace = "";

    /** One-shot report of what the Anki provider returns, for the sync dialog. */
    static String diagnose(Context c, Config cfg) {
        StringBuilder sb = new StringBuilder();
        try {
            List<Deck> ds = decks(c);
            sb.append("decks: ").append(ds.size()).append('\n');
            for (int i = 0; i < Math.min(6, ds.size()); i++) {
                sb.append("  ").append(ds.get(i).id).append("  ").append(ds.get(i).name).append('\n');
            }
            sb.append("cfg ids: ").append(cfg.deckIds).append('\n');
            sb.append("cfg names: ").append(cfg.deckNames).append('\n');
            sb.append("fields: ").append(cfg.wordFields).append(" read=")
                    .append(cfg.readingFields).append('\n');
            sb.append(q(c, CARDS, new String[]{"_id"}, null, null, "cards(id)"));
            if (!cfg.deckNames.isEmpty()) {
                sb.append(q(c, CARDS, new String[]{"note_id", "deck_id", "type", "queue", "interval"},
                        "deck:\"" + cfg.deckNames.get(0) + "\"", null, "cards(deck:)"));
            }
            sb.append(q(c, NOTES, new String[]{"_id", "mid"}, null, null, "notes(all)"));
            sb.append(q(c, NOTES_V2, new String[]{"_id", "mid"}, "1=1", null, "notes_v2"));
            List<Field> fs = fields(c);
            sb.append("models: ").append(fs.size()).append('\n');
            for (int i = 0; i < Math.min(6, fs.size()); i++) {
                Field f = fs.get(i);
                sb.append("  ").append(f.modelId).append(" #").append(f.ordinal)
                        .append(' ').append(f.modelName).append(" / ").append(f.name).append('\n');
            }
        } catch (Throwable e) {
            sb.append("diagnose failed: ").append(e).append('\n');
        }
        return sb.toString();
    }

    private static String q(Context c, Uri uri, String[] proj, String sel, String[] args, String label) {
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(uri, proj, sel, args, null);
            if (cur == null) return label + ": null cursor\n";
            int n = cur.getCount();
            StringBuilder sb = new StringBuilder(label + ": rows=" + n
                    + " cols=" + java.util.Arrays.toString(cur.getColumnNames()));
            if (cur.moveToFirst()) {
                sb.append(" first=[");
                for (int i = 0; i < cur.getColumnCount(); i++) {
                    if (i > 0) sb.append(',');
                    sb.append(cur.getString(i));
                }
                sb.append(']');
            }
            return sb.append('\n').toString();
        } catch (Throwable e) {
            return label + ": EX " + e.getClass().getSimpleName() + ": " + e.getMessage() + "\n";
        } finally {
            if (cur != null) try { cur.close(); } catch (Throwable ignored) { }
        }
    }

    private static String desc(Cursor cur) {
        if (cur == null) return "null";
        try {
            return "rows=" + cur.getCount() + " cols=" + java.util.Arrays.toString(cur.getColumnNames());
        } catch (Throwable e) {
            return "err=" + e;
        }
    }
    private static volatile String modelIds = "";

    static final int STATE_UNKNOWN = 0;
    static final int STATE_YOUNG = 1;
    static final int STATE_MATURE = 2;

    static final class Deck {
        final long id;
        final String name;
        Deck(long id, String name) { this.id = id; this.name = name == null ? "" : name; }
        @Override public String toString() { return name; }
    }

    static final class Field {
        final long modelId;
        final String modelName;
        final int ordinal;
        final String name;
        Field(long modelId, String modelName, int ordinal, String name) {
            this.modelId = modelId; this.modelName = modelName == null ? "" : modelName;
            this.ordinal = ordinal; this.name = name == null ? "" : name;
        }
        String label() { return modelName.isEmpty() ? name : modelName + " · " + name; }
    }

    static final class Config {
        ArrayList<Long> deckIds = new ArrayList<Long>();
        ArrayList<String> deckNames = new ArrayList<String>();
        // modelId -> field ordinals to read as word; empty means first field.
        HashMap<Long, int[]> wordFields = new HashMap<Long, int[]>();
        HashMap<Long, int[]> readingFields = new HashMap<Long, int[]>();
        boolean useFirstFieldWhenUnset = true;
    }

    private Anki() { }

    static boolean isAvailable(Context c) {
        try {
            ContentResolver cr = c.getContentResolver();
            Cursor cur = cr.query(DECKS, null, null, null, null);
            if (cur == null) return false;
            cur.close();
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    static List<Deck> decks(Context c) {
        ArrayList<Deck> out = new ArrayList<Deck>();
        Cursor cur = null;
        try {
            // Null projection: AnkiDroid versions differ in the column names
            // they expose (deck_id vs _id), so ask for everything and pick.
            cur = c.getContentResolver().query(DECKS, null, null, null, null);
            if (cur == null) return out;
            int idCol = col(cur, "deck_id", "_id", "id");
            int nameCol = col(cur, "deck_name", "name");
            while (cur.moveToNext()) {
                long id = idCol >= 0 ? cur.getLong(idCol) : -1;
                String name = nameCol >= 0 ? cur.getString(nameCol) : "";
                if (id >= 0 && name != null) out.add(new Deck(id, name));
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) try { cur.close(); } catch (Throwable ignored) { }
        }
        return out;
    }

    static List<Field> fields(Context c) {
        ArrayList<Field> out = new ArrayList<Field>();
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(MODELS, null, null, null, null);
            if (cur == null) return out;
            int idCol = col(cur, "_id", "mid", "id");
            int nameCol = col(cur, "name");
            int fieldsCol = col(cur, "field_names", "flds");
            while (cur.moveToNext()) {
                long mid = idCol >= 0 ? cur.getLong(idCol) : -1;
                String mname = nameCol >= 0 ? cur.getString(nameCol) : "";
                String fnames = fieldsCol >= 0 ? cur.getString(fieldsCol) : null;
                if (mid < 0 || fnames == null) continue;
                String[] parts = fnames.split("\\x1f", -1);
                for (int i = 0; i < parts.length; i++) {
                    String f = parts[i] == null ? "" : parts[i].trim();
                    if (!f.isEmpty()) out.add(new Field(mid, mname, i, f));
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) try { cur.close(); } catch (Throwable ignored) { }
        }
        return out;
    }

    /** Returns word -> STATE_YOUNG/STATE_MATURE based on selected decks/fields. */
    static Map<String, Integer> loadKnownWords(Context c, Config cfg) {
        HashMap<String, Integer> out = new HashMap<String, Integer>();
        lastDiag = "";
        if (cfg == null || cfg.deckIds.isEmpty()) {
            lastDiag = "no decks selected";
            return out;
        }
        noteRows = 0; modelIds = ""; lastError = ""; cardTrace = "";
        List<Deck> allDecks = decks(c);
        HashSet<Long> deckSet = expandDecks(cfg, allDecks);
        HashMap<Long, Integer> noteState = loadNoteStates(c, deckSet, allDecks);
        String cardInfo = "decks=" + deckSet.size() + " cardsSeen=" + cardRows
                + " didFirst=" + didFirst + " notesKnown=" + noteState.size();
        if (noteState.isEmpty()) {
            lastDiag = cardInfo + " err=" + lastError + " trace=" + cardTrace;
            return out;
        }
        // Read only notes referenced by selected-deck cards, in chunks. This
        // avoids scanning the whole notes table on large collections.
        ArrayList<Long> noteIds = new ArrayList<Long>(noteState.keySet());
        boolean ok = true;
        for (int i = 0; i < noteIds.size(); i += NOTE_BATCH) {
            int end = Math.min(noteIds.size(), i + NOTE_BATCH);
            StringBuilder sel = new StringBuilder("_id IN (");
            for (int j = i; j < end; j++) {
                if (j > i) sel.append(',');
                sel.append(noteIds.get(j).longValue());
            }
            sel.append(')');
            if (!queryNotes(c, sel.toString(), null, noteState, cfg, out)) {
                ok = false;
                break;
            }
        }
        if (!ok || out.isEmpty()) {
            // Provider rejected the selection, or it silently matched nothing:
            // fall back to the plain full scan so a sync never comes back empty.
            out.clear();
            queryNotes(c, null, null, noteState, cfg, out);
        }
        lastDiag = cardInfo + " notesRead=" + noteRows + " words=" + out.size()
                + " err=" + lastError + " trace=" + cardTrace
                + " fields=" + cfg.wordFields.size() + " readings=" + cfg.readingFields.size()
                + " firstField=" + cfg.useFirstFieldWhenUnset + " mids=" + modelIds;
        return out;
    }

    private static HashSet<Long> expandDecks(Config cfg, List<Deck> all) {
        HashSet<Long> deckSet = new HashSet<Long>(cfg.deckIds);
        if (cfg.deckNames.isEmpty()) return deckSet;
        for (String name : cfg.deckNames) {
            if (name == null || name.isEmpty()) continue;
            String prefix = name + "::";
            for (Deck d : all) {
                if (d.name.equals(name) || d.name.startsWith(prefix)) deckSet.add(d.id);
            }
        }
        return deckSet;
    }

    private static boolean queryNotes(Context c, String selection, String[] args,
                                      HashMap<Long, Integer> noteState, Config cfg,
                                      Map<String, Integer> out) {
        Cursor cur = null;
        if (selection != null) {
            // notes_v2 takes a real SQL selection, so `_id IN (...)` is an
            // indexed lookup. The plain `notes` endpoint takes an Anki search.
            try {
                cur = c.getContentResolver().query(NOTES_V2,
                        new String[]{"_id", "mid", "flds"}, selection, args, null);
            } catch (Throwable e) {
                cur = null;
                lastError = lastError + "[notesV2 " + e.getClass().getSimpleName() + ": " + e.getMessage() + "]";
            }
        }
        if (cur == null) {
            try {
                cur = c.getContentResolver().query(NOTES, null, null, null, null);
            } catch (Throwable e) {
                lastError = lastError + "[notes " + e.getClass().getSimpleName() + ": " + e.getMessage() + "]";
                return false;
            }
        }
        if (cur == null) return false;
        try {
            int idCol = col(cur, "_id");
            int midCol = col(cur, "mid");
            int fldsCol = col(cur, "flds");
            while (cur.moveToNext()) {
                noteRows++;
                long nid = idCol >= 0 ? cur.getLong(idCol) : -1;
                Integer st = noteState.get(nid);
                if (st == null) continue;
                long mid = midCol >= 0 ? cur.getLong(midCol) : -1;
                if (modelIds.length() < 80 && modelIds.indexOf("|" + mid + "|") < 0) {
                    modelIds = modelIds + "|" + mid + "|";
                }
                String flds = fldsCol >= 0 ? cur.getString(fldsCol) : null;
                if (flds == null) continue;
                String[] vals = flds.split("\\x1f", -1);
                for (String word : extractWords(vals, mid, cfg)) {
                    Integer old = out.get(word);
                    if (old == null || st > old) out.put(word, st);
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (cur != null) try { cur.close(); } catch (Throwable ignored) { }
        }
    }

    private static HashMap<Long, Integer> loadNoteStates(Context c, HashSet<Long> deckSet, List<Deck> allDecks) {
        HashMap<Long, Integer> out = new HashMap<Long, Integer>();
        cardRows = 0; didFirst = -1;
        if (deckSet == null || deckSet.isEmpty()) return out;
        // The cards endpoint takes an Anki *search* string, not SQL, so ask per
        // deck with `deck:"name"` instead of scanning the whole collection.
        String[] proj = new String[]{"note_id", "deck_id", "type", "queue", "interval"};
        HashSet<String> selectedNames = new HashSet<String>();
        for (Deck d : allDecks) {
            if (deckSet.contains(d.id) && !d.name.isEmpty()) selectedNames.add(d.name);
        }
        ArrayList<String> names = new ArrayList<String>();
        for (String name : selectedNames) {
            boolean hasSelectedAncestor = false;
            int idx = name.indexOf("::");
            while (idx > 0) {
                if (selectedNames.contains(name.substring(0, idx))) {
                    hasSelectedAncestor = true;
                    break;
                }
                idx = name.indexOf("::", idx + 2);
            }
            if (!hasSelectedAncestor) names.add(name);
        }
        StringBuilder tr = new StringBuilder();
        for (String name : names) {
            Cursor cur = queryCards(c, proj, deckSearch(name, true), null);
            tr.append(' ').append(name).append('=').append(desc(cur));
            readCards(cur, deckSet, out);
        }
        if (out.isEmpty()) {
            tr.setLength(0);
            for (String name : names) {
                Cursor cur = queryCards(c, proj, deckSearch(name, false), null);
                tr.append(' ').append(name).append('=').append(desc(cur));
                readCards(cur, deckSet, out);
            }
        }
        cardTrace = tr.toString();
        if (out.isEmpty()) {
            // No deck matched: fall back to a full card scan so a sync never
            // comes back empty because of a deck name mismatch.
            Cursor cur = queryCards(c, proj, null, null);
            cardTrace = cardTrace + " all=" + desc(cur);
            readCards(cur, deckSet, out);
        }
        return out;
    }

    private static String deckSearch(String name, boolean activeOnly) {
        String q = "deck:\"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        return activeOnly ? q + " -is:new -is:suspended -is:buried" : q;
    }

    private static void readCards(Cursor cur, HashSet<Long> deckSet, HashMap<Long, Integer> out) {
        if (cur == null) return;
        try {
            int noteCol = col(cur, "note_id");
            int deckCol = col(cur, "deck_id");
            int typeCol = col(cur, "type");
            int queueCol = col(cur, "queue");
            int ivlCol = col(cur, "interval");
            while (cur.moveToNext()) {
                cardRows++;
                long did = deckCol >= 0 ? cur.getLong(deckCol) : -1;
                if (didFirst < 0) didFirst = (int) did;
                if (deckSet != null && !deckSet.isEmpty() && !deckSet.contains(did)) continue;
                long nid = noteCol >= 0 ? cur.getLong(noteCol) : -1;
                if (nid < 0) continue;
                int type = typeCol >= 0 ? cur.getInt(typeCol) : -1;
                int queue = queueCol >= 0 ? cur.getInt(queueCol) : 0;
                int ivl = ivlCol >= 0 ? cur.getInt(ivlCol) : 0;
                int st = cardState(type, queue, ivl);
                if (st == STATE_UNKNOWN) continue;
                Integer old = out.get(nid);
                if (old == null || st > old) out.put(nid, st);
            }
        } catch (Throwable e) {
            lastError = lastError + "[cardsRead " + e.getClass().getSimpleName() + ": " + e.getMessage() + "]";
        } finally {
            if (cur != null) try { cur.close(); } catch (Throwable ignored) { }
        }
    }

    private static Cursor queryCards(Context c, String[] projection, String selection, String[] args) {
        try {
            return c.getContentResolver().query(CARDS, projection, selection, args, null);
        } catch (Throwable e) {
            lastError = lastError + "[cards " + e.getClass().getSimpleName() + ": " + e.getMessage() + "]";
            return null;
        }
    }

    /** Index of the first column present, or -1. */
    private static int col(Cursor cur, String... names) {
        for (String n : names) {
            int i = cur.getColumnIndex(n);
            if (i >= 0) return i;
        }
        return -1;
    }

    private static String inClause(String col, int n) {
        StringBuilder sb = new StringBuilder(col.length() + n * 2 + 8);
        sb.append(col).append(" IN (");
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            sb.append('?');
        }
        sb.append(')');
        return sb.toString();
    }

    private static String[] longArgs(List<Long> ids, int start, int end) {
        String[] args = new String[end - start];
        for (int i = start; i < end; i++) args[i - start] = String.valueOf(ids.get(i));
        return args;
    }

    static int cardState(int type, int queue, int intervalDays) {
        // queue: -3/-2 buried, -1 suspended, 0 new, 1 learning, 2 review, 3 day learning, 4 preview
        if (queue < 0) return STATE_UNKNOWN; // suspended/buried
        if (type == 0 || queue == 0) return STATE_UNKNOWN; // new
        if (type == 2 && queue == 2) {
            return intervalDays >= 21 ? STATE_MATURE : STATE_YOUNG;
        }
        // learning/relearning/day-learning/preview with active state counts as young
        if (type == 1 || type == 3 || queue == 1 || queue == 3 || queue == 4) return STATE_YOUNG;
        // fallback for unknown active types
        return intervalDays >= 21 ? STATE_MATURE : STATE_YOUNG;
    }

    private static List<String> extractWords(String[] vals, long mid, Config cfg) {
        ArrayList<String> out = new ArrayList<String>();
        int[] wordOrd = cfg.wordFields.get(mid);
        int[] readOrd = cfg.readingFields.get(mid);
        if ((wordOrd == null || wordOrd.length == 0) && cfg.useFirstFieldWhenUnset) {
            wordOrd = new int[]{0};
        }
        if (wordOrd == null) return out;
        for (int ord : wordOrd) {
            if (ord < 0 || ord >= vals.length) continue;
            String raw = cleanField(vals[ord]);
            if (raw.isEmpty()) continue;
            addNormalized(out, raw);
        }
        if (readOrd != null) {
            for (int ord : readOrd) {
                if (ord < 0 || ord >= vals.length) continue;
                String raw = cleanField(vals[ord]);
                if (raw.isEmpty()) continue;
                addNormalized(out, raw);
            }
        }
        return out;
    }

    private static void addNormalized(List<String> out, String raw) {
        String s = stripHtml(raw);
        // Drop readings or notes written in parentheses/brackets, so
        // "食べる（たべる）" and "食[た]べる" both become 食べる.
        if (s.indexOf('[') >= 0) s = RE_BRACKET.matcher(s).replaceAll("");
        if (s.indexOf('（') >= 0) s = RE_PAREN_FULL.matcher(s).replaceAll("");
        if (s.indexOf('(') >= 0) s = RE_PAREN_HALF.matcher(s).replaceAll("");
        if (s.indexOf('【') >= 0) s = RE_CURLY.matcher(s).replaceAll("");
        for (String part : RE_SPLIT.split(s)) {
            String w = normalizeWord(part);
            if (!w.isEmpty()) out.add(w);
        }
    }

    /** Keeps just the Japanese characters of a field, e.g. "食べる - to eat" -> 食べる. */
    static String normalizeWord(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (Tokenizer.isJapanese(ch) || ch == '\u30FC') sb.append(ch);
        }
        String w = sb.toString();
        if (w.isEmpty() || w.length() > 32) return "";
        return w;
    }

    private static String cleanField(String s) {
        if (s == null) return "";
        return s.replace('\u001f', ' ').trim();
    }

    private static String stripHtml(String s) {
        if (s == null || s.isEmpty()) return "";
        if (s.indexOf('<') < 0 && s.indexOf('&') < 0) return s;
        String t = RE_SCRIPT_STYLE.matcher(s).replaceAll(" ");
        t = RE_BR.matcher(t).replaceAll(" ");
        t = RE_TAG.matcher(t).replaceAll(" ");
        t = t.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">");
        t = t.replace("&#39;", "'").replace("&quot;", "\"");
        return t;
    }
}
