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
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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
    private static final int DB_VERSION = 26;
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
        // The tokenizer overhaul invalidates cached tokens, snippets and
        // coverage. Run it at most once per upgrade even for very old books;
        // retokenizeBook() also recomputes difficulty.
        boolean retokenized = false;
        if (oldVersion < 21) {
            createCoverageIndex(db);
        }
        if (oldVersion < 13) {
            retokenizeAll(db);
            retokenized = true;
        }
        if (oldVersion < 14) {
            db.execSQL("DROP TABLE IF EXISTS " + KNOWN_OVERRIDES);
            db.execSQL("DROP TABLE IF EXISTS " + ANKI_KNOWN);
            db.execSQL("DROP TABLE IF EXISTS " + COVERAGE);
            createKnownTables(db);
            createCoverage(db);
        }
        if (oldVersion < 20) {
            // Fixed particle/kana homograph priority, removed phrase-like
            // JitenRank entries (木の, となりの), fixed JMnedict name filtering,
            // and improved phrase/number tokenization. Retokenize once.
            if (!retokenized) {
                retokenizeAll(db);
                retokenized = true;
            }
        }
        if (oldVersion < 26) {
            // New exact POS Viterbi tokenizer, inflection costs, contractions,
            // kyūjitai lookup folding and particle-prefix handling; old tokens
            // and difficulty are stale.
            if (!retokenized) {
                retokenizeAll(db);
                retokenized = true;
            }
        }
        if (retokenized) {
            db.execSQL("DELETE FROM " + COVERAGE);
        }
        if (oldVersion < 24 && !retokenized) {
            backfillDifficulty(db, true);
        }
    }

    /** Computes and stores the objective difficulty rating for existing books. */
    private void backfillDifficulty(SQLiteDatabase db, boolean forceRecompute) {
        Library.ensureDictionaries(appContext);
        ArrayList<Long> ids = new ArrayList<Long>();
        Cursor c = db.query(BOOKS, new String[]{"_id"}, null, null, null, null, "_id");
        try {
            while (c.moveToNext()) ids.add(c.getLong(0));
        } finally {
            c.close();
        }
        for (int i = 0; i < ids.size(); i++) {
            long id = ids.get(i);
            byte[] raw = readChunks(db, id);
            if (raw == null || raw.length == 0) continue;
            // deserialize() rebuilds derived data and keeps any MKB2 difficulty.
            Library.BookInfo book = deserialize(raw);
            if (book == null) continue;
            if (forceRecompute || book.difficulty < 0f) {
                book.difficulty = Library.computeDifficulty(book);
            }
            byte[] meta = serializeMeta(book);
            if (meta == null) continue;
            byte[] data = null;
            if (forceRecompute) {
                data = serialize(book);
                if (data == null) continue;
                db.delete(CHUNKS, "book_id=?", new String[]{String.valueOf(id)});
                writeChunks(db, id, data);
            }
            ContentValues cv = new ContentValues();
            cv.put("meta", meta);
            if (data != null) cv.put("size", data.length);
            db.update(BOOKS, cv, "_id=?", new String[]{String.valueOf(id)});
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

        // Retokenization is CPU-bound and independent per book. Keep the
        // worker pool small so large libraries do not exhaust phone RAM.
        int workers = Math.min(4, Math.max(2, Runtime.getRuntime().availableProcessors()));
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            for (int base = 0; base < ids.size(); base += workers) {
                int limit = Math.min(ids.size(), base + workers);
                ArrayList<RetokenizeJob> jobs =
                        new ArrayList<RetokenizeJob>(limit - base);
                for (int i = base; i < limit; i++) {
                    byte[] raw = readChunks(db, ids.get(i));
                    if (raw == null || raw.length == 0) continue;
                    jobs.add(new RetokenizeJob(ids.get(i), names.get(i), raw));
                }
                if (jobs.isEmpty()) continue;

                List<Future<RetokenizeResult>> futures;
                try {
                    futures = pool.invokeAll(jobs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException("Library upgrade interrupted", e);
                }
                for (int i = 0; i < futures.size(); i++) {
                    RetokenizeResult result;
                    try {
                        result = futures.get(i).get();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException("Library upgrade interrupted", e);
                    } catch (ExecutionException e) {
                        Throwable cause = e.getCause();
                        if (cause instanceof RuntimeException) throw (RuntimeException) cause;
                        if (cause instanceof Error) throw (Error) cause;
                        throw new RuntimeException(cause);
                    }
                    if (result == null) continue;
                    db.delete(CHUNKS, "book_id=?", new String[]{String.valueOf(result.id)});
                    writeChunks(db, result.id, result.data);
                    if (result.coverageIndex != null) {
                        ContentValues icv = new ContentValues();
                        icv.put("book_id", result.id);
                        icv.put("data", result.coverageIndex);
                        db.insertWithOnConflict(COVERAGE_INDEX, null, icv,
                                SQLiteDatabase.CONFLICT_REPLACE);
                    }
                    ContentValues cv = new ContentValues();
                    cv.put("size", result.data.length);
                    cv.put("meta", result.meta);
                    db.update(BOOKS, cv, "_id=?", new String[]{String.valueOf(result.id)});
                }
            }
        } finally {
            pool.shutdownNow();
        }
        db.delete(PROFILES, null, null);
    }

    private static final class RetokenizeJob implements Callable<RetokenizeResult> {
        private final long id;
        private final String name;
        private final byte[] raw;

        RetokenizeJob(long id, String name, byte[] raw) {
            this.id = id;
            this.name = name;
            this.raw = raw;
        }

        @Override public RetokenizeResult call() {
            Library.BookInfo book = deserialize(raw);
            if (book == null) return null;
            if (book.fileName == null || book.fileName.isEmpty()) book.fileName = name;
            Library.retokenizeBook(book);
            byte[] data = serialize(book);
            byte[] meta = serializeMeta(book);
            if (data == null || meta == null) return null;
            return new RetokenizeResult(id, data, meta,
                    Library.buildCoverageIndexBytes(book));
        }
    }

    private static final class RetokenizeResult {
        final long id;
        final byte[] data;
        final byte[] meta;
        final byte[] coverageIndex;

        RetokenizeResult(long id, byte[] data, byte[] meta, byte[] coverageIndex) {
            this.id = id;
            this.data = data;
            this.meta = meta;
            this.coverageIndex = coverageIndex;
        }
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
    private static final int BOOK_MAGIC = 0x4D4B4232; // "MKB2"
    private static final int BOOK_MAGIC_V1 = 0x4D4B4231; // "MKB1"
    private static final int META_MAGIC = 0x4D4B4D32; // "MKM2"
    private static final int META_MAGIC_V1 = 0x4D4B4D31; // "MKM1"

    private static void writeStr(java.io.DataOutputStream out, String s) throws IOException {
        out.writeUTF(s == null ? "" : s);
    }

    private static byte[] serialize(Library.BookInfo book) {
        if (book == null) return null;
        try {
            ByteArrayOutputStream raw = new ByteArrayOutputStream(8192);
            raw.write((BOOK_MAGIC >>> 24) & 0xFF);
            raw.write((BOOK_MAGIC >>> 16) & 0xFF);
            raw.write((BOOK_MAGIC >>> 8) & 0xFF);
            raw.write(BOOK_MAGIC & 0xFF);
            java.util.zip.DeflaterOutputStream def = new java.util.zip.DeflaterOutputStream(raw);
            java.io.DataOutputStream out = new java.io.DataOutputStream(def);
            try {
                writeStr(out, book.title);
                writeStr(out, book.author);
                writeStr(out, book.fileName);
                out.writeInt(book.index);
                out.writeLong(book.addedAt);
                out.writeLong(book.charCount);
                out.writeDouble(book.dialoguePercent);
                out.writeDouble(book.avgSentenceLength);
                out.writeFloat(book.difficulty);
                if (book.cover == null) {
                    out.writeInt(-1);
                } else {
                    out.writeInt(book.cover.length);
                    out.write(book.cover);
                }
                out.writeInt(book.pageCount);
                out.writeInt(book.vocabCount);
                if (book.ruby == null) {
                    out.writeInt(-1);
                } else {
                    out.writeInt(book.ruby.size());
                    for (Map.Entry<String, String> e : book.ruby.entrySet()) {
                        writeStr(out, e.getKey());
                        writeStr(out, e.getValue());
                    }
                }
                out.writeInt(book.pages.size());
                for (Library.PageInfo page : book.pages) {
                    out.writeInt(page.number);
                    writeStr(out, page.text);
                    writeCountMap(out, page.vocab);
                    out.writeInt(page.snippets == null ? 0 : page.snippets.size());
                    if (page.snippets != null) {
                        for (String w : page.snippets.keySet()) writeStr(out, w);
                    }
                    writeCountMap(out, page.grams);
                }
                out.flush();
                def.finish();
            } finally {
                out.close();
            }
            return raw.toByteArray();
        } catch (Throwable e) {
            return null;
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
        if (book == null) return null;
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(512);
            java.io.DataOutputStream out = new java.io.DataOutputStream(baos);
            out.writeInt(META_MAGIC);
            writeStr(out, book.title);
            writeStr(out, book.author);
            writeStr(out, book.fileName);
            out.writeLong(book.addedAt);
            out.writeLong(book.charCount);
            out.writeDouble(book.dialoguePercent);
            out.writeDouble(book.avgSentenceLength);
            out.writeFloat(book.difficulty);
            if (book.cover == null) {
                out.writeInt(-1);
            } else {
                out.writeInt(book.cover.length);
                out.write(book.cover);
            }
            out.writeInt(book.pageCount > 0 ? book.pageCount : book.pages.size());
            out.writeInt(book.vocabCount > 0 ? book.vocabCount : book.vocab.size());
            out.flush();
            return baos.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    private static Library.BookInfo deserializeMeta(byte[] data) {
        if (data != null && data.length >= 4) {
            int magic = ((data[0] & 0xFF) << 24) | ((data[1] & 0xFF) << 16)
                    | ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
            if (magic == META_MAGIC || magic == META_MAGIC_V1) {
                try {
                    java.io.DataInputStream in = new java.io.DataInputStream(
                            new ByteArrayInputStream(data, 4, data.length - 4));
                    Library.BookInfo b = new Library.BookInfo();
                    b.title = in.readUTF();
                    b.author = in.readUTF();
                    b.fileName = in.readUTF();
                    b.addedAt = in.readLong();
                    b.charCount = in.readLong();
                    b.dialoguePercent = in.readDouble();
                    b.avgSentenceLength = in.readDouble();
                    if (magic == META_MAGIC) b.difficulty = in.readFloat();
                    else b.difficulty = -1f;
                    int coverLen = in.readInt();
                    if (coverLen >= 0) {
                        b.cover = new byte[coverLen];
                        in.readFully(b.cover);
                    }
                    b.pageCount = in.readInt();
                    b.vocabCount = in.readInt();
                    b.loaded = false;
                    return b;
                } catch (IOException e) {
                    return null;
                }
            }
        }
        Object o = readObject(data);
        if (o instanceof Library.BookMeta) {
            Library.BookInfo b = ((Library.BookMeta) o).toBook();
            // Legacy serialized rows predate difficulty; let the v22 backfill compute it.
            b.difficulty = -1f;
            return b;
        }
        return null;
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
        Library.BookInfo book = null;
        if (data.length >= 4) {
            int magic = ((data[0] & 0xFF) << 24) | ((data[1] & 0xFF) << 16)
                    | ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
            if (magic == BOOK_MAGIC || magic == BOOK_MAGIC_V1) {
                try {
                    java.util.zip.InflaterInputStream inf = new java.util.zip.InflaterInputStream(
                            new ByteArrayInputStream(data, 4, data.length - 4));
                    java.io.DataInputStream in = new java.io.DataInputStream(inf);
                    try {
                        book = new Library.BookInfo();
                        book.title = in.readUTF();
                        book.author = in.readUTF();
                        book.fileName = in.readUTF();
                        book.index = in.readInt();
                        book.addedAt = in.readLong();
                        book.charCount = in.readLong();
                        book.dialoguePercent = in.readDouble();
                        book.avgSentenceLength = in.readDouble();
                        if (magic == BOOK_MAGIC) book.difficulty = in.readFloat();
                        else book.difficulty = -1f;
                        int coverLen = in.readInt();
                        if (coverLen >= 0) {
                            book.cover = new byte[coverLen];
                            in.readFully(book.cover);
                        }
                        book.pageCount = in.readInt();
                        book.vocabCount = in.readInt();
                        int rubySize = in.readInt();
                        if (rubySize >= 0) {
                            book.ruby = new HashMap<String, String>(rubySize * 2);
                            for (int i = 0; i < rubySize; i++) {
                                book.ruby.put(in.readUTF(), in.readUTF());
                            }
                        }
                        int pageCount = in.readInt();
                        book.pages = new ArrayList<Library.PageInfo>(pageCount);
                        for (int i = 0; i < pageCount; i++) {
                            Library.PageInfo page = new Library.PageInfo();
                            page.number = in.readInt();
                            page.text = in.readUTF();
                            int vSize = in.readInt();
                            page.vocab = new java.util.LinkedHashMap<String, Integer>(vSize * 2);
                            for (int j = 0; j < vSize; j++) {
                                page.vocab.put(in.readUTF(), in.readInt());
                            }
                            int sSize = in.readInt();
                            page.snippets = new HashMap<String, String>(sSize * 2);
                            for (int j = 0; j < sSize; j++) {
                                page.snippets.put(in.readUTF(), "");
                            }
                            page.grams = readCountMap(in);
                            book.pages.add(page);
                        }
                    } finally {
                        in.close();
                    }
                } catch (IOException e) {
                    return null;
                }
            }
        }
        if (book == null) {
            Object o = readObject(data);
            if (!(o instanceof Library.BookInfo)) return null;
            book = (Library.BookInfo) o;
            // Legacy serialized rows predate difficulty.
            book.difficulty = -1f;
        }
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
