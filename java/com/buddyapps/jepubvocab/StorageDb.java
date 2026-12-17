package com.buddyapps.jepubvocab;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.File;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SQLite store for parsed books. Three kinds of rows are kept apart:
 *
 * <ul>
 * <li>{@code books}: small metadata rows (title, stats, cover, sizes);</li>
 * <li>{@code chunks}: the full parsed book, split into 256 KB pieces because
 * Android's CursorWindow rejects single rows larger than about 2 MB;</li>
 * <li>{@code profiles}: precomputed similarity fingerprints and shortlists, so
 * ordering the library and opening a book never needs the full text.</li>
 * </ul>
 */
final class StorageDb extends SQLiteOpenHelper {

    private static final String BOOKS = "books";
    private static final String CHUNKS = "chunks";
    private static final String PROFILES = "profiles";
    private static final String DB_NAME = "mokuroku.db";
    // Bump together with Library.CACHE_VERSION when the stored format changes.
    private static final int DB_VERSION = 21;
    private static final int CHUNK_BYTES = 256 * 1024;
    private static final String KNOWN_OVERRIDES = "known_overrides";
    private static final String ANKI_KNOWN = "anki_known";
    private static final String COVERAGE = "coverage";
    private static final String COVERAGE_INDEX = "coverage_index";

    private final Context appContext;

    StorageDb(Context c) {
        super(c, DB_NAME, null, DB_VERSION);
        Context app = c.getApplicationContext();
        this.appContext = app != null ? app : c;
    }

    @Override public void onCreate(SQLiteDatabase db) {
        createBooks(db);
        createChunks(db);
        createProfiles(db);
        createKnownTables(db);
        createCoverage(db);
        createCoverageIndex(db);
    }

    private static void createBooks(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + BOOKS
                + " (_id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT UNIQUE,"
                + " size INTEGER, meta BLOB)");
    }

    private static void createChunks(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + CHUNKS
                + " (_id INTEGER PRIMARY KEY AUTOINCREMENT, book_id INTEGER, seq INTEGER,"
                + " data BLOB)");
        db.execSQL("CREATE INDEX chunk_lookup ON " + CHUNKS + " (book_id, seq)");
    }

    private static void createProfiles(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + PROFILES
                + " (_id INTEGER PRIMARY KEY AUTOINCREMENT, book_id INTEGER UNIQUE,"
                + " data BLOB)");
        db.execSQL("CREATE INDEX profile_lookup ON " + PROFILES + " (book_id)");
    }

    private static void createKnownTables(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + KNOWN_OVERRIDES
                + " (word TEXT PRIMARY KEY, state INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE " + ANKI_KNOWN
                + " (word TEXT PRIMARY KEY, state INTEGER NOT NULL)");
    }

    private static void createCoverage(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + COVERAGE
                + " (name TEXT PRIMARY KEY, mature_occ INTEGER, young_occ INTEGER,"
                + " total_occ INTEGER, occ_total INTEGER, mature_uni INTEGER,"
                + " young_uni INTEGER, total_uni INTEGER, uni_total INTEGER,"
                + " readable_sent INTEGER, i1_sent INTEGER, sent_total INTEGER)");
    }

    private static void createCoverageIndex(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + COVERAGE_INDEX
                + " (book_id INTEGER PRIMARY KEY, data BLOB)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 9) {
            db.execSQL("DROP TABLE IF EXISTS " + CHUNKS);
            db.execSQL("DROP TABLE IF EXISTS " + BOOKS);
            db.execSQL("DROP TABLE IF EXISTS " + PROFILES);
            db.execSQL("DROP TABLE IF EXISTS " + KNOWN_OVERRIDES);
            db.execSQL("DROP TABLE IF EXISTS " + ANKI_KNOWN);
            db.execSQL("DROP TABLE IF EXISTS " + COVERAGE);
            onCreate(db);
            return;
        }
        if (oldVersion < 10) {
            db.execSQL("ALTER TABLE " + BOOKS + " ADD COLUMN meta BLOB");
            createProfiles(db);
            populateMeta(db);
        }
        if (oldVersion < 13) {
            retokenizeAll(db);
        }
        if (oldVersion < 14) {
            db.execSQL("DROP TABLE IF EXISTS " + KNOWN_OVERRIDES);
            db.execSQL("DROP TABLE IF EXISTS " + ANKI_KNOWN);
            db.execSQL("DROP TABLE IF EXISTS " + COVERAGE);
            createKnownTables(db);
            createCoverage(db);
        }
        if (oldVersion < 15) {
            // Sentence coverage now ignores particles and other non-content
            // tokens, so old cached numbers are not comparable.
            db.execSQL("DELETE FROM " + COVERAGE);
        }
        if (oldVersion < 16) {
            // Coverage computation bug could cache 0 readable/i+1 when JMDict
            // was not loaded in background workers; recompute.
            db.execSQL("DELETE FROM " + COVERAGE);
        }
        if (oldVersion < 17) {
            // Restore occ/unique coverage to all keepable tokens; readable/i+1
            // remains content-word based.
            db.execSQL("DELETE FROM " + COVERAGE);
        }
        if (oldVersion < 20) {
            // Fixed particle/kana homograph priority, removed phrase-like
            // JitenRank entries (木の, となりの), fixed JMnedict name filtering,
            // and improved phrase/number tokenization. Retokenize once.
            retokenizeAll(db);
            db.execSQL("DELETE FROM " + COVERAGE);
        }
        if (oldVersion < 21) {
            createCoverageIndex(db);
        }
    }

    private void retokenizeAll(SQLiteDatabase db) {
        Library.ensureDictionaries(appContext);
        ArrayList<Long> ids = new ArrayList<Long>();
        ArrayList<String> names = new ArrayList<String>();
        Cursor c = db.query(BOOKS, new String[]{"_id", "name"}, null, null, null, null, "_id");
        try {
            while (c.moveToNext()) {
                ids.add(c.getLong(0));
                names.add(c.getString(1));
            }
        } finally {
            c.close();
        }
        for (int i = 0; i < ids.size(); i++) {
            long id = ids.get(i);
            String name = names.get(i);
            byte[] raw = readChunks(db, id);
            if (raw == null || raw.length == 0) continue;
            Object o = readObject(raw);
            if (!(o instanceof Library.BookInfo)) continue;
            Library.BookInfo book = (Library.BookInfo) o;
            if (book.fileName == null || book.fileName.isEmpty()) book.fileName = name;
            Library.retokenizeBook(book);
            byte[] data = serialize(book);
            byte[] meta = serializeMeta(book);
            if (data == null || meta == null) continue;
            db.delete(CHUNKS, "book_id=?", new String[]{String.valueOf(id)});
            writeChunks(db, id, data);
            byte[] covIdx = Library.buildCoverageIndexBytes(book);
            if (covIdx != null) {
                ContentValues icv = new ContentValues();
                icv.put("book_id", id);
                icv.put("data", covIdx);
                db.insertWithOnConflict(COVERAGE_INDEX, null, icv, SQLiteDatabase.CONFLICT_REPLACE);
            }
            ContentValues cv = new ContentValues();
            cv.put("size", data.length);
            cv.put("meta", meta);
            db.update(BOOKS, cv, "_id=?", new String[]{String.valueOf(id)});
        }
        db.delete(PROFILES, null, null);
    }

    private static void populateMeta(SQLiteDatabase db) {
        Cursor c = db.query(BOOKS, new String[]{"_id", "name"}, null, null, null, null, "_id");
        try {
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String name = c.getString(1);
                Library.BookInfo book = deserialize(readChunks(db, id));
                if (book == null) continue;
                if (book.fileName == null || book.fileName.isEmpty()) book.fileName = name;
                ContentValues cv = new ContentValues();
                cv.put("meta", serializeMeta(book));
                db.update(BOOKS, cv, "_id=?", new String[]{String.valueOf(id)});
            }
        } finally {
            c.close();
        }
    }

    private static String canonical(String s, Map<String, String> pool) {
        if (s == null) return null;
        String shared = pool.get(s);
        if (shared != null) return shared;
        pool.put(s, s);
        return s;
    }

    private static <V> HashMap<String, V> canonicalKeys(HashMap<String, V> map,
                                                          Map<String, String> pool) {
        HashMap<String, V> out = new HashMap<String, V>(map.size());
        for (Map.Entry<String, V> e : map.entrySet()) {
            out.put(canonical(e.getKey(), pool), e.getValue());
        }
        return out;
    }

    /**
     * Stores only what cannot be derived cheaply: page text, word counts, gram
     * counts and snippet keys. Vocabulary lists, book totals and snippet strings
     * are rebuilt from the page text when one book is opened. Tokens are also
     * canonicalised so repeated words are written once per book.
     */
    private static byte[] serialize(Library.BookInfo book) {
        ArrayList<Library.VocabEntry> bookVocab = book.vocab;
        HashMap<String, Integer> bookVocabMap = book.vocabMap;
        HashMap<String, String> bookSnippets = book.snippets;
        HashMap<String, Integer> bookGrams = book.grams;
        book.vocab = new ArrayList<Library.VocabEntry>();
        book.vocabMap = new HashMap<String, Integer>();
        book.snippets = new HashMap<String, String>();
        book.grams = new HashMap<String, Integer>();

        ArrayList<ArrayList<Library.VocabEntry>> pageLists =
                new ArrayList<ArrayList<Library.VocabEntry>>();
        ArrayList<HashMap<String, String>> pageSnippets =
                new ArrayList<HashMap<String, String>>();
        ArrayList<String> firstWords = new ArrayList<String>();
        ArrayList<String> firstSnippets = new ArrayList<String>();
        try {
            Map<String, String> pool = new HashMap<String, String>();
            book.title = canonical(book.title, pool);
            book.author = canonical(book.author, pool);
            book.fileName = canonical(book.fileName, pool);
            for (Library.PageInfo page : book.pages) {
                page.text = canonical(page.text, pool);
                page.vocab = canonicalKeys(page.vocab, pool);
                page.grams = canonicalKeys(page.grams, pool);

                pageLists.add(page.vocabList);
                pageSnippets.add(page.snippets);
                firstWords.add(page.firstSnippetWord);
                firstSnippets.add(page.firstSnippet);

                HashMap<String, String> keysOnly = new HashMap<String, String>();
                for (String word : page.snippets.keySet()) {
                    keysOnly.put(canonical(word, pool), "");
                }
                page.snippets = keysOnly;
                page.vocabList = new ArrayList<Library.VocabEntry>();
                page.firstSnippetWord = "";
                page.firstSnippet = "";
            }

            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            ObjectOutputStream out = new ObjectOutputStream(bytes);
            try {
                out.writeObject(book);
            } finally {
                out.close();
            }
            return bytes.toByteArray();
        } catch (Throwable e) {
            return null;
        } finally {
            book.vocab = bookVocab;
            book.vocabMap = bookVocabMap;
            book.snippets = bookSnippets;
            book.grams = bookGrams;
            for (int i = 0; i < book.pages.size(); i++) {
                Library.PageInfo page = book.pages.get(i);
                if (i < pageLists.size()) page.vocabList = pageLists.get(i);
                if (i < pageSnippets.size()) page.snippets = pageSnippets.get(i);
                if (i < firstWords.size()) page.firstSnippetWord = firstWords.get(i);
                if (i < firstSnippets.size()) page.firstSnippet = firstSnippets.get(i);
            }
        }
    }

    private static byte[] objectBytes(Object object) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            ObjectOutputStream out = new ObjectOutputStream(bytes);
            try {
                out.writeObject(object);
            } finally {
                out.close();
            }
            return bytes.toByteArray();
        } catch (Throwable e) {
            return null;
        }
    }

    private static Object readObject(byte[] data) {
        try {
            ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(data));
            try {
                return in.readObject();
            } finally {
                in.close();
            }
        } catch (Throwable e) {
            return null;
        }
    }

    private static byte[] serializeMeta(Library.BookInfo book) {
        return objectBytes(Library.metaFor(book));
    }

    private static Library.BookInfo deserializeMeta(byte[] data) {
        Object o = readObject(data);
        return o instanceof Library.BookMeta ? ((Library.BookMeta) o).toBook() : null;
    }

    private static final int PROFILE_MAGIC = 0x4D4B5035; // "MKP5"

    private static byte[] serializeProfile(Library.BookProfile profile) {
        if (profile == null) return null;
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(4096);
            java.io.DataOutputStream out = new java.io.DataOutputStream(baos);
            out.writeInt(PROFILE_MAGIC);
            writeCountMap(out, profile.simVocab);
            writeCountMap(out, profile.grams);
            int simCount = profile.similar == null ? 0 : profile.similar.size();
            out.writeInt(simCount);
            if (profile.similar != null) {
                for (Library.SimilarInfo s : profile.similar) {
                    out.writeInt(s.bookIndex);
                    out.writeDouble(s.score);
                    int shCount = s.shared == null ? 0 : s.shared.size();
                    out.writeInt(shCount);
                    if (s.shared != null) {
                        for (String w : s.shared) out.writeUTF(w == null ? "" : w);
                    }
                }
            }
            out.flush();
            return baos.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeCountMap(java.io.DataOutputStream out,
                                      Map<String, Integer> map) throws IOException {
        int size = map == null ? 0 : map.size();
        out.writeInt(size);
        if (map != null) {
            for (Map.Entry<String, Integer> e : map.entrySet()) {
                out.writeUTF(e.getKey());
                out.writeInt(e.getValue());
            }
        }
    }

    private static HashMap<String, Integer> readCountMap(
            java.io.DataInputStream in) throws IOException {
        int size = in.readInt();
        HashMap<String, Integer> map = new HashMap<String, Integer>(
                Math.max(16, (int) (size / 0.75f) + 1));
        for (int i = 0; i < size; i++) {
            String k = in.readUTF();
            int v = in.readInt();
            map.put(k, v);
        }
        return map;
    }

    private static Library.BookProfile deserializeProfile(byte[] data) {
        if (data == null || data.length < 4) return null;
        try {
            java.io.DataInputStream in = new java.io.DataInputStream(
                    new ByteArrayInputStream(data));
            if (in.readInt() != PROFILE_MAGIC) return null;
            Library.BookProfile p = new Library.BookProfile();
            p.simVocab = readCountMap(in);
            p.grams = readCountMap(in);
            int simCount = in.readInt();
            p.similar = new ArrayList<Library.SimilarInfo>(simCount);
            for (int i = 0; i < simCount; i++) {
                int bookIndex = in.readInt();
                double score = in.readDouble();
                int shCount = in.readInt();
                ArrayList<String> shared = new ArrayList<String>(shCount);
                for (int j = 0; j < shCount; j++) {
                    shared.add(in.readUTF());
                }
                p.similar.add(new Library.SimilarInfo(bookIndex, score, shared));
            }
            return p;
        } catch (IOException e) {
            return null;
        }
    }

    private static Library.BookInfo deserialize(byte[] data) {
        if (data == null || data.length == 0) return null;
        Object o = readObject(data);
        if (!(o instanceof Library.BookInfo)) return null;
        Library.BookInfo book = (Library.BookInfo) o;
        Library.rebuildDerived(book);
        book.loaded = true;
        if (book.pageCount <= 0) book.pageCount = book.pages.size();
        if (book.vocabCount <= 0) book.vocabCount = book.vocab.size();
        return book;
    }

    /** Replaces the stored library in one transaction (used for full restores). */
    synchronized void saveBooks(List<Library.BookInfo> books) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete(PROFILES, null, null);
            db.delete(CHUNKS, null, null);
            db.delete(BOOKS, null, null);
            for (Library.BookInfo book : books) insertBookInTx(db, book);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /** Adds one newly parsed book without touching the other bodies. */
    synchronized void insertBook(Library.BookInfo book) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            insertBookInTx(db, book);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static void insertBookInTx(SQLiteDatabase db, Library.BookInfo book) {
        byte[] data = serialize(book);
        byte[] meta = serializeMeta(book);
        if (data == null || meta == null) return;
        ContentValues cv = new ContentValues();
        cv.put("name", book.fileName);
        cv.put("size", data.length);
        cv.put("meta", meta);
        long id = db.insert(BOOKS, null, cv);
        if (id < 0) return;
        writeChunks(db, id, data);
    }

    private static void writeChunks(SQLiteDatabase db, long id, byte[] data) {
        int seq = 0;
        for (int off = 0; off < data.length; off += CHUNK_BYTES) {
            int end = Math.min(data.length, off + CHUNK_BYTES);
            ContentValues chunk = new ContentValues();
            chunk.put("book_id", id);
            chunk.put("seq", seq++);
            chunk.put("data", Arrays.copyOfRange(data, off, end));
            db.insert(CHUNKS, null, chunk);
        }
    }

    /** Loads only the small metadata row for every book. */
    synchronized ArrayList<Library.BookInfo> loadMeta() {
        ArrayList<Library.BookInfo> out = new ArrayList<Library.BookInfo>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.query(BOOKS, new String[]{"_id", "name", "meta"},
                null, null, null, null, "_id");
        try {
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String name = c.getString(1);
                Library.BookInfo book = c.isNull(2) ? null : deserializeMeta(c.getBlob(2));
                if (book == null) {
                    Library.BookInfo full = deserialize(readChunks(db, id));
                    if (full != null) book = Library.metaFor(full).toBook();
                }
                if (book != null) {
                    if (book.fileName == null || book.fileName.isEmpty()) book.fileName = name;
                    out.add(book);
                }
            }
        } finally {
            c.close();
        }
        return out;
    }

    private static byte[] readChunks(SQLiteDatabase db, long id) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Cursor cc = db.query(CHUNKS, new String[]{"data"}, "book_id=?",
                new String[]{String.valueOf(id)}, null, null, "seq");
        try {
            while (cc.moveToNext()) {
                byte[] part = cc.getBlob(0);
                if (part != null) bytes.write(part, 0, part.length);
            }
        } catch (Throwable e) {
            return null;
        } finally {
            cc.close();
        }
        return bytes.toByteArray();
    }

    private static long bookId(SQLiteDatabase db, String name) {
        Cursor c = db.query(BOOKS, new String[]{"_id"}, "name=?",
                new String[]{name}, null, null, null);
        try {
            return c.moveToFirst() ? c.getLong(0) : -1L;
        } finally {
            c.close();
        }
    }

    /** Loads one full book body, including its page text and vocabulary. */
    synchronized Library.BookInfo loadBook(String name) {
        SQLiteDatabase db = getReadableDatabase();
        long id = bookId(db, name);
        if (id < 0) return null;
        Library.BookInfo book = deserialize(readChunks(db, id));
        if (book != null && (book.fileName == null || book.fileName.isEmpty())) {
            book.fileName = name;
        }
        return book;
    }

    /** Loads similarity profiles in the same order as {@link #loadMeta()}. */
    synchronized ArrayList<Library.BookProfile> loadProfiles() {
        ArrayList<Library.BookProfile> out = new ArrayList<Library.BookProfile>();
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.query(BOOKS, new String[]{"_id"}, null, null, null, null, "_id");
        try {
            while (c.moveToNext()) {
                long id = c.getLong(0);
                Library.BookProfile profile = null;
                Cursor pc = db.query(PROFILES, new String[]{"data"}, "book_id=?",
                        new String[]{String.valueOf(id)}, null, null, null);
                try {
                    if (pc.moveToFirst() && !pc.isNull(0)) {
                        profile = deserializeProfile(pc.getBlob(0));
                    }
                } finally {
                    pc.close();
                }
                out.add(profile);
            }
        } finally {
            c.close();
        }
        return out;
    }

    synchronized void saveProfiles(List<Library.BookInfo> books,
                                   List<Library.BookProfile> profiles) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete(PROFILES, null, null);
            for (int i = 0; i < books.size(); i++) {
                long id = bookId(db, books.get(i).fileName);
                if (id < 0) continue;
                Library.BookProfile p = i < profiles.size()
                        ? profiles.get(i) : new Library.BookProfile();
                byte[] data = serializeProfile(p);
                if (data == null) continue;
                ContentValues cv = new ContentValues();
                cv.put("book_id", id);
                cv.put("data", data);
                db.insert(PROFILES, null, cv);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    synchronized void clearProfiles() {
        getWritableDatabase().delete(PROFILES, null, null);
    }

    synchronized long bytes(String name) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.query(BOOKS, new String[]{"size"}, "name=?",
                new String[]{name}, null, null, null);
        try {
            return c.moveToFirst() ? c.getLong(0) : 0L;
        } finally {
            c.close();
        }
    }

    synchronized long dataBytes() {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery("SELECT COALESCE(SUM(size),0) FROM " + BOOKS, null);
        try {
            return c.moveToFirst() ? c.getLong(0) : 0L;
        } finally {
            c.close();
        }
    }

    synchronized int count() {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery("SELECT COUNT(*) FROM " + BOOKS, null);
        try {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } finally {
            c.close();
        }
    }

    synchronized void delete(String name) {
        SQLiteDatabase db = getWritableDatabase();
        Object[] args = new Object[]{name};
        String where = "book_id IN (SELECT _id FROM " + BOOKS + " WHERE name=?)";
        db.execSQL("DELETE FROM " + CHUNKS + " WHERE " + where, args);
        db.execSQL("DELETE FROM " + PROFILES + " WHERE " + where, args);
        db.execSQL("DELETE FROM " + COVERAGE_INDEX + " WHERE " + where, args);
        db.delete(BOOKS, "name=?", new String[]{name});
    }

    synchronized void clear() {
        SQLiteDatabase db = getWritableDatabase();
        db.delete(CHUNKS, null, null);
        db.delete(PROFILES, null, null);
        db.delete(COVERAGE_INDEX, null, null);
        db.delete(BOOKS, null, null);
        db.delete(COVERAGE, null, null);
    }

    // --------------------------------------------------------------- known words

    synchronized HashMap<String, Integer> loadKnownOverrides() {
        HashMap<String, Integer> out = new HashMap<String, Integer>();
        Cursor c = getReadableDatabase().query(KNOWN_OVERRIDES,
                new String[]{"word", "state"}, null, null, null, null, null);
        try {
            while (c.moveToNext()) out.put(c.getString(0), c.getInt(1));
        } finally { c.close(); }
        return out;
    }

    synchronized HashMap<String, Integer> loadAnkiKnown() {
        HashMap<String, Integer> out = new HashMap<String, Integer>();
        Cursor c = getReadableDatabase().query(ANKI_KNOWN,
                new String[]{"word", "state"}, null, null, null, null, null);
        try {
            while (c.moveToNext()) out.put(c.getString(0), c.getInt(1));
        } finally { c.close(); }
        return out;
    }

    synchronized void putKnownOverride(String word, int state) {
        SQLiteDatabase db = getWritableDatabase();
        if (state <= 0) {
            db.delete(KNOWN_OVERRIDES, "word=?", new String[]{word});
        } else {
            ContentValues cv = new ContentValues();
            cv.put("word", word);
            cv.put("state", state);
            db.insertWithOnConflict(KNOWN_OVERRIDES, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        }
        db.delete(COVERAGE, null, null);
    }

    synchronized void replaceAnkiKnown(HashMap<String, Integer> states) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        android.database.sqlite.SQLiteStatement ins = null;
        try {
            db.delete(ANKI_KNOWN, null, null);
            ins = db.compileStatement("INSERT OR REPLACE INTO " + ANKI_KNOWN + " (word,state) VALUES(?,?)");
            for (Map.Entry<String, Integer> e : states.entrySet()) {
                if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
                ins.clearBindings();
                ins.bindString(1, e.getKey());
                ins.bindLong(2, e.getValue());
                ins.executeInsert();
            }
            db.delete(COVERAGE, null, null);
            db.setTransactionSuccessful();
        } finally {
            if (ins != null) ins.close();
            db.endTransaction();
        }
    }

    // ---------------------------------------------------------------- coverage

    synchronized void saveCoverage(String name, Library.Coverage cov) {
        if (name == null || cov == null) return;
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("name", name);
        cv.put("mature_occ", cov.matureOcc);
        cv.put("young_occ", cov.youngOcc);
        cv.put("total_occ", cov.totalOcc);
        cv.put("occ_total", cov.occTotal);
        cv.put("mature_uni", cov.matureUni);
        cv.put("young_uni", cov.youngUni);
        cv.put("total_uni", cov.totalUni);
        cv.put("uni_total", cov.uniTotal);
        cv.put("readable_sent", cov.readableSent);
        cv.put("i1_sent", cov.i1Sent);
        cv.put("sent_total", cov.sentTotal);
        db.insertWithOnConflict(COVERAGE, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    synchronized Library.Coverage loadCoverage(String name) {
        Cursor c = getReadableDatabase().query(COVERAGE, null, "name=?",
                new String[]{name}, null, null, null);
        try {
            if (!c.moveToFirst()) return null;
            Library.Coverage cov = new Library.Coverage();
            cov.matureOcc = c.getInt(c.getColumnIndexOrThrow("mature_occ"));
            cov.youngOcc = c.getInt(c.getColumnIndexOrThrow("young_occ"));
            cov.totalOcc = c.getInt(c.getColumnIndexOrThrow("total_occ"));
            cov.occTotal = c.getInt(c.getColumnIndexOrThrow("occ_total"));
            cov.matureUni = c.getInt(c.getColumnIndexOrThrow("mature_uni"));
            cov.youngUni = c.getInt(c.getColumnIndexOrThrow("young_uni"));
            cov.totalUni = c.getInt(c.getColumnIndexOrThrow("total_uni"));
            cov.uniTotal = c.getInt(c.getColumnIndexOrThrow("uni_total"));
            cov.readableSent = c.getInt(c.getColumnIndexOrThrow("readable_sent"));
            cov.i1Sent = c.getInt(c.getColumnIndexOrThrow("i1_sent"));
            cov.sentTotal = c.getInt(c.getColumnIndexOrThrow("sent_total"));
            return cov;
        } finally { c.close(); }
    }

    synchronized void clearCoverage() {
        getWritableDatabase().delete(COVERAGE, null, null);
    }

    synchronized void saveCoverageIndex(String name, byte[] data) {
        if (name == null || data == null) return;
        SQLiteDatabase db = getWritableDatabase();
        Cursor c = db.query(BOOKS, new String[]{"_id"}, "name=?", new String[]{name}, null, null, null);
        long bookId = -1;
        try {
            if (c.moveToFirst()) bookId = c.getLong(0);
        } finally { c.close(); }
        if (bookId < 0) return;
        ContentValues cv = new ContentValues();
        cv.put("book_id", bookId);
        cv.put("data", data);
        db.insertWithOnConflict(COVERAGE_INDEX, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    synchronized byte[] loadCoverageIndex(String name) {
        if (name == null) return null;
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT c.data FROM " + COVERAGE_INDEX + " c JOIN " + BOOKS
                        + " b ON c.book_id=b._id WHERE b.name=?",
                new String[]{name});
        try {
            if (!c.moveToFirst()) return null;
            return c.getBlob(0);
        } finally { c.close(); }
    }

    synchronized void checkpoint() {
        Cursor c = null;
        try {
            c = getWritableDatabase().rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null);
            if (c.moveToFirst()) { /* drain */ }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
    }

    File databaseFile() {
        return appContext.getDatabasePath(DB_NAME);
    }
}
