package com.buddyapps.jepubvocab;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Holds the whole library in memory: books, their pages, extracted vocabulary and
 * character-ngram profiles used to find books with similar content.
 */
public final class Library {

    public static final ArrayList<BookInfo> books = new ArrayList<BookInfo>();

    private static final int PAGE_CHARS = 1400;
    private static final int MAX_PAGES = 400;
    private static final int MAX_GRAMS = 180;
    // Bump when parsing changes so stored books are rebuilt once. StorageDb
    // uses this as its schema version, so old rows are dropped automatically.
    static final int CACHE_VERSION = 9;
    // Stored similarity shortlists are scored by matchScore(); bump when that
    // formula changes so existing libraries are re-ranked once after an update.
    private static final int PROFILE_VERSION = 5;
    private static final long serialVersionUID = 1L;

    private static StorageDb db;
    // Only the small metadata rows are in memory at launch. Full books and
    // similarity profiles are read from SQLite when a screen actually needs them.
    private static final HashMap<Integer, List<SimilarInfo>> bookSimilarCache =
            new HashMap<Integer, List<SimilarInfo>>();
    private static ArrayList<BookProfile> profiles;
    private static HashMap<String, Integer> profileWordDf;
    private static HashMap<String, Integer> profileGramDf;
    private static double[] profileWordNorm = new double[0];
    private static double[] profileGramNorm = new double[0];
    private static double[][] profileEmbed = new double[0][];
    private static boolean profilesReady;
    private static int totalVocabCount = -1;
    private static ArrayList<VocabEntry> allVocab;
    private static final int SIMILAR_TOP_K = 12;

    private Library() { }

    private static void ensureDb(Context c) {
        if (db == null) db = new StorageDb(c);
    }

    static synchronized void closeDb() {
        if (db != null) {
            try { db.checkpoint(); } catch (Throwable ignored) { }
            try { db.close(); } catch (Throwable ignored) { }
            db = null;
        }
    }

    private static void clearCaches() {
        Ui.clearCovers();
        allVocab = null;
        totalVocabCount = -1;
        bookSimilarCache.clear();
        profiles = null;
        profileWordDf = null;
        profileGramDf = null;
        profileWordNorm = new double[0];
        profileGramNorm = new double[0];
        profileEmbed = new double[0][];
        profilesReady = false;
        for (BookInfo b : books) b.coverage = null;
    }

    static synchronized void invalidateCoverage(Context c) {
        ensureDb(c);
        db.clearCoverage();
        for (BookInfo b : books) b.coverage = null;
        cachedKnownStates = null;
        cachedKnownGen = -1;
        coverageGeneration.incrementAndGet();
    }

    private static final java.util.concurrent.atomic.AtomicInteger coverageGeneration =
            new java.util.concurrent.atomic.AtomicInteger();
    private static volatile int cachedKnownGen = -1;
    private static volatile ConcurrentHashMap<String, Integer> cachedKnownStates = null;

    static int coverageGeneration() { return coverageGeneration.get(); }

    static ConcurrentHashMap<String, Integer> sharedKnownCache(int generation) {
        if (cachedKnownGen == generation && cachedKnownStates != null) {
            return cachedKnownStates;
        }
        synchronized (Library.class) {
            if (generation != coverageGeneration.get()) {
                return new ConcurrentHashMap<String, Integer>();
            }
            if (cachedKnownGen != generation || cachedKnownStates == null) {
                cachedKnownStates = new ConcurrentHashMap<String, Integer>(4096);
                cachedKnownGen = generation;
            }
            return cachedKnownStates;
        }
    }

    /**
     * Loads only metadata at launch. Dictionaries, page text and similarity
     * profiles are deferred until a screen or an import actually needs them.
     */
    public static void load(Context c) {
        ensureDb(c);
        books.clear();
        ArrayList<BookInfo> stored = db.loadMeta();
        if (!stored.isEmpty()) {
            books.addAll(stored);
            if (!packed(c)) {
                // One-time repack: early v1.35 rows were saved without string
                // canonicalisation and used far more space than necessary.
                ArrayList<BookInfo> full = new ArrayList<BookInfo>(stored.size());
                for (BookInfo m : stored) {
                    BookInfo b = db.loadBook(m.fileName);
                    if (b != null) {
                        if (b.difficulty < 0f && m.difficulty >= 0f) {
                            b.difficulty = m.difficulty;
                        }
                        full.add(b);
                    }
                }
                if (!full.isEmpty()) db.saveBooks(full);
                markPacked(c);
            }
        } else if (!migrated(c) || (!cleared(c) && hasCopiedEpubs(c))) {
            // First install, or a storage-format upgrade that dropped rows:
            // recover once from legacy files. An intentional clear is respected.
            migrateLegacy(c);
            markMigrated(c);
            markNotCleared(c);
        }
        prepare();
    }

    /** Parsing and similarity need the offline dictionaries; launch does not. */
    static void ensureDictionaries(Context c) {
        Tokenizer.ensureReady(c);
        EmbedVec.load(c);
    }

    private static File migrationMarker(Context c) {
        return new File(c.getFilesDir(), "storage.migrated");
    }

    private static boolean migrated(Context c) {
        return migrationMarker(c).exists();
    }

    private static void markMigrated(Context c) {
        try {
            migrationMarker(c).createNewFile();
        } catch (Throwable ignored) { }
    }

    private static File packedMarker(Context c) {
        return new File(c.getFilesDir(), "storage.packed");
    }

    private static boolean packed(Context c) {
        return packedMarker(c).exists();
    }

    private static void markPacked(Context c) {
        try {
            packedMarker(c).createNewFile();
        } catch (Throwable ignored) { }
    }

    private static File clearedMarker(Context c) {
        return new File(c.getFilesDir(), "storage.cleared");
    }

    private static boolean cleared(Context c) {
        return clearedMarker(c).exists();
    }

    private static void markCleared(Context c) {
        try {
            clearedMarker(c).createNewFile();
        } catch (Throwable ignored) { }
    }

    private static void markNotCleared(Context c) {
        if (clearedMarker(c).exists()) clearedMarker(c).delete();
    }

    private static boolean hasCopiedEpubs(Context c) {
        File[] files = booksDir(c).listFiles();
        if (files == null) return false;
        for (File f : files) {
            if (f.isFile() && f.getName().toLowerCase().endsWith(".epub")) return true;
        }
        return false;
    }

    private static File profileVersionMarker(Context c) {
        return new File(c.getFilesDir(), "profile.version");
    }

    private static boolean profileVersionOk(Context c) {
        File marker = profileVersionMarker(c);
        if (!marker.exists()) return false;
        try {
            DataInputStream in = new DataInputStream(new FileInputStream(marker));
            try {
                return in.readInt() == PROFILE_VERSION;
            } finally {
                in.close();
            }
        } catch (Throwable e) {
            return false;
        }
    }

    private static void markProfileVersion(Context c) {
        try {
            DataOutputStream out = new DataOutputStream(
                    new FileOutputStream(profileVersionMarker(c)));
            try {
                out.writeInt(PROFILE_VERSION);
            } finally {
                out.close();
            }
        } catch (Throwable ignored) { }
    }

    private static boolean legacyVersionOk(Context c) {
        File marker = new File(c.getFilesDir(), "library.version");
        if (!marker.exists()) return false;
        try {
            DataInputStream in = new DataInputStream(new FileInputStream(marker));
            try {
                return in.readInt() == CACHE_VERSION;
            } finally {
                in.close();
            }
        } catch (Throwable e) {
            return false;
        }
    }

    /** Moves an existing v1.34 library into SQLite once, then retires library.bin. */
    private static void migrateLegacy(Context c) {
        ensureDictionaries(c);
        File cache = new File(c.getFilesDir(), "library.bin");
        if (cache.exists() && legacyVersionOk(c)) {
            try {
                ObjectInputStream in = new ObjectInputStream(
                        new FileInputStream(cache));
                try {
                    Object o = in.readObject();
                    if (o instanceof List) {
                        for (Object x : (List<?>) o) {
                            if (x instanceof BookInfo) {
                                BookInfo b = (BookInfo) x;
                                b.difficulty = computeDifficulty(b);
                                books.add(b);
                            }
                        }
                    }
                } finally {
                    in.close();
                }
            } catch (Throwable e) {
                books.clear();
            }
        }
        // An import could have copied EPUBs but crashed before writing the cache.
        syncWithDisk(c);
        if (!books.isEmpty()) db.saveBooks(books);
        markPacked(c);
        markNotCleared(c);
        cache.delete();
        new File(c.getFilesDir(), "library.version").delete();
    }

    private static final class SyncResult {
        int added;
        boolean changed;
    }

    /** Used only by the one-time migration from copied EPUB files. */
    private static SyncResult syncWithDisk(Context c) {
        SyncResult result = new SyncResult();
        File dir = booksDir(c);
        if (!dir.exists()) dir.mkdirs();
        HashSet<String> known = new HashSet<String>();
        for (BookInfo b : books) known.add(b.fileName);
        File[] files = dir.listFiles();
        if (files != null) {
            Arrays.sort(files, new Comparator<File>() {
                @Override public int compare(File a, File b) {
                    return a.getName().compareToIgnoreCase(b.getName());
                }
            });
            for (File f : files) {
                if (!f.isFile() || !f.getName().toLowerCase().endsWith(".epub")) continue;
                if (known.contains(f.getName())) continue;
                BookInfo book = parseEpub(f);
                if (book != null) {
                    books.add(book);
                    known.add(f.getName());
                    result.added++;
                    result.changed = true;
                }
            }
        }
        return result;
    }

    /**
     * Parses picked EPUBs straight from their content URIs and stores only the
     * extracted text, vocabulary and resized cover. The source file is staged
     * in the cache directory just for the parse, then deleted.
     */
    public static synchronized int importUris(final Context c, List<Uri> uris) {
        ensureDb(c);
        ensureDictionaries(c);
        HashSet<String> known = new HashSet<String>();
        for (BookInfo b : books) known.add(b.fileName);
        final ArrayList<Uri> taskUris = new ArrayList<Uri>();
        final ArrayList<String> taskNames = new ArrayList<String>();
        for (int i = 0; i < uris.size(); i++) {
            Uri uri = uris.get(i);
            String name = sanitize(displayName(c, uri));
            if (!name.toLowerCase().endsWith(".epub")) name += ".epub";
            if (known.contains(name)) continue;
            known.add(name);
            taskUris.add(uri);
            taskNames.add(name);
        }
        int added = 0;
        if (taskUris.size() <= 1) {
            for (int i = 0; i < taskUris.size(); i++) {
                File tmp = new File(c.getCacheDir(),
                        "import_" + System.currentTimeMillis() + "_" + i + ".epub");
                try {
                    if (!streamToFile(c, taskUris.get(i), tmp)) continue;
                    BookInfo book = parseEpub(tmp, taskNames.get(i), System.currentTimeMillis());
                    if (book != null) {
                        db.clearProfiles();
                        db.insertBook(book);
                        books.add(book);
                        added++;
                    }
                } catch (Throwable e) {
                    // One bad file must not abort the rest of the import.
                } finally {
                    tmp.delete();
                }
            }
        } else {
            int threads = Math.min(4, Math.max(2, Runtime.getRuntime().availableProcessors()));
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(threads);
            ArrayList<java.util.concurrent.Future<BookInfo>> futures =
                    new ArrayList<java.util.concurrent.Future<BookInfo>>(taskUris.size());
            final long baseTs = System.currentTimeMillis();
            for (int i = 0; i < taskUris.size(); i++) {
                final int idx = i;
                final Uri uri = taskUris.get(i);
                final String name = taskNames.get(i);
                futures.add(pool.submit(new java.util.concurrent.Callable<BookInfo>() {
                    @Override public BookInfo call() {
                        File tmp = new File(c.getCacheDir(),
                                "import_" + baseTs + "_" + idx + ".epub");
                        try {
                            if (!streamToFile(c, uri, tmp)) return null;
                            return parseEpub(tmp, name, System.currentTimeMillis());
                        } catch (Throwable e) {
                            return null;
                        } finally {
                            tmp.delete();
                        }
                    }
                }));
            }
            pool.shutdown();
            boolean clearedProfiles = false;
            for (java.util.concurrent.Future<BookInfo> f : futures) {
                try {
                    BookInfo book = f.get();
                    if (book != null) {
                        if (!clearedProfiles) {
                            db.clearProfiles();
                            clearedProfiles = true;
                        }
                        db.insertBook(book);
                        books.add(book);
                        added++;
                    }
                } catch (Throwable e) {
                    // One bad file must not abort the rest of the import.
                }
            }
        }
        if (added > 0) {
            clearCaches();
            prepare();
            markMigrated(c);
            markPacked(c);
            markNotCleared(c);
        }
        return added;
    }

    private static String displayName(Context c, Uri uri) {
        String name = null;
        ContentResolver resolver = c.getContentResolver();
        Cursor cursor = resolver.query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
        if (cursor != null) {
            try {
                if (cursor.moveToFirst()) name = cursor.getString(0);
            } catch (Throwable e) {
                name = null;
            } finally {
                cursor.close();
            }
        }
        if (name == null || name.isEmpty()) name = uri.getLastPathSegment();
        return name == null || name.isEmpty() ? "book.epub" : name;
    }

    private static String sanitize(String name) {
        return name.replaceAll("[^A-Za-z0-9._\\u3000-\\u30ff\\u4e00-\\u9fff-]", "_");
    }

    private static boolean streamToFile(Context c, Uri uri, File dst) {
        InputStream in = null;
        FileOutputStream out = null;
        try {
            in = c.getContentResolver().openInputStream(uri);
            if (in == null) return false;
            out = new FileOutputStream(dst);
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return dst.length() > 0;
        } catch (Throwable e) {
            return false;
        } finally {
            try { if (in != null) in.close(); } catch (Exception ignored) { }
            try { if (out != null) out.close(); } catch (Exception ignored) { }
        }
    }

    /** Reloads only the lightweight metadata rows from SQLite. */
    public static void rebuild(Context c) {
        ensureDb(c);
        clearCaches();
        books.clear();
        books.addAll(db.loadMeta());
        prepare();
    }

    /**
     * Guards one book's body load. Deliberately separate from the Library class
     * lock: a background profile rebuild may take a while and must not block the
     * vocabulary/reader screen from opening its book.
     */
    private static final Object LOAD_LOCK = new Object();

    /** Loads the full parsed body for one book the first time it is opened. */
    public static BookInfo ensureBookLoaded(Context c, int index) {
        synchronized (LOAD_LOCK) {
            if (index < 0 || index >= books.size()) return null;
            ensureDb(c);
            BookInfo meta = books.get(index);
            if (meta.loaded) return meta;
            BookInfo full = db.loadBook(meta.fileName);
            if (full == null) return meta;
            full.index = index;
            full.loaded = true;
            if (full.pageCount <= 0) full.pageCount = meta.pageCount > 0
                    ? meta.pageCount : full.pages.size();
            if (full.vocabCount <= 0) full.vocabCount = meta.vocabCount > 0
                    ? meta.vocabCount : full.vocab.size();
            if ((full.cover == null || full.cover.length == 0) && meta.cover != null) {
                full.cover = meta.cover;
            }
            if (meta.difficulty >= 0f) {
                full.difficulty = meta.difficulty;
            }
            books.set(index, full);
            return full;
        }
    }

    public static void deleteBook(Context c, BookInfo book) {
        ensureDb(c);
        books.remove(book);
        db.delete(book.fileName);
        db.clearProfiles();
        File f = new File(booksDir(c), book.fileName);
        if (f.exists()) f.delete();
        if (books.isEmpty()) markCleared(c); else markNotCleared(c);
        clearCaches();
        prepare();
    }

    /** Removes computed data for one book but leaves any copied EPUB untouched. */
    public static void deleteComputed(Context c, BookInfo book) {
        ensureDb(c);
        books.remove(book);
        db.delete(book.fileName);
        db.clearProfiles();
        if (books.isEmpty()) markCleared(c); else markNotCleared(c);
        clearCaches();
        prepare();
    }

    /** Removes all computed data; copied EPUBs can still be imported again. */
    public static void clearComputed(Context c) {
        ensureDb(c);
        books.clear();
        db.clear();
        markCleared(c);
        clearCaches();
        prepare();
    }

    public static boolean deleteEpub(Context c, String fileName) {
        File f = new File(booksDir(c), fileName);
        return f.isFile() && f.delete();
    }

    public static int deleteAllEpubs(Context c) {
        File dir = booksDir(c);
        File[] files = dir.listFiles();
        int deleted = 0;
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().toLowerCase().endsWith(".epub") && f.delete()) {
                    deleted++;
                }
            }
        }
        return deleted;
    }

    public static File booksDir(Context c) {
        return new File(c.getFilesDir(), "books");
    }

    public static long computedBytes(Context c) {
        ensureDb(c);
        return db.dataBytes();
    }

    public static long bookBytes(Context c, String fileName) {
        ensureDb(c);
        return db.bytes(fileName);
    }

    public static int computedCount(Context c) {
        ensureDb(c);
        return db.count();
    }

    public static long databaseBytes(Context c) {
        return c.getDatabasePath("mokuroku.db").length();
    }

    /** Unique word count from metadata; no book bodies are loaded for this. */
    public static int totalVocab() {
        return totalVocabCount < 0 ? 0 : totalVocabCount;
    }

    public static Coverage coverageFor(Context c, BookInfo meta) {
        if (meta == null) return new Coverage();
        if (meta.coverage != null) return meta.coverage;
        // Nothing is marked known yet: every book would be 0%, so don't spend
        // time loading bodies just to cache that.
        if (!KnownWords.hasAnyKnown(c)) return new Coverage();
        ensureDb(c);
        ensureDictionaries(c);
        Coverage cached;
        synchronized (Library.class) {
            cached = db.loadCoverage(meta.fileName);
        }
        if (cached != null) { meta.coverage = cached; return cached; }
        Map<String, Integer> known = KnownWords.effectiveMap(c);
        return computeAndCacheCoverage(c, meta, known, coverageGeneration.get());
    }

    static Coverage computeAndCacheCoverage(Context c, BookInfo meta, Map<String, Integer> known, int generation) {
        if (meta == null) return new Coverage();
        if (meta.coverage != null) return meta.coverage;
        ensureDb(c);
        ensureDictionaries(c);
        byte[] idxBytes = db.loadCoverageIndex(meta.fileName);
        CoverageIndex idx = idxBytes != null ? CoverageIndex.fromBytes(idxBytes) : null;
        if (idx == null) {
            BookInfo full = meta.loaded ? meta : db.loadBook(meta.fileName);
            if (full == null) return new Coverage();
            idx = CoverageIndex.build(full);
            byte[] encoded = idx.toBytes();
            if (encoded != null) db.saveCoverageIndex(meta.fileName, encoded);
        }
        Coverage cov = idx.compute(known, sharedKnownCache(generation));
        synchronized (Library.class) {
            if (generation == coverageGeneration.get()) {
                meta.coverage = cov;
                db.saveCoverage(meta.fileName, cov);
            }
        }
        return cov;
    }

    public static Coverage computeCoverage(Context c, BookInfo book) {
        if (book == null) return new Coverage();
        ensureDictionaries(c);
        return computeCoverageWithKnown(book, KnownWords.effectiveMap(c));
    }

    static Coverage computeCoverageWithKnown(BookInfo book, Map<String, Integer> known) {
        Coverage cov = new Coverage();
        if (book == null) return cov;
        HashMap<String, Integer> vocab = book.vocabMap != null ? book.vocabMap : new HashMap<String, Integer>();
        HashMap<String, Integer> localState = new HashMap<String, Integer>(vocab.size() * 2);
        for (Map.Entry<String, Integer> e : vocab.entrySet()) {
            String w = e.getKey();
            int count = e.getValue() == null ? 0 : e.getValue();
            cov.uniTotal++;
            cov.occTotal += count;
            int st = resolveState(known, localState, w);
            if (st == KnownWords.MATURE) {
                cov.matureUni++; cov.matureOcc += count; cov.totalUni++; cov.totalOcc += count;
            } else if (st == KnownWords.YOUNG) {
                cov.youngUni++; cov.youngOcc += count; cov.totalUni++; cov.totalOcc += count;
            }
        }
        computeSentenceCoverage(book, known, localState, cov);
        return cov;
    }

    private static int resolveState(Map<String, Integer> known, Map<String, Integer> local, String word) {
        if (word == null) return KnownWords.UNKNOWN;
        Integer cached = local.get(word);
        if (cached != null) return cached;
        int st = KnownWords.stateFromMap(known, word);
        local.put(word, st);
        return st;
    }

    private static int resolveStateShared(Map<String, Integer> known,
                                          ConcurrentHashMap<String, Integer> shared, String word) {
        if (word == null) return KnownWords.UNKNOWN;
        Integer cached = shared.get(word);
        if (cached != null) return cached;
        int st = KnownWords.stateFromMap(known, word);
        shared.putIfAbsent(word, st);
        return st;
    }

    static byte[] buildCoverageIndexBytes(BookInfo book) {
        if (book == null) return null;
        return CoverageIndex.build(book).toBytes();
    }

    /** Compact per-book coverage index eliminating re-tokenization on KnownWords changes. */
    static final class CoverageIndex {
        private static final int MAGIC = 0x4D4B4331; // MKC1
        final String[] vocabWords;
        final int[] vocabCounts;
        final String[] contentWords;
        final int[] sentLengths;
        final int[] sentTokens;

        CoverageIndex(String[] vocabWords, int[] vocabCounts, String[] contentWords,
                      int[] sentLengths, int[] sentTokens) {
            this.vocabWords = vocabWords;
            this.vocabCounts = vocabCounts;
            this.contentWords = contentWords;
            this.sentLengths = sentLengths;
            this.sentTokens = sentTokens;
        }

        static CoverageIndex build(BookInfo book) {
            HashMap<String, Integer> vocab = book.vocabMap != null
                    ? book.vocabMap : new HashMap<String, Integer>();
            int vn = vocab.size();
            String[] vWords = new String[vn];
            int[] vCounts = new int[vn];
            int vi = 0;
            for (Map.Entry<String, Integer> e : vocab.entrySet()) {
                vWords[vi] = e.getKey() != null ? e.getKey() : "";
                vCounts[vi] = e.getValue() == null ? 0 : e.getValue();
                vi++;
            }

            final HashMap<String, Integer> wordToId = new HashMap<String, Integer>();
            final ArrayList<String> cWords = new ArrayList<String>();
            final ArrayList<Integer> sLens = new ArrayList<Integer>();
            final int[][] tokBuf = { new int[4096] };
            final int[] tokLen = { 0 };

            if (book.pages != null) {
                Tokenizer.RubyHints hints = Tokenizer.RubyHints.of(book.ruby);
                for (PageInfo p : book.pages) {
                    if (p == null || p.text == null) continue;
                    List<String> sentences = splitSentences(p.text);
                    for (String s : sentences) {
                        if (s == null) continue;
                        final int startTok = tokLen[0];
                        Tokenizer.tokenize(s, hints, new Tokenizer.TokenConsumer() {
                            @Override public void onToken(String word, int startOffset) {
                                if (!Tokenizer.isKeepableWord(word)) return;
                                if (!JMDict.isContentWord(word)) return;
                                Integer id = wordToId.get(word);
                                if (id == null) {
                                    id = cWords.size();
                                    wordToId.put(word, id);
                                    cWords.add(word);
                                }
                                int pos = tokLen[0];
                                if (pos == tokBuf[0].length) {
                                    tokBuf[0] = Arrays.copyOf(tokBuf[0], tokBuf[0].length * 2);
                                }
                                tokBuf[0][pos] = id;
                                tokLen[0] = pos + 1;
                            }
                        });
                        int len = tokLen[0] - startTok;
                        if (len > 0) sLens.add(len);
                    }
                }
            }

            int[] lengths = new int[sLens.size()];
            for (int i = 0; i < sLens.size(); i++) lengths[i] = sLens.get(i);
            return new CoverageIndex(
                    vWords,
                    vCounts,
                    cWords.toArray(new String[cWords.size()]),
                    lengths,
                    Arrays.copyOf(tokBuf[0], tokLen[0])
            );
        }

        Coverage compute(Map<String, Integer> known, ConcurrentHashMap<String, Integer> shared) {
            Coverage cov = new Coverage();
            for (int i = 0; i < vocabWords.length; i++) {
                int count = vocabCounts[i];
                cov.uniTotal++;
                cov.occTotal += count;
                int st = resolveStateShared(known, shared, vocabWords[i]);
                if (st == KnownWords.MATURE) {
                    cov.matureUni++; cov.matureOcc += count; cov.totalUni++; cov.totalOcc += count;
                } else if (st == KnownWords.YOUNG) {
                    cov.youngUni++; cov.youngOcc += count; cov.totalUni++; cov.totalOcc += count;
                }
            }
            byte[] wordState = new byte[contentWords.length];
            for (int u = 0; u < contentWords.length; u++) {
                wordState[u] = (byte) resolveStateShared(known, shared, contentWords[u]);
            }
            int pos = 0;
            for (int i = 0; i < sentLengths.length; i++) {
                int len = sentLengths[i];
                int unknown = 0;
                for (int j = 0; j < len; j++) {
                    if (wordState[sentTokens[pos++]] == KnownWords.UNKNOWN) unknown++;
                }
                cov.sentTotal++;
                if (unknown == 0) cov.readableSent++;
                else if (unknown == 1) cov.i1Sent++;
            }
            return cov;
        }

        byte[] toBytes() {
            try {
                ByteArrayOutputStream baos = new ByteArrayOutputStream(4096);
                DeflaterOutputStream def = new DeflaterOutputStream(baos);
                DataOutputStream out = new DataOutputStream(def);
                out.writeInt(MAGIC);
                out.writeInt(vocabWords.length);
                for (int i = 0; i < vocabWords.length; i++) {
                    out.writeUTF(vocabWords[i]);
                    out.writeInt(vocabCounts[i]);
                }
                out.writeInt(contentWords.length);
                for (int i = 0; i < contentWords.length; i++) {
                    out.writeUTF(contentWords[i]);
                }
                out.writeInt(sentLengths.length);
                for (int i = 0; i < sentLengths.length; i++) {
                    out.writeInt(sentLengths[i]);
                }
                out.writeInt(sentTokens.length);
                for (int i = 0; i < sentTokens.length; i++) {
                    out.writeInt(sentTokens[i]);
                }
                out.close();
                return baos.toByteArray();
            } catch (IOException e) {
                return null;
            }
        }

        static CoverageIndex fromBytes(byte[] raw) {
            if (raw == null || raw.length == 0) return null;
            try {
                DataInputStream in = new DataInputStream(
                        new InflaterInputStream(new ByteArrayInputStream(raw)));
                if (in.readInt() != MAGIC) { in.close(); return null; }
                int vn = in.readInt();
                String[] vWords = new String[vn];
                int[] vCounts = new int[vn];
                for (int i = 0; i < vn; i++) {
                    vWords[i] = in.readUTF();
                    vCounts[i] = in.readInt();
                }
                int un = in.readInt();
                String[] cWords = new String[un];
                for (int i = 0; i < un; i++) {
                    cWords[i] = in.readUTF();
                }
                int sn = in.readInt();
                int[] sLens = new int[sn];
                for (int i = 0; i < sn; i++) {
                    sLens[i] = in.readInt();
                }
                int tn = in.readInt();
                int[] sToks = new int[tn];
                for (int i = 0; i < tn; i++) {
                    sToks[i] = in.readInt();
                }
                in.close();
                return new CoverageIndex(vWords, vCounts, cWords, sLens, sToks);
            } catch (IOException e) {
                return null;
            }
        }
    }

    private static void computeSentenceCoverage(BookInfo book, final Map<String, Integer> known,
                                                final Map<String, Integer> local, Coverage cov) {
        if (book.pages == null) return;
        Tokenizer.RubyHints hints = Tokenizer.RubyHints.of(book.ruby);
        for (PageInfo p : book.pages) {
            if (p == null || p.text == null) continue;
            List<String> sentences = splitSentences(p.text);
            for (String s : sentences) {
                if (s == null) continue;
                final int[] unknown = {0};
                final int[] content = {0};
                Tokenizer.tokenize(s, hints, new Tokenizer.TokenConsumer() {
                    @Override public void onToken(String word, int startOffset) {
                        if (!Tokenizer.isKeepableWord(word)) return;
                        if (!JMDict.isContentWord(word)) return;
                        content[0]++;
                        if (resolveState(known, local, word) == KnownWords.UNKNOWN) unknown[0]++;
                    }
                });
                if (content[0] == 0) continue;
                cov.sentTotal++;
                if (unknown[0] == 0) cov.readableSent++;
                else if (unknown[0] == 1) cov.i1Sent++;
            }
        }
    }

    private static List<String> splitSentences(String text) {
        ArrayList<String> out = new ArrayList<String>();
        if (text == null) return out;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            cur.append(c);
            if (c == '。' || c == '！' || c == '？' || c == '!' || c == '?' || c == '\n') {
                String s = cur.toString().trim();
                if (!s.isEmpty()) out.add(s);
                cur.setLength(0);
            }
        }
        String tail = cur.toString().trim();
        if (!tail.isEmpty()) out.add(tail);
        return out;
    }

    /** Builds the tiny row used by the Library list and by sorting. */
    static BookMeta metaFor(BookInfo book) {
        BookMeta m = new BookMeta();
        m.title = book.title;
        m.author = book.author;
        m.fileName = book.fileName;
        m.addedAt = book.addedAt;
        m.charCount = book.charCount;
        m.dialoguePercent = book.dialoguePercent;
        m.avgSentenceLength = book.avgSentenceLength;
        m.difficulty = book.difficulty;
        m.cover = book.cover;
        m.pageCount = book.pageCount > 0 ? book.pageCount : book.pages.size();
        m.vocabCount = book.vocabCount > 0 ? book.vocabCount : book.vocab.size();
        return m;
    }

    /**
     * Vocabulary merged across every book. Each body is read once, on the
     * caller's background thread, and then kept in memory until reload.
     */
    public static synchronized ArrayList<VocabEntry> allVocabulary(Context c) {
        if (allVocab != null) return allVocab;
        ensureDb(c);
        HashMap<String, Integer> counts = new HashMap<String, Integer>();
        HashMap<String, String> snippets = new HashMap<String, String>();
        for (int i = 0; i < books.size(); i++) {
            BookInfo b = ensureBookLoaded(c, i);
            for (VocabEntry v : b.vocab) {
                Integer old = counts.get(v.word);
                counts.put(v.word, old == null ? v.count : old + v.count);
                if (!snippets.containsKey(v.word)) {
                    String s = b.snippets.get(v.word);
                    snippets.put(v.word, s == null ? v.snippet : s);
                }
            }
        }
        final Map<String, Integer> countsMap = counts;
        ArrayList<String> words = new ArrayList<String>(counts.keySet());
        Collections.sort(words, new Comparator<String>() {
            @Override public int compare(String a, String b) {
                int n = countsMap.get(b).compareTo(countsMap.get(a));
                return n != 0 ? n : a.compareTo(b);
            }
        });
        ArrayList<VocabEntry> entries = new ArrayList<VocabEntry>(words.size());
        for (String w : words) {
            String s = snippets.get(w);
            entries.add(new VocabEntry(w, countsMap.get(w), s == null ? "" : s));
        }
        allVocab = entries;
        return entries;
    }

    /**
     * Vocabulary in order of first appearance. Uses a temporary word->position
     * map and reuses the existing VocabEntry objects, so no second vocabulary
     * model is kept in memory after the caller drops the returned list.
     */
    public static ArrayList<VocabEntry> chronologicalVocab(Context c, BookInfo book) {
        ensureDictionaries(c);
        BookInfo full = ensureBookLoaded(c, book.index);
        if (full == null) return new ArrayList<VocabEntry>();
        book = full;
        final HashMap<String, Integer> order = new HashMap<String, Integer>();
        boolean hasChrono = !book.pages.isEmpty()
                && (book.pages.get(0).vocab instanceof java.util.LinkedHashMap);
        if (hasChrono) {
            int seq = 0;
            for (PageInfo page : book.pages) {
                for (String word : page.vocab.keySet()) {
                    if (!order.containsKey(word)) order.put(word, seq++);
                }
            }
        } else {
            final int[] seq = new int[1];
            Tokenizer.TokenConsumer collector = new Tokenizer.TokenConsumer() {
                @Override public void onToken(String word, int startOffset) {
                    if (!order.containsKey(word)) order.put(word, seq[0]++);
                }
            };
            Tokenizer.RubyHints hints = Tokenizer.RubyHints.of(book.ruby);
            for (PageInfo page : book.pages) {
                Tokenizer.tokenize(page.text, hints, collector);
            }
        }
        ArrayList<VocabEntry> out = new ArrayList<VocabEntry>(book.vocab);
        Collections.sort(out, new Comparator<VocabEntry>() {
            @Override public int compare(VocabEntry a, VocabEntry b) {
                Integer pa = order.get(a.word);
                Integer pb = order.get(b.word);
                int c = Integer.compare(pa == null ? Integer.MAX_VALUE : pa,
                        pb == null ? Integer.MAX_VALUE : pb);
                return c != 0 ? c : Integer.compare(b.count, a.count);
            }
        });
        return out;
    }

    /** Reindexes the lightweight list; no dictionaries or bodies are touched. */
    private static void prepare() {
        Ui.clearCovers();
        bookSimilarCache.clear();
        profiles = null;
        profileWordDf = null;
        profileGramDf = null;
        profileWordNorm = new double[0];
        profileGramNorm = new double[0];
        profileEmbed = new double[0][];
        profilesReady = false;
        int total = 0;
        for (int i = 0; i < books.size(); i++) {
            books.get(i).index = i;
            total += books.get(i).vocabCount;
        }
        totalVocabCount = total;
        allVocab = null;
    }

    private static HashMap<String, Integer> toSimilarityVocab(
            Map<String, Integer> raw, Map<String, String> lemmaCache) {
        HashMap<String, Integer> out = new HashMap<String, Integer>(raw.size());
        for (Map.Entry<String, Integer> e : raw.entrySet()) {
            String key = e.getKey();
            String base;
            if (lemmaCache != null && lemmaCache.containsKey(key)) {
                base = lemmaCache.get(key);
            } else {
                base = JMDict.similarityForm(key);
                if (lemmaCache != null) lemmaCache.put(key, base);
            }
            if (!Tokenizer.isKeepableWord(base)) {
                continue;
            }
            Integer old = out.get(base);
            out.put(base, old == null ? e.getValue() : old + e.getValue());
        }
        return out;
    }

    private static double tf(int count) {
        return count <= 0 ? 0.0 : 1.0 + Math.log(count);
    }

    private static void increment(Map<String, Integer> counts, String key) {
        Integer old = counts.get(key);
        counts.put(key, old == null ? 1 : old + 1);
    }

    private static double weight(String gram, int count) {
        Integer d = profileGramDf == null ? null : profileGramDf.get(gram);
        int docFreq = d == null ? 0 : d;
        double idf = Math.log((books.size() + 1.0) / (docFreq + 1.0)) + 1.0;
        return tf(count) * idf;
    }

    private static double wordWeight(String word, int count) {
        Integer d = profileWordDf == null ? null : profileWordDf.get(word);
        int docFreq = d == null ? 0 : d;
        double idf = Math.log((books.size() + 1.0) / (docFreq + 1.0)) + 1.0;
        return tf(count) * idf * JitenRank.weight(word);
    }

    /** L2-normalized semantic fingerprint of a lemma-keyed vocabulary map. */
    private static double[] embeddingVector(Map<String, Integer> simVocab) {
        double[] v = new double[EmbedVec.DIM];
        if (simVocab == null || !EmbedVec.isLoaded()) return v;
        for (Map.Entry<String, Integer> e : simVocab.entrySet()) {
            double w = wordWeight(e.getKey(), e.getValue());
            EmbedVec.accumulateInto(e.getKey(), w, v);
        }
        double norm = 0.0;
        for (double x : v) norm += x * x;
        if (norm > 0) {
            double inv = 1.0 / Math.sqrt(norm);
            for (int d = 0; d < EmbedVec.DIM; d++) v[d] *= inv;
        }
        return v;
    }

    private static double cosine(double dot, double na, double nb) {
        if (na <= 0 || nb <= 0) return 0.0;
        double value = dot / Math.sqrt(na * nb);
        if (value < 0) value = 0;
        if (value > 1) value = 1;
        return value;
    }

    /**
     * Blend rank-weighted content-lemma overlap (sublinear TF) with
     * character-pattern overlap. Low shared-word counts are damped so a
     * single coincidental word cannot dominate short-text matches.
     */
    private static double matchScore(Map<String, Integer> vocabA,
                                     Map<String, Integer> gramsA,
                                     int otherIndex) {
        return matchScore(vocabA, gramsA, otherIndex, embeddingVector(vocabA));
    }

    /** Same score with the caller's semantic vector reused across candidates. */
    private static double matchScore(Map<String, Integer> vocabA,
                                     Map<String, Integer> gramsA,
                                     int otherIndex, double[] embedA) {
        if (books.size() < 2 || profiles == null || otherIndex >= profiles.size()) return 0.0;
        BookProfile other = profiles.get(otherIndex);
        Map<String, Integer> otherVocab = other.simVocab;
        double wordDot = 0.0;
        double wordNorm = 0.0;
        int shared = 0;
        for (Map.Entry<String, Integer> e : vocabA.entrySet()) {
            double w = wordWeight(e.getKey(), e.getValue());
            wordNorm += w * w;
            Integer count = otherVocab.get(e.getKey());
            if (count != null) {
                wordDot += w * wordWeight(e.getKey(), count);
                shared++;
            }
        }
        double wordCos = cosine(wordDot, wordNorm, profileWordNorm[otherIndex]);
        if (shared < 3) wordCos *= shared / 3.0;
        double gramDot = 0.0;
        double gramNorm = 0.0;
        for (Map.Entry<String, Integer> e : gramsA.entrySet()) {
            double w = weight(e.getKey(), e.getValue());
            gramNorm += w * w;
            Integer count = other.grams.get(e.getKey());
            if (count != null) gramDot += w * weight(e.getKey(), count);
        }
        double gramCos = cosine(gramDot, gramNorm, profileGramNorm[otherIndex]);
        if (!EmbedVec.isLoaded() || embedA == null || embedA.length != EmbedVec.DIM
                || otherIndex >= profileEmbed.length
                || profileEmbed[otherIndex].length != EmbedVec.DIM) {
            return (2.0 * wordCos + gramCos) / 3.0;
        }
        double embedDot = 0.0;
        double[] embedB = profileEmbed[otherIndex];
        for (int d = 0; d < EmbedVec.DIM; d++) embedDot += embedA[d] * embedB[d];
        return 0.50 * wordCos + 0.25 * cosine(embedDot, 1.0, 1.0) + 0.25 * gramCos;
    }

    private static synchronized void ensureProfiles(Context c) {
        ensureDb(c);
        if (!profileVersionOk(c)) db.clearProfiles();
        if (profilesReady && profiles != null && profiles.size() == books.size()) return;
        ArrayList<BookProfile> stored = db.loadProfiles();
        boolean complete = stored.size() == books.size();
        for (int i = 0; complete && i < stored.size(); i++) {
            if (stored.get(i) == null) complete = false;
        }
        if (complete) {
            ensureDictionaries(c);
            profiles = stored;
            prepareProfileStats();
            profilesReady = true;
            return;
        }
        rebuildProfiles(c);
    }

    // Dense term IDs and CSR inverted-index postings for fast similarity scoring.
    private static HashMap<String, Integer> wordTermIds = new HashMap<String, Integer>();
    private static HashMap<String, Integer> gramTermIds = new HashMap<String, Integer>();
    private static double[] wordBaseWeight = new double[0]; // idf * JitenRank.weight
    private static double[] gramIdf = new double[0];
    private static int[] wordPostOffset = new int[0];
    private static int[] wordPostBook = new int[0];
    private static double[] wordPostWeight = new double[0];
    private static int[] gramPostOffset = new int[0];
    private static int[] gramPostBook = new int[0];
    private static double[] gramPostWeight = new double[0];

    private static void prepareProfileStats() {
        profileWordDf = new HashMap<String, Integer>();
        profileGramDf = new HashMap<String, Integer>();
        int n = profiles == null ? 0 : profiles.size();
        for (int i = 0; i < n; i++) {
            BookProfile p = profiles.get(i);
            if (p == null) continue;
            for (String g : p.grams.keySet()) increment(profileGramDf, g);
            for (String w : p.simVocab.keySet()) increment(profileWordDf, w);
        }

        int vw = profileWordDf.size();
        wordTermIds = new HashMap<String, Integer>(Math.max(16, (int) (vw / 0.75f) + 1));
        wordBaseWeight = new double[vw];
        wordPostOffset = new int[vw + 1];
        int tid = 0;
        int totalWordPostings = 0;
        for (Map.Entry<String, Integer> e : profileWordDf.entrySet()) {
            String w = e.getKey();
            int df = e.getValue();
            wordTermIds.put(w, tid);
            double idf = Math.log((n + 1.0) / (df + 1.0)) + 1.0;
            wordBaseWeight[tid] = idf * JitenRank.weight(w);
            wordPostOffset[tid] = totalWordPostings;
            totalWordPostings += df;
            tid++;
        }
        wordPostOffset[vw] = totalWordPostings;
        wordPostBook = new int[totalWordPostings];
        wordPostWeight = new double[totalWordPostings];
        int[] wordCursor = Arrays.copyOf(wordPostOffset, vw);

        int vg = profileGramDf.size();
        gramTermIds = new HashMap<String, Integer>(Math.max(16, (int) (vg / 0.75f) + 1));
        gramIdf = new double[vg];
        gramPostOffset = new int[vg + 1];
        int gid = 0;
        int totalGramPostings = 0;
        for (Map.Entry<String, Integer> e : profileGramDf.entrySet()) {
            String g = e.getKey();
            int df = e.getValue();
            gramTermIds.put(g, gid);
            gramIdf[gid] = Math.log((n + 1.0) / (df + 1.0)) + 1.0;
            gramPostOffset[gid] = totalGramPostings;
            totalGramPostings += df;
            gid++;
        }
        gramPostOffset[vg] = totalGramPostings;
        gramPostBook = new int[totalGramPostings];
        gramPostWeight = new double[totalGramPostings];
        int[] gramCursor = Arrays.copyOf(gramPostOffset, vg);

        profileWordNorm = new double[n];
        profileGramNorm = new double[n];
        profileEmbed = new double[n][EmbedVec.DIM];
        boolean hasEmbed = EmbedVec.isLoaded();
        for (int i = 0; i < n; i++) {
            BookProfile p = profiles.get(i);
            if (p == null) continue;
            double[] embed = profileEmbed[i];
            for (Map.Entry<String, Integer> e : p.simVocab.entrySet()) {
                Integer idObj = wordTermIds.get(e.getKey());
                if (idObj == null) continue;
                int id = idObj;
                double w = tf(e.getValue()) * wordBaseWeight[id];
                profileWordNorm[i] += w * w;
                int pos = wordCursor[id]++;
                wordPostBook[pos] = i;
                wordPostWeight[pos] = w;
                if (hasEmbed) EmbedVec.accumulateInto(e.getKey(), w, embed);
            }
            if (hasEmbed) {
                double norm = 0.0;
                for (double x : embed) norm += x * x;
                if (norm > 0) {
                    double inv = 1.0 / Math.sqrt(norm);
                    for (int d = 0; d < EmbedVec.DIM; d++) embed[d] *= inv;
                }
            }
            for (Map.Entry<String, Integer> e : p.grams.entrySet()) {
                Integer idObj = gramTermIds.get(e.getKey());
                if (idObj == null) continue;
                int id = idObj;
                double w = tf(e.getValue()) * gramIdf[id];
                profileGramNorm[i] += w * w;
                int pos = gramCursor[id]++;
                gramPostBook[pos] = i;
                gramPostWeight[pos] = w;
            }
        }
    }

    /**
     * Builds every book's fingerprint and similarity shortlist once, after an
     * import or deletion. This is the expensive pass that no longer runs at
     * launch; it is triggered on a background thread when similarity is used.
     */
    private static synchronized void rebuildProfiles(Context c) {
        ensureDb(c);
        ensureDictionaries(c);
        int n = books.size();
        List<BookProfile> existing = profiles;
        if ((existing == null || existing.isEmpty()) && profileVersionOk(c)) {
            existing = db.loadProfiles();
        }
        HashMap<String, String> lemmaCache = new HashMap<String, String>();
        ArrayList<BookProfile> built = new ArrayList<BookProfile>(n);
        for (int i = 0; i < n; i++) {
            BookProfile prev = existing != null && i < existing.size() ? existing.get(i) : null;
            if (prev != null && prev.simVocab != null && !prev.simVocab.isEmpty()) {
                BookProfile reused = new BookProfile();
                reused.simVocab = prev.simVocab;
                reused.grams = prev.grams != null ? prev.grams : new HashMap<String, Integer>();
                built.add(reused);
                continue;
            }
            BookInfo info = books.get(i);
            BookInfo full = info.loaded ? info : db.loadBook(info.fileName);
            BookProfile p = new BookProfile();
            if (full != null) {
                p.simVocab = toSimilarityVocab(full.vocabMap, lemmaCache);
                if (full.grams != null) p.grams = full.grams;
            }
            built.add(p);
        }
        profiles = built;
        prepareProfileStats();

        double[][] matrix = new double[n][n];
        double[] wordDot = new double[n];
        int[] shared = new int[n];
        double[] gramDot = new double[n];
        boolean hasEmbed = EmbedVec.isLoaded();
        for (int i = 0; i < n; i++) {
            BookProfile a = profiles.get(i);
            Arrays.fill(wordDot, i + 1, n, 0.0);
            Arrays.fill(shared, i + 1, n, 0);
            Arrays.fill(gramDot, i + 1, n, 0.0);
            for (Map.Entry<String, Integer> e : a.simVocab.entrySet()) {
                Integer tidObj = wordTermIds.get(e.getKey());
                if (tidObj == null) continue;
                int tid = tidObj;
                double wi = tf(e.getValue()) * wordBaseWeight[tid];
                int end = wordPostOffset[tid + 1];
                for (int pos = wordPostOffset[tid]; pos < end; pos++) {
                    int j = wordPostBook[pos];
                    if (j > i) {
                        wordDot[j] += wi * wordPostWeight[pos];
                        shared[j]++;
                    }
                }
            }
            for (Map.Entry<String, Integer> e : a.grams.entrySet()) {
                Integer gidObj = gramTermIds.get(e.getKey());
                if (gidObj == null) continue;
                int gid = gidObj;
                double gi = tf(e.getValue()) * gramIdf[gid];
                int end = gramPostOffset[gid + 1];
                for (int pos = gramPostOffset[gid]; pos < end; pos++) {
                    int j = gramPostBook[pos];
                    if (j > i) {
                        gramDot[j] += gi * gramPostWeight[pos];
                    }
                }
            }
            double[] embedA = profileEmbed[i];
            double wordNormA = profileWordNorm[i];
            double gramNormA = profileGramNorm[i];
            for (int j = i + 1; j < n; j++) {
                double wordCos = cosine(wordDot[j], wordNormA, profileWordNorm[j]);
                if (shared[j] < 3) wordCos *= shared[j] / 3.0;
                double gramCos = cosine(gramDot[j], gramNormA, profileGramNorm[j]);
                double score;
                if (!hasEmbed || embedA.length != EmbedVec.DIM
                        || profileEmbed[j].length != EmbedVec.DIM) {
                    score = (2.0 * wordCos + gramCos) / 3.0;
                } else {
                    double embedDot = 0.0;
                    double[] embedB = profileEmbed[j];
                    for (int d = 0; d < EmbedVec.DIM; d++) embedDot += embedA[d] * embedB[d];
                    score = 0.50 * wordCos + 0.25 * cosine(embedDot, 1.0, 1.0) + 0.25 * gramCos;
                }
                matrix[i][j] = score;
                matrix[j][i] = score;
            }
        }
        int[][] top = new int[n][];
        for (int i = 0; i < n; i++) {
            ArrayList<SimilarInfo> row = new ArrayList<SimilarInfo>(n);
            for (int j = 0; j < n; j++) {
                if (j != i) row.add(new SimilarInfo(j, matrix[i][j], null));
            }
            Collections.sort(row);
            int k = Math.min(SIMILAR_TOP_K, row.size());
            int[] best = new int[k];
            for (int t = 0; t < k; t++) best[t] = row.get(t).bookIndex;
            top[i] = best;
        }
        for (int i = 0; i < n; i++) {
            // Union of this book's strongest matches and every book that lists
            // this one, so similar lists are reciprocal instead of one-way.
            LinkedHashSet<Integer> candidates = new LinkedHashSet<Integer>();
            for (int j : top[i]) candidates.add(j);
            for (int j = 0; j < n; j++) {
                if (j == i) continue;
                for (int k : top[j]) {
                    if (k == i) { candidates.add(j); break; }
                }
            }
            ArrayList<SimilarInfo> out = new ArrayList<SimilarInfo>(candidates.size());
            for (int j : candidates) out.add(new SimilarInfo(j, matrix[i][j], null));
            Collections.sort(out);
            for (SimilarInfo s : out) {
                s.shared = sharedWords(profiles.get(i).simVocab,
                        profiles.get(s.bookIndex).simVocab);
            }
            profiles.get(i).similar = out;
        }
        db.saveProfiles(books, profiles);
        markProfileVersion(c);
        profilesReady = true;
        bookSimilarCache.clear();
    }

    public static synchronized List<SimilarInfo> similarToBook(Context c, BookInfo source) {
        ensureProfiles(c);
        List<SimilarInfo> cached = bookSimilarCache.get(source.index);
        if (cached != null) return cached;
        BookProfile p = profiles.get(source.index);
        List<SimilarInfo> out = p.similar == null
                ? new ArrayList<SimilarInfo>() : p.similar;
        bookSimilarCache.put(source.index, out);
        return out;
    }

    public static synchronized List<SimilarInfo> similarToPage(Context c, PageInfo page,
                                                              BookInfo source) {
        ensureProfiles(c);
        ensureDictionaries(c);
        Map<String, Integer> pageSim = toSimilarityVocab(page.vocab, null);
        double[] pageEmbed = embeddingVector(pageSim);
        int n = books.size();
        double[] wordDot = new double[n];
        int[] shared = new int[n];
        double[] gramDot = new double[n];
        double wordNorm = 0.0;
        for (Map.Entry<String, Integer> e : pageSim.entrySet()) {
            Integer tidObj = wordTermIds.get(e.getKey());
            double w;
            if (tidObj != null) {
                int tid = tidObj;
                w = tf(e.getValue()) * wordBaseWeight[tid];
                int end = wordPostOffset[tid + 1];
                for (int pos = wordPostOffset[tid]; pos < end; pos++) {
                    int j = wordPostBook[pos];
                    wordDot[j] += w * wordPostWeight[pos];
                    shared[j]++;
                }
            } else {
                w = wordWeight(e.getKey(), e.getValue());
            }
            wordNorm += w * w;
        }
        double gramNorm = 0.0;
        for (Map.Entry<String, Integer> e : page.grams.entrySet()) {
            Integer gidObj = gramTermIds.get(e.getKey());
            double g;
            if (gidObj != null) {
                int gid = gidObj;
                g = tf(e.getValue()) * gramIdf[gid];
                int end = gramPostOffset[gid + 1];
                for (int pos = gramPostOffset[gid]; pos < end; pos++) {
                    int j = gramPostBook[pos];
                    gramDot[j] += g * gramPostWeight[pos];
                }
            } else {
                g = weight(e.getKey(), e.getValue());
            }
            gramNorm += g * g;
        }
        boolean hasEmbed = EmbedVec.isLoaded() && pageEmbed != null
                && pageEmbed.length == EmbedVec.DIM;
        ArrayList<SimilarInfo> out = new ArrayList<SimilarInfo>(Math.max(0, n - 1));
        for (int i = 0; i < n; i++) {
            if (i == source.index) continue;
            double wordCos = cosine(wordDot[i], wordNorm, profileWordNorm[i]);
            if (shared[i] < 3) wordCos *= shared[i] / 3.0;
            double gramCos = cosine(gramDot[i], gramNorm, profileGramNorm[i]);
            double score;
            if (!hasEmbed || i >= profileEmbed.length
                    || profileEmbed[i].length != EmbedVec.DIM) {
                score = (2.0 * wordCos + gramCos) / 3.0;
            } else {
                double embedDot = 0.0;
                double[] embedB = profileEmbed[i];
                for (int d = 0; d < EmbedVec.DIM; d++) embedDot += pageEmbed[d] * embedB[d];
                score = 0.50 * wordCos + 0.25 * cosine(embedDot, 1.0, 1.0) + 0.25 * gramCos;
            }
            out.add(new SimilarInfo(i, score, null));
        }
        Collections.sort(out);
        if (out.size() > 5) out = new ArrayList<SimilarInfo>(out.subList(0, 5));
        for (SimilarInfo s : out) {
            s.shared = sharedWords(pageSim, profiles.get(s.bookIndex).simVocab);
        }
        return out;
    }

    private static List<String> sharedWords(Map<String, Integer> a, Map<String, Integer> b) {
        final int LIMIT = 5;
        String[] bestWords = new String[LIMIT];
        int[] bestRanks = new int[LIMIT];
        int[] bestCounts = new int[LIMIT];
        int size = 0;

        for (Map.Entry<String, Integer> e : a.entrySet()) {
            int countA = e.getValue();
            if (countA < 2) continue;
            String w = e.getKey();
            Integer countB = b.get(w);
            if (countB == null || countB < 2) continue;
            int rank = JitenRank.rank(w);
            if (rank <= 100) continue;

            int pos = size;
            while (pos > 0) {
                int rCmp = Integer.compare(rank, bestRanks[pos - 1]);
                if (rCmp < 0) break;
                if (rCmp == 0) {
                    int cCmp = Integer.compare(countA, bestCounts[pos - 1]);
                    if (cCmp < 0) break;
                    if (cCmp == 0 && w.compareTo(bestWords[pos - 1]) >= 0) break;
                }
                if (pos < LIMIT) {
                    bestWords[pos] = bestWords[pos - 1];
                    bestRanks[pos] = bestRanks[pos - 1];
                    bestCounts[pos] = bestCounts[pos - 1];
                }
                pos--;
            }
            if (pos < LIMIT) {
                bestWords[pos] = w;
                bestRanks[pos] = rank;
                bestCounts[pos] = countA;
                if (size < LIMIT) size++;
            }
        }
        ArrayList<String> common = new ArrayList<String>(size);
        for (int i = 0; i < size; i++) common.add(bestWords[i]);
        return common;
    }

    // ------------------------------------------------------------------ EPUB

    private static String findOpfPath(ZipFile zip) throws IOException {
        byte[] container = readEntry(zip, "META-INF/container.xml");
        String opfPath = null;
        if (container != null) {
            Matcher m = Pattern.compile("full-path\\s*=\\s*\"([^\"]+)\"").matcher(
                    new String(container, "UTF-8"));
            if (m.find()) opfPath = decodeRef(m.group(1));
        }
        if (opfPath == null) {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                String name = en.nextElement().getName();
                if (name.toLowerCase().endsWith(".opf")) { opfPath = name; break; }
            }
        }
        return opfPath;
    }

    private static String firstCreator(String opf) {
        Matcher m = Pattern.compile("<dc:creator\\b[^>]*>(.*?)</dc:creator>",
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(opf);
        if (!m.find()) return "";
        String author = htmlToText(m.group(1)).trim();
        // EPUBs sometimes list "Family, Given" or a role suffix.
        int comma = author.indexOf(',');
        if (comma > 0 && comma < author.length() - 1) {
            author = author.substring(comma + 1).trim() + " "
                    + author.substring(0, comma).trim();
        }
        return author.replaceAll("\\s+", " ").trim();
    }

    private static BookInfo parseEpub(File file) {
        return parseEpub(file, file.getName(), file.lastModified());
    }

    private static BookInfo parseEpub(File file, String fileName, long addedAt) {
        try {
            ZipFile zip = new ZipFile(file);
            try {
                String opfPath = findOpfPath(zip);
                if (opfPath == null) return null;

                byte[] opfBytes = readEntry(zip, opfPath);
                if (opfBytes == null) return null;
                String opf = new String(opfBytes, "UTF-8");
                String title = "Untitled";
                Matcher tm = Pattern.compile("<dc:title\\b[^>]*>(.*?)</dc:title>",
                        Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(opf);
                if (tm.find()) {
                    title = htmlToText(tm.group(1)).trim();
                }
                if (title.isEmpty()) title = stripExtension(fileName);

                String opfDir = opfPath.contains("/")
                        ? opfPath.substring(0, opfPath.lastIndexOf('/')) : "";
                HashMap<String, String> manifest = new HashMap<String, String>();
                Matcher im = Pattern.compile("<item\\b([^>]*)>", Pattern.CASE_INSENSITIVE)
                        .matcher(opf);
                while (im.find()) {
                    String attrs = im.group(1);
                    String id = attr(attrs, "id");
                    String href = attr(attrs, "href");
                    if (!id.isEmpty() && !href.isEmpty()) manifest.put(id, href);
                }

                ArrayList<String> hrefs = new ArrayList<String>();
                Matcher sm = Pattern.compile("<itemref\\b([^>]*)>", Pattern.CASE_INSENSITIVE)
                        .matcher(opf);
                while (sm.find()) {
                    String href = manifest.get(attr(sm.group(1), "idref"));
                    if (href != null) hrefs.add(href);
                }
                if (hrefs.isEmpty()) {
                    for (String href : manifest.values()) if (isHtml(href)) hrefs.add(href);
                }
                if (hrefs.isEmpty()) {
                    Enumeration<? extends ZipEntry> en = zip.entries();
                    while (en.hasMoreElements()) {
                        String name = en.nextElement().getName();
                        if (isHtml(name)) hrefs.add(name);
                    }
                    Collections.sort(hrefs);
                }

                StringBuilder all = new StringBuilder();
                HashMap<String, String> ruby = new HashMap<String, String>();
                for (String href : hrefs) {
                    if (!isHtml(href)) continue;
                    String path = resolve(opfDir, href);
                    byte[] data = readEntry(zip, path);
                    if (data == null) continue;
                    String html = new String(data, "UTF-8");
                    collectRuby(html, ruby);
                    String text = htmlToText(html);
                    if (text.length() < 15) continue;
                    if (all.length() > 0) all.append("\n\n");
                    all.append(text);
                    if (all.length() > 600000) break;
                }
                if (all.length() < 15) return null;

                BookInfo book = new BookInfo();
                book.title = title;
                book.author = firstCreator(opf);
                book.fileName = fileName;
                book.addedAt = addedAt;
                book.ruby = ruby;
                String fullText = all.toString();
                computeTextStats(fullText, book);
                book.cover = extractCover(zip, opf, opfDir, manifest);
                book.pages = splitPages(fullText, ruby);
                for (PageInfo page : book.pages) {
                    for (Map.Entry<String, Integer> e : page.vocab.entrySet()) {
                        Integer old = book.vocabMap.get(e.getKey());
                        book.vocabMap.put(e.getKey(),
                                old == null ? e.getValue() : old + e.getValue());
                    }
                    for (Map.Entry<String, String> e : page.snippets.entrySet()) {
                        if (!book.snippets.containsKey(e.getKey())) {
                            book.snippets.put(e.getKey(), e.getValue());
                        }
                    }
                    for (Map.Entry<String, Integer> e : page.grams.entrySet()) {
                        Integer old = book.grams.get(e.getKey());
                        book.grams.put(e.getKey(),
                                old == null ? e.getValue() : old + e.getValue());
                    }
                }
                book.vocab = toVocabList(book.vocabMap, book.snippets);
                trimGrams(book.grams);
                for (PageInfo page : book.pages) trimGrams(page.grams);
                book.difficulty = computeDifficulty(book);
                return book;
            } finally {
                zip.close();
            }
        } catch (Throwable e) {
            // OutOfMemoryError is an Error, not an Exception. A single oversized
            // EPUB must not take down the whole import or the app.
            return null;
        }
    }

    private static byte[] readEntry(ZipFile zip, String name) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null) {
            String tail = "/" + name;
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry z = en.nextElement();
                String n = z.getName();
                if (n.endsWith(tail) || n.equals(name)) { entry = z; break; }
            }
        }
        if (entry == null) return null;
        InputStream in = zip.getInputStream(entry);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            in.close();
        }
        return out.toByteArray();
    }

    private static String attr(String attrs, String name) {
        Matcher m = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*=\\s*\"([^\"]*)\"",
                Pattern.CASE_INSENSITIVE).matcher(attrs);
        if (m.find()) return decodeRef(m.group(1));
        m = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*=\\s*'([^']*)'",
                Pattern.CASE_INSENSITIVE).matcher(attrs);
        if (m.find()) return decodeRef(m.group(1));
        return "";
    }

    private static String decodeRef(String s) {
        if (s.indexOf('%') < 0) return s;
        try { return URLDecoder.decode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }

    private static String resolve(String dir, String href) {
        String path = href.split("#")[0].split("\\?")[0];
        path = decodeRef(path).replace('\\', '/');
        if (path.startsWith("/")) return path.substring(1);
        ArrayList<String> parts = new ArrayList<String>();
        if (!dir.isEmpty()) Collections.addAll(parts, dir.split("/"));
        for (String p : path.split("/")) {
            if (p.isEmpty() || p.equals(".")) continue;
            if (p.equals("..")) {
                if (!parts.isEmpty()) parts.remove(parts.size() - 1);
            } else {
                parts.add(p);
            }
        }
        StringBuilder out = new StringBuilder();
        for (String p : parts) {
            if (out.length() > 0) out.append('/');
            out.append(p);
        }
        return out.toString();
    }

    private static boolean isHtml(String name) {
        String n = name.toLowerCase();
        return n.endsWith(".html") || n.endsWith(".htm") || n.endsWith(".xhtml")
                || n.contains("text/html");
    }

    private static String stripExtension(String name) {
        int i = name.lastIndexOf('.');
        return i > 0 ? name.substring(0, i) : name;
    }

    private static boolean matchesIgnoreCase(String s, int from, String name) {
        if (from < 0 || from + name.length() > s.length()) return false;
        for (int k = 0; k < name.length(); k++) {
            char a = s.charAt(from + k);
            char b = name.charAt(k);
            if (a >= 'A' && a <= 'Z') a = (char) (a + 32);
            if (b >= 'A' && b <= 'Z') b = (char) (b + 32);
            if (a != b) return false;
        }
        return true;
    }

    private static boolean tagIs(String s, int from, int to, String name) {
        return to - from == name.length() && matchesIgnoreCase(s, from, name);
    }

    private static int tagEnd(String s, int from) {
        int limit = Math.min(s.length(), from + 160);
        for (int i = from; i < limit; i++) if (s.charAt(i) == '>') return i;
        return -1;
    }

    private static int skipBlock(String s, int from, String tag) {
        int n = s.length();
        for (int i = from; i < n - 1; i++) {
            if (s.charAt(i) == '<' && s.charAt(i + 1) == '/') {
                int p = i + 2;
                while (p < n && Character.isWhitespace(s.charAt(p))) p++;
                if (matchesIgnoreCase(s, p, tag)) {
                    int q = p + tag.length();
                    while (q < n && s.charAt(q) != '>') q++;
                    if (q < n) return q + 1;
                }
            }
        }
        return n;
    }

    private static boolean isBlockTag(String s, int from, int to) {
        if (tagIs(s, from, to, "p") || tagIs(s, from, to, "div")
                || tagIs(s, from, to, "li") || tagIs(s, from, to, "tr")
                || tagIs(s, from, to, "section") || tagIs(s, from, to, "blockquote")
                || tagIs(s, from, to, "article")) return true;
        return to - from == 2 && (s.charAt(from) == 'h' || s.charAt(from) == 'H')
                && s.charAt(from + 1) >= '1' && s.charAt(from + 1) <= '6';
    }

    private static String entityText(String token) {
        if (token.startsWith("#x") || token.startsWith("#X")) {
            try {
                int v = Integer.parseInt(token.substring(2), 16);
                return v > 0 && v <= 0xFFFF ? String.valueOf((char) v) : null;
            } catch (Exception e) { return null; }
        }
        if (token.startsWith("#")) {
            try {
                int v = Integer.parseInt(token.substring(1));
                return v > 0 && v <= 0xFFFF ? String.valueOf((char) v) : null;
            } catch (Exception e) { return null; }
        }
        if (token.equalsIgnoreCase("nbsp")) return " ";
        if (token.equalsIgnoreCase("amp")) return "&";
        if (token.equalsIgnoreCase("lt")) return "<";
        if (token.equalsIgnoreCase("gt")) return ">";
        if (token.equalsIgnoreCase("quot")) return "\"";
        if (token.equalsIgnoreCase("apos")) return "'";
        if (token.equalsIgnoreCase("mdash")) return "—";
        if (token.equalsIgnoreCase("ndash")) return "–";
        if (token.equalsIgnoreCase("hellip")) return "…";
        return null;
    }

    private static void appendNewline(StringBuilder out) {
        int len = out.length();
        if (len == 0) return;
        if (out.charAt(len - 1) != '\n') {
            out.append('\n');
        } else if (len < 2 || out.charAt(len - 2) != '\n') {
            // Keep at most one blank line, matching the old \n{3,} -> \n\n rule.
            out.append('\n');
        }
    }

    /**
     * Collects {@code <ruby>base<rt>reading</rt></ruby>} pairs before the main
     * text pass drops the readings. Handles group-ruby, mono-ruby with
     * multiple {@code <rb>/<rt>} pairs or interleaved bases, strips {@code <rp>}
     * fallback parentheses, and keeps the first reading for repeated bases.
     */
    private static void collectRuby(String html, Map<String, String> out) {
        int i = 0;
        int n = html.length();
        while (i < n) {
            int start = findTagStart(html, "<ruby", i);
            if (start < 0) return;
            int openEnd = html.indexOf('>', start);
            if (openEnd < 0) return;
            int close = indexOfIgnoreCase(html, "</ruby>", openEnd + 1);
            if (close < 0) return;
            String inner = stripRubyRp(html.substring(openEnd + 1, close));
            int baseCursor = 0;
            int search = 0;
            while (true) {
                int rt = findTagStart(inner, "<rt", search);
                if (rt < 0) break;
                int rtOpen = inner.indexOf('>', rt);
                if (rtOpen < 0) break;
                if (rtOpen > 0 && inner.charAt(rtOpen - 1) == '/') {
                    baseCursor = rtOpen + 1;
                    search = baseCursor;
                    continue;
                }
                int rtClose = indexOfIgnoreCase(inner, "</rt>", rtOpen + 1);
                if (rtClose < 0) break;
                String base = htmlToText(inner.substring(baseCursor, rt)).trim();
                String reading = htmlToText(inner.substring(rtOpen + 1, rtClose)).trim();
                if (base.length() > 0 && base.length() <= 24
                        && !reading.isEmpty()
                        && hasRubyContent(base) && hasRubyContent(reading)
                        && !out.containsKey(base)) {
                    out.put(base, reading);
                }
                baseCursor = rtClose + 5;
                search = baseCursor;
            }
            i = close + 7;
        }
    }

    /** Removes {@code <rp>...</rp>} fallback markup from a ruby block. */
    private static String stripRubyRp(String s) {
        int pos = findTagStart(s, "<rp", 0);
        if (pos < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        int cur = 0;
        while (pos >= 0) {
            sb.append(s, cur, pos);
            int openEnd = s.indexOf('>', pos);
            if (openEnd < 0) return sb.toString();
            if (openEnd > 0 && s.charAt(openEnd - 1) == '/') {
                cur = openEnd + 1;
            } else {
                int close = indexOfIgnoreCase(s, "</rp>", openEnd + 1);
                if (close < 0) {
                    cur = openEnd + 1;
                    break;
                }
                cur = close + 5;
            }
            pos = findTagStart(s, "<rp", cur);
        }
        sb.append(s, cur, s.length());
        return sb.toString();
    }

    private static boolean hasRubyContent(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetterOrDigit(s.charAt(i))) return true;
        }
        return false;
    }

    private static int indexOfIgnoreCase(String s, String needle, int from) {
        int max = s.length() - needle.length();
        for (int i = Math.max(0, from); i <= max; i++) {
            if (s.regionMatches(true, i, needle, 0, needle.length())) return i;
        }
        return -1;
    }

    /** Finds an opening tag whose name is not a prefix of a longer tag. */
    private static int findTagStart(String s, String tagName, int from) {
        int max = s.length() - tagName.length();
        for (int i = Math.max(0, from); i <= max; i++) {
            if (!s.regionMatches(true, i, tagName, 0, tagName.length())) continue;
            int after = i + tagName.length();
            if (after >= s.length()) continue;
            char c = s.charAt(after);
            if (c == '>' || c == '/' || Character.isWhitespace(c)) return i;
        }
        return -1;
    }

    // Single pass: strip tags, decode entities, fold full-width ASCII and
    // collapse whitespace in one buffer. No regex recompilation or intermediate
    // strings for every XHTML file in every EPUB.
    private static String htmlToText(String html) {
        StringBuilder out = new StringBuilder(html.length());
        boolean pendingSpace = false;
        int n = html.length();
        int i = 0;
        while (i < n) {
            char c = html.charAt(i);
            if (c == '<') {
                int gt = tagEnd(html, i + 1);
                if (gt > i + 1) {
                    char first = html.charAt(i + 1);
                    if (Character.isLetter(first) || first == '/' || first == '!') {
                        int ns = i + 1;
                        boolean closing = html.charAt(ns) == '/';
                        if (closing) ns++;
                        while (ns < gt && Character.isWhitespace(html.charAt(ns))) ns++;
                        int ne = ns;
                        while (ne < gt && !Character.isWhitespace(html.charAt(ne))
                                && html.charAt(ne) != '/') ne++;
                        if (!closing) {
                            if (tagIs(html, ns, ne, "script")) {
                                i = skipBlock(html, gt + 1, "script");
                                pendingSpace = true;
                                continue;
                            }
                            if (tagIs(html, ns, ne, "style")) {
                                i = skipBlock(html, gt + 1, "style");
                                pendingSpace = true;
                                continue;
                            }
                            if (tagIs(html, ns, ne, "head")) {
                                i = skipBlock(html, gt + 1, "head");
                                pendingSpace = true;
                                continue;
                            }
                            // Ruby annotations are readings, not prose: without
                            // this 行<rt>い</rt>った becomes the bogus token 行い.
                            if (tagIs(html, ns, ne, "rt")) {
                                i = skipBlock(html, gt + 1, "rt");
                                continue;
                            }
                            if (tagIs(html, ns, ne, "rp")) {
                                i = skipBlock(html, gt + 1, "rp");
                                continue;
                            }
                        }
                        if (tagIs(html, ns, ne, "br") || isBlockTag(html, ns, ne)) {
                            pendingSpace = false;
                            appendNewline(out);
                        }
                        i = gt + 1;
                        continue;
                    }
                }
            }
            if (c == '&') {
                int semi = -1;
                int limit = Math.min(n, i + 14);
                for (int k = i + 1; k < limit; k++) {
                    char e = html.charAt(k);
                    if (e == ';') { semi = k; break; }
                    if (e == '<' || e == '&') break;
                }
                if (semi > i + 1) {
                    String rep = entityText(html.substring(i + 1, semi));
                    if (rep != null) {
                        if (rep.equals(" ")) {
                            pendingSpace = true;
                        } else {
                            if (pendingSpace && out.length() > 0
                                    && out.charAt(out.length() - 1) != '\n') out.append(' ');
                            pendingSpace = false;
                            for (int k = 0; k < rep.length(); k++) {
                                char r = rep.charAt(k);
                                out.append(r >= 0xFF01 && r <= 0xFF5E
                                        ? (char) (r - 0xFEE0) : r);
                            }
                        }
                        i = semi + 1;
                        continue;
                    }
                }
            }
            if (Character.isWhitespace(c)) {
                if (c == '\n') {
                    pendingSpace = false;
                    appendNewline(out);
                } else {
                    pendingSpace = true;
                }
                i++;
                continue;
            }
            if (pendingSpace && out.length() > 0
                    && out.charAt(out.length() - 1) != '\n') out.append(' ');
            pendingSpace = false;
            out.append(c >= 0xFF01 && c <= 0xFF5E ? (char) (c - 0xFEE0) : c);
            i++;
        }
        while (out.length() > 0) {
            char last = out.charAt(out.length() - 1);
            if (last != ' ' && last != '\n') break;
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    private static double clamp01(double v) {
        return v < 0.0 ? 0.0 : (v > 1.0 ? 1.0 : v);
    }

    private static boolean isDifficultyKanji(char c) {
        return (c >= '\u4E00' && c <= '\u9FFF')
                || (c >= '\u3400' && c <= '\u4DBF')
                || (c >= '\uF900' && c <= '\uFAFF');
    }

    /** Mergesort parallel primitive arrays of ranks and counts ascending by rank. */
    private static void sortRankCounts(int[] ranks, int[] counts, int n) {
        if (n <= 1) return;
        int[] tempRanks = new int[n];
        int[] tempCounts = new int[n];
        for (int width = 1; width < n; width <<= 1) {
            for (int lo = 0; lo < n; lo += width << 1) {
                int mid = Math.min(lo + width, n);
                int hi = Math.min(lo + (width << 1), n);
                int i = lo, j = mid, k = lo;
                while (i < mid && j < hi) {
                    if (ranks[i] <= ranks[j]) {
                        tempRanks[k] = ranks[i];
                        tempCounts[k] = counts[i];
                        i++;
                    } else {
                        tempRanks[k] = ranks[j];
                        tempCounts[k] = counts[j];
                        j++;
                    }
                    k++;
                }
                while (i < mid) {
                    tempRanks[k] = ranks[i];
                    tempCounts[k] = counts[i];
                    i++;
                    k++;
                }
                while (j < hi) {
                    tempRanks[k] = ranks[j];
                    tempCounts[k] = counts[j];
                    j++;
                    k++;
                }
            }
            System.arraycopy(tempRanks, 0, ranks, 0, n);
            System.arraycopy(tempCounts, 0, counts, 0, n);
        }
    }

    /**
     * Objective per-book difficulty rating from 0.0 (easiest) to 5.0 (hardest),
     * or -1f when the book has no text or no eligible vocabulary. Independent
     * of the user's known-word state.
     */
    static float computeDifficulty(BookInfo book) {
        if (book == null) return -1f;
        long kanji = 0;
        long nonSpace = 0;
        long uniqueKanji = 0;
        long[] kanjiSeen = new long[1024]; // 65536 bits, one per UTF-16 char
        if (book.pages != null) {
            for (PageInfo page : book.pages) {
                String text = page == null ? null : page.text;
                if (text == null) continue;
                for (int i = 0; i < text.length(); i++) {
                    char c = text.charAt(i);
                    if (Character.isWhitespace(c)) continue;
                    nonSpace++;
                    if (isDifficultyKanji(c)) {
                        kanji++;
                        int word = c >>> 6;
                        long bit = 1L << (c & 63);
                        if ((kanjiSeen[word] & bit) == 0) {
                            kanjiSeen[word] |= bit;
                            uniqueKanji++;
                        }
                    }
                }
            }
        }
        if (nonSpace == 0) return -1f;

        HashMap<String, Integer> map = book.vocabMap;
        DictBin dict = JMDict.dict();
        int[] ranks = null;
        int[] counts = null;
        int entryCount = 0;
        long vocabCount = 0;
        long rareCount = 0;
        double clampedLogSum = 0.0;
        int uniqueWords = 0;
        if (map != null && dict != null && !map.isEmpty()) {
            ranks = new int[map.size()];
            counts = new int[map.size()];
            for (Map.Entry<String, Integer> e : map.entrySet()) {
                String w = e.getKey();
                Integer countObj = e.getValue();
                int count = countObj == null ? 0 : countObj;
                if (count <= 0 || w == null || w.isEmpty()) continue;
                if (!Tokenizer.isKeepableWord(w)) continue;
                if (!JMDict.isContentWord(w)) continue;
                if (JMNedict.isName(w)) continue;
                if (dict.lookup(w) < 0) continue;
                int rank = JitenRank.rank(w);
                ranks[entryCount] = rank;
                counts[entryCount] = count;
                entryCount++;
                uniqueWords++;
                vocabCount += count;
                if (rank > 10000) rareCount += count;
                clampedLogSum += Math.log(Math.min(rank, 150000) + 2.0) * count;
            }
        }
        if (vocabCount == 0) return -1f;

        double meanLog = clampedLogSum / vocabCount;
        double vocabMean = clamp01((meanLog - 5.2) / (7.6 - 5.2));

        sortRankCounts(ranks, counts, entryCount);
        int p90Rank = ranks[entryCount - 1];
        long cumulative = 0;
        for (int i = 0; i < entryCount; i++) {
            cumulative += counts[i];
            if (cumulative >= 0.90 * vocabCount) {
                p90Rank = ranks[i];
                break;
            }
        }
        double vocabP90 = clamp01(
                (Math.log(p90Rank + 2.0) - Math.log(1800.0))
                        / (Math.log(30000.0) - Math.log(1800.0)));
        double rarePct = (double) rareCount / vocabCount;
        double rareScore = clamp01((rarePct - 0.02) / (0.20 - 0.02));
        double vocabScore = 0.35 * vocabMean + 0.35 * vocabP90 + 0.30 * rareScore;

        double uniqueKanjiScore = clamp01(
                (Math.log(Math.max(uniqueKanji, 1)) - Math.log(400.0))
                        / (Math.log(3200.0) - Math.log(400.0)));
        double kanjiRatio = (double) kanji / nonSpace;
        double kanjiRatioScore = clamp01((kanjiRatio - 0.12) / (0.36 - 0.12));
        double kanjiScore = 0.65 * uniqueKanjiScore + 0.35 * kanjiRatioScore;

        double sentScore = clamp01((book.avgSentenceLength - 14.0) / (46.0 - 14.0));
        double narrationScore = clamp01((70.0 - book.dialoguePercent) / (70.0 - 15.0));
        double uniqueWordScore = clamp01(
                (Math.log(Math.max(uniqueWords, 1)) - Math.log(1000.0))
                        / (Math.log(16000.0) - Math.log(1000.0)));
        double effectiveChars = book.charCount > 0 ? book.charCount : nonSpace;
        double lengthScore = clamp01(
                (Math.log(effectiveChars) - Math.log(8000.0))
                        / (Math.log(250000.0) - Math.log(8000.0)));

        double raw = 0.38 * vocabScore
                + 0.22 * kanjiScore
                + 0.13 * sentScore
                + 0.07 * narrationScore
                + 0.10 * uniqueWordScore
                + 0.10 * lengthScore;
        double scaled = raw * 5.0;
        if (scaled < 0.0) scaled = 0.0;
        if (scaled > 5.0) scaled = 5.0;
        return (float) (Math.round(scaled * 10.0) / 10.0);
    }

    /** Computes character count, dialogue percentage, and average sentence length. */
    private static void computeTextStats(String text, BookInfo book) {
        long totalChars = 0;
        long dialogueChars = 0;
        long sentenceChars = 0;
        long sentenceCount = 0;
        boolean inDialogue = false;
        boolean hasContent = false;
        boolean prevNewline = false;
        long curSentenceChars = 0;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                // Reset unclosed quotes across block breaks (\n\n) so a missing
                // closing bracket never taints the rest of the book, while
                // keeping single-<br> line wraps inside dialogue intact.
                if (prevNewline) inDialogue = false;
                prevNewline = true;
                if (hasContent && curSentenceChars > 0) {
                    sentenceChars += curSentenceChars;
                    sentenceCount++;
                }
                curSentenceChars = 0;
                hasContent = false;
                continue;
            }
            prevNewline = false;
            if (Character.isWhitespace(c)) continue;

            totalChars++;
            if (c == '\u300c') { // 「
                inDialogue = true;
                dialogueChars++;
            } else if (c == '\u300d') { // 」
                if (inDialogue) dialogueChars++;
                inDialogue = false;
            } else if (inDialogue) {
                dialogueChars++;
            }

            curSentenceChars++;
            if (Character.isLetterOrDigit(c)) hasContent = true;

            if (c == '\u3002' || c == '\uff01' || c == '\uff1f' || c == '!' || c == '?') {
                if (hasContent && curSentenceChars > 0) {
                    sentenceChars += curSentenceChars;
                    sentenceCount++;
                }
                curSentenceChars = 0;
                hasContent = false;
            }
        }
        if (hasContent && curSentenceChars > 0) {
            sentenceChars += curSentenceChars;
            sentenceCount++;
        }

        book.charCount = totalChars;
        book.dialoguePercent = totalChars > 0 ? (dialogueChars * 100.0) / totalChars : 0.0;
        book.avgSentenceLength = sentenceCount > 0 ? (double) sentenceChars / sentenceCount : 0.0;
    }

    /** Finds the EPUB cover image and downsizes it to keep the app small. */
    private static byte[] extractCover(ZipFile zip, String opf, String opfDir,
                                       Map<String, String> manifest) {
        String href = null;
        Matcher m = Pattern.compile("<meta\\b[^>]*name\\s*=\\s*[\"']cover[\"']"
                + "[^>]*content\\s*=\\s*[\"']([^\"']+)[\"']",
                Pattern.CASE_INSENSITIVE).matcher(opf);
        if (m.find()) href = manifest.get(m.group(1));
        if (href == null) {
            Matcher im = Pattern.compile("<item\\b([^>]*)>", Pattern.CASE_INSENSITIVE)
                    .matcher(opf);
            while (im.find()) {
                String attrs = im.group(1);
                if (attr(attrs, "properties").toLowerCase().contains("cover-image")) {
                    String candidate = attr(attrs, "href");
                    if (!candidate.isEmpty()) { href = candidate; break; }
                }
            }
        }
        byte[] data = null;
        if (href != null) {
            try { data = readEntry(zip, resolve(opfDir, href)); }
            catch (Exception e) { data = null; }
        }
        if (data == null) {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry z = en.nextElement();
                String name = z.getName().toLowerCase();
                if (name.contains("cover") && (name.endsWith(".jpg")
                        || name.endsWith(".jpeg") || name.endsWith(".png"))) {
                    try {
                        data = readEntry(zip, z.getName());
                        if (data != null) break;
                    } catch (Exception e) { data = null; }
                }
            }
        }
        if (data == null) return null;
        return compressCover(data);
    }

    private static byte[] compressCover(byte[] data) {
        try {
            // Decode a downscaled sample first: full-size covers in some EPUBs
            // are large enough to exhaust the heap during BitmapFactory.decode.
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            while (bounds.outWidth / sample > 720 || bounds.outHeight / sample > 960) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bm = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (bm == null) return null;
            int w = bm.getWidth();
            int h = bm.getHeight();
            float scale = Math.min(1f, Math.min(360f / w, 480f / h));
            int nw = Math.max(1, Math.round(w * scale));
            int nh = Math.max(1, Math.round(h * scale));
            Bitmap small = (nw == w && nh == h)
                    ? bm : Bitmap.createScaledBitmap(bm, nw, nh, true);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.JPEG, 78, out);
            if (small != bm) small.recycle();
            bm.recycle();
            return out.toByteArray();
        } catch (Throwable e) {
            return null;
        }
    }

    // -------------------------------------------------------------- tokenize

    private static HashMap<String, Integer> tokenize(final String text,
                                                     final Map<String, String> snippets) {
        return tokenize(text, snippets, null);
    }

    private static HashMap<String, Integer> tokenize(final String text,
                                                     final Map<String, String> snippets,
                                                     Tokenizer.RubyHints hints) {
        final HashMap<String, Integer> counts = new java.util.LinkedHashMap<String, Integer>();
        Tokenizer.tokenize(text, hints, new Tokenizer.TokenConsumer() {
            @Override public void onToken(String word, int startOffset) {
                Integer old = counts.get(word);
                counts.put(word, old == null ? 1 : old + 1);
                if (!snippets.containsKey(word)) {
                    snippets.put(word, makeSnippet(text, word, startOffset));
                }
            }
        });
        return counts;
    }

    private static HashMap<String, Integer> makeGrams(String text) {
        HashMap<String, Integer> grams = new HashMap<String, Integer>();
        char prev = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Tokenizer.isJapanese(c)) {
                if (prev != 0) {
                    String g = "" + prev + c;
                    Integer old = grams.get(g);
                    grams.put(g, old == null ? 1 : old + 1);
                }
                prev = c;
            } else {
                prev = 0;
            }
        }
        return grams;
    }

    private static void trimGrams(HashMap<String, Integer> grams) {
        if (grams.size() <= MAX_GRAMS) return;
        List<Map.Entry<String, Integer>> list =
                new ArrayList<Map.Entry<String, Integer>>(grams.entrySet());
        Collections.sort(list, new Comparator<Map.Entry<String, Integer>>() {
            @Override public int compare(Map.Entry<String, Integer> a,
                                         Map.Entry<String, Integer> b) {
                int c = b.getValue().compareTo(a.getValue());
                return c != 0 ? c : a.getKey().compareTo(b.getKey());
            }
        });
        HashMap<String, Integer> kept = new HashMap<String, Integer>();
        for (int i = 0; i < MAX_GRAMS && i < list.size(); i++) {
            kept.put(list.get(i).getKey(), list.get(i).getValue());
        }
        grams.clear();
        grams.putAll(kept);
    }

    private static ArrayList<VocabEntry> toVocabList(
            final Map<String, Integer> counts, Map<String, String> snippets) {
        ArrayList<String> words = new ArrayList<String>(counts.keySet());
        Collections.sort(words, new Comparator<String>() {
            @Override public int compare(String a, String b) {
                int c = counts.get(b).compareTo(counts.get(a));
                return c != 0 ? c : a.compareTo(b);
            }
        });
        ArrayList<VocabEntry> out = new ArrayList<VocabEntry>();
        for (String w : words) {
            String s = snippets.get(w);
            out.add(new VocabEntry(w, counts.get(w), s == null ? "" : s));
        }
        return out;
    }

    /** Recreates the short quotation shown for a word from the page text. */
    static String makeSnippet(String text, String word, int pos) {
        int len = text.length();
        if (pos < 0) {
            pos = text.indexOf(word);
            if (pos < 0 && word.length() >= 2) {
                pos = text.indexOf(word.substring(0, word.length() - 1));
            }
            if (pos < 0) pos = 0;
        }
        int from = Math.max(0, pos - 18);
        int to = Math.min(len, pos + word.length() + 22);
        return "…" + text.substring(from, to).replace('\n', ' ').trim() + "…";
    }

    /** Retokenizes an already-parsed book from its stored page text. */
    static void retokenizeBook(BookInfo book) {
        if (book == null || book.pages == null) return;
        Tokenizer.RubyHints hints = Tokenizer.RubyHints.of(book.ruby);
        for (PageInfo page : book.pages) {
            page.snippets.clear();
            page.vocab = tokenize(page.text, page.snippets, hints);
            if (page.grams == null || page.grams.isEmpty()) {
                page.grams = makeGrams(page.text);
                trimGrams(page.grams);
            }
        }
        rebuildDerived(book);
        book.pageCount = book.pages.size();
        book.vocabCount = book.vocab.size();
        book.difficulty = computeDifficulty(book);
    }

    /**
     * Restores everything that is cheap to derive from stored page text and word
     * counts. Keeping these structures out of the database saves a lot of space.
     */
    static void rebuildDerived(BookInfo book) {
        HashMap<String, Integer> vocabMap = new HashMap<String, Integer>();
        HashMap<String, String> snippets = new HashMap<String, String>();
        HashMap<String, Integer> grams = new HashMap<String, Integer>();
        for (PageInfo page : book.pages) {
            // Storage keeps only snippet keys; the strings are rebuilt from text.
            for (String word : new ArrayList<String>(page.snippets.keySet())) {
                page.snippets.put(word, makeSnippet(page.text, word, page.text.indexOf(word)));
            }
            page.vocabList = toVocabList(page.vocab, page.snippets);
            if (!page.vocabList.isEmpty()) {
                page.firstSnippetWord = page.vocabList.get(0).word;
                page.firstSnippet = page.vocabList.get(0).snippet;
            } else {
                page.firstSnippetWord = "";
                page.firstSnippet = "";
            }
            for (Map.Entry<String, Integer> e : page.vocab.entrySet()) {
                Integer old = vocabMap.get(e.getKey());
                vocabMap.put(e.getKey(), old == null ? e.getValue() : old + e.getValue());
            }
            for (Map.Entry<String, String> e : page.snippets.entrySet()) {
                if (!snippets.containsKey(e.getKey())) snippets.put(e.getKey(), e.getValue());
            }
            for (Map.Entry<String, Integer> e : page.grams.entrySet()) {
                Integer old = grams.get(e.getKey());
                grams.put(e.getKey(), old == null ? e.getValue() : old + e.getValue());
            }
        }
        book.vocabMap = vocabMap;
        book.snippets = snippets;
        book.grams = grams;
        trimGrams(book.grams);
        book.vocab = toVocabList(book.vocabMap, book.snippets);
    }

    private static ArrayList<PageInfo> splitPages(String text, Map<String, String> ruby) {
        Tokenizer.RubyHints hints = Tokenizer.RubyHints.of(ruby);
        ArrayList<PageInfo> pages = new ArrayList<PageInfo>();
        ArrayList<String> segments = new ArrayList<String>();
        String[] paras = text.split("\\n+");
        for (String para : paras) {
            String p = para.trim();
            if (p.isEmpty()) continue;
            while (p.length() > PAGE_CHARS) {
                segments.add(p.substring(0, PAGE_CHARS));
                p = p.substring(PAGE_CHARS);
            }
            segments.add(p);
        }
        StringBuilder cur = new StringBuilder();
        for (String seg : segments) {
            if (cur.length() > 0 && cur.length() + seg.length() + 1 > PAGE_CHARS) {
                pages.add(makePage(pages.size() + 1, cur.toString(), hints));
                cur.setLength(0);
                if (pages.size() >= MAX_PAGES) break;
            }
            if (cur.length() > 0) cur.append('\n');
            cur.append(seg);
        }
        if (cur.length() > 0 && pages.size() < MAX_PAGES) {
            pages.add(makePage(pages.size() + 1, cur.toString(), hints));
        }
        return pages;
    }

    private static PageInfo makePage(int number, String text, Tokenizer.RubyHints hints) {
        PageInfo page = new PageInfo();
        page.number = number;
        page.text = text;
        page.vocab = tokenize(text, page.snippets, hints);
        page.grams = makeGrams(text);
        page.vocabList = toVocabList(page.vocab, page.snippets);
        if (!page.vocabList.isEmpty()) {
            page.firstSnippetWord = page.vocabList.get(0).word;
            page.firstSnippet = page.vocabList.get(0).snippet;
        } else {
            page.firstSnippetWord = "";
            page.firstSnippet = "";
        }
        return page;
    }

    // ----------------------------------------------------------------- model

    public static class BookInfo implements Serializable {
        private static final long serialVersionUID = 2L;
        public String title = "";
        public String author = "";
        public String fileName = "";
        public int index;
        public long addedAt;
        public long charCount;
        public double dialoguePercent;
        public double avgSentenceLength;
        // Objective difficulty rating 0.0..5.0, or -1 when unrated.
        public float difficulty = -1f;
        public byte[] cover;
        // Counts are kept in the metadata row so sorting and cards stay cheap.
        public int pageCount;
        public int vocabCount;
        // The body is read from SQLite only when a book is opened.
        public transient boolean loaded;
        public ArrayList<PageInfo> pages = new ArrayList<PageInfo>();
        public ArrayList<VocabEntry> vocab = new ArrayList<VocabEntry>();
        public HashMap<String, Integer> vocabMap = new HashMap<String, Integer>();
        public HashMap<String, String> snippets = new HashMap<String, String>();
        public HashMap<String, Integer> grams = new HashMap<String, Integer>();
        // Ruby base -> reading captured at import (null for books imported before v1.39).
        public HashMap<String, String> ruby;
        // Cached coverage computed against current known-word state.
        public transient Coverage coverage;

        public String summary() {
            int pages = pageCount > 0 ? pageCount : this.pages.size();
            int words = vocabCount > 0 ? vocabCount : vocab.size();
            return Ui.num(pages) + " pages  ·  " + Ui.num(charCount)
                    + " chars  ·  " + Ui.num(words) + " words  ·  "
                    + Math.round(dialoguePercent) + "% dialogue  ·  "
                    + Ui.dec(avgSentenceLength) + " chars/sent";
        }
    }

    /** Small serializable row used for the Library list; no page data. */
    static class BookMeta implements Serializable {
        private static final long serialVersionUID = 1L;
        String title;
        String author;
        String fileName;
        long addedAt;
        long charCount;
        double dialoguePercent;
        double avgSentenceLength;
        float difficulty = -1f;
        byte[] cover;
        int pageCount;
        int vocabCount;

        BookInfo toBook() {
            BookInfo b = new BookInfo();
            b.title = title == null ? "" : title;
            b.author = author == null ? "" : author;
            b.fileName = fileName == null ? "" : fileName;
            b.addedAt = addedAt;
            b.charCount = charCount;
            b.dialoguePercent = dialoguePercent;
            b.avgSentenceLength = avgSentenceLength;
            b.difficulty = difficulty;
            b.cover = cover;
            b.pageCount = pageCount;
            b.vocabCount = vocabCount;
            b.loaded = false;
            return b;
        }
    }

    /** Cached similarity data: compact fingerprints plus each book's shortlist. */
    static class BookProfile implements Serializable {
        private static final long serialVersionUID = 1L;
        HashMap<String, Integer> simVocab = new HashMap<String, Integer>();
        HashMap<String, Integer> grams = new HashMap<String, Integer>();
        ArrayList<SimilarInfo> similar = new ArrayList<SimilarInfo>();
    }

    public static class PageInfo implements Serializable {
        private static final long serialVersionUID = 1L;
        public int number;
        public String text = "";
        public HashMap<String, Integer> vocab = new java.util.LinkedHashMap<String, Integer>();
        public ArrayList<VocabEntry> vocabList = new ArrayList<VocabEntry>();
        public HashMap<String, String> snippets = new HashMap<String, String>();
        public HashMap<String, Integer> grams = new HashMap<String, Integer>();
        public String firstSnippetWord = "";
        public String firstSnippet = "";

        public String preview() {
            String s = text.replace('\n', ' ').trim();
            return s.length() > 80 ? s.substring(0, 80) + "…" : s;
        }
    }

    public static class VocabEntry implements Serializable {
        private static final long serialVersionUID = 1L;
        public String word;
        public int count;
        public String snippet;

        public VocabEntry(String word, int count, String snippet) {
            this.word = word;
            this.count = count;
            this.snippet = snippet == null ? "" : snippet;
        }
    }

    public static final class Coverage implements Serializable {
        private static final long serialVersionUID = 1L;
        public int matureOcc;
        public int youngOcc;
        public int totalOcc;
        public int occTotal;
        public int matureUni;
        public int youngUni;
        public int totalUni;
        public int uniTotal;
        public int readableSent;
        public int i1Sent;
        public int sentTotal;

        public double matureOccPct() { return pct(matureOcc, occTotal); }
        public double youngOccPct() { return pct(youngOcc, occTotal); }
        public double totalOccPct() { return pct(totalOcc, occTotal); }
        public double matureUniPct() { return pct(matureUni, uniTotal); }
        public double youngUniPct() { return pct(youngUni, uniTotal); }
        public double totalUniPct() { return pct(totalUni, uniTotal); }
        public double readablePct() { return pct(readableSent, sentTotal); }
        public double i1Pct() { return pct(i1Sent, sentTotal); }
        private static double pct(int n, int d) { return d <= 0 ? 0.0 : (n * 100.0) / d; }
        public boolean hasData() { return occTotal > 0 || uniTotal > 0 || sentTotal > 0; }
    }

    public static class SimilarInfo implements Serializable, Comparable<SimilarInfo> {
        private static final long serialVersionUID = 1L;
        public int bookIndex;
        public double score;
        public List<String> shared;

        public SimilarInfo(int bookIndex, double score, List<String> shared) {
            this.bookIndex = bookIndex;
            this.score = score;
            this.shared = shared;
        }

        @Override public int compareTo(SimilarInfo other) {
            int c = Double.compare(other.score, this.score);
            return c != 0 ? c : Integer.compare(this.bookIndex, other.bookIndex);
        }

        public int percentValue() {
            return (int) Math.round(score * 100);
        }

        public String percent() {
            return percentValue() + "%";
        }

        public String sharedText() {
            if (shared == null || shared.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < shared.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(shared.get(i));
            }
            return "Shared: " + sb.toString();
        }
    }
}
