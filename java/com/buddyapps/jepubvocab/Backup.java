package com.buddyapps.jepubvocab;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

final class Backup {

    static final String MIME = "application/zip";
    private static final String DB_NAME = "mokuroku.db";
    private static final String PREFS_NAME = "mokuroku";

    private Backup() { }

    static String defaultName() {
        return "mokuroku-backup-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                .format(new Date()) + ".zip";
    }

    static void exportTo(Context c, OutputStream raw) throws Exception {
        Library.closeDb();
        File db = c.getDatabasePath(DB_NAME);
        ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(raw));
        try {
            JSONObject manifest = new JSONObject();
            manifest.put("format", "mokuroku-backup");
            manifest.put("version", 1);
            manifest.put("exportedAt", System.currentTimeMillis());
            try {
                manifest.put("appVersionCode", c.getPackageManager()
                        .getPackageInfo(c.getPackageName(), 0).versionCode);
            } catch (Throwable ignored) { }
            putEntry(zip, "manifest.json", manifest.toString(2).getBytes("UTF-8"));

            if (db.isFile()) putFile(zip, DB_NAME, db);
            putFileIfExists(zip, DB_NAME + "-wal", new File(db.getPath() + "-wal"));
            putFileIfExists(zip, DB_NAME + "-shm", new File(db.getPath() + "-shm"));

            JSONObject prefs = new JSONObject();
            SharedPreferences sp = c.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
                JSONObject item = new JSONObject();
                Object v = e.getValue();
                if (v instanceof Boolean) {
                    item.put("type", "bool"); item.put("value", ((Boolean) v).booleanValue());
                } else if (v instanceof Integer) {
                    item.put("type", "int"); item.put("value", ((Integer) v).intValue());
                } else if (v instanceof Long) {
                    item.put("type", "long"); item.put("value", ((Long) v).longValue());
                } else if (v instanceof Float) {
                    item.put("type", "float"); item.put("value", ((Float) v).doubleValue());
                } else if (v instanceof String) {
                    item.put("type", "string"); item.put("value", (String) v);
                } else {
                    continue;
                }
                prefs.put(e.getKey(), item);
            }
            putEntry(zip, "prefs.json", prefs.toString(2).getBytes("UTF-8"));
        } finally {
            zip.close();
        }
    }

    static void importFrom(Context c, InputStream raw) throws Exception {
        Library.closeDb();
        File db = c.getDatabasePath(DB_NAME);
        File parent = db.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();

        File tmpDb = new File(parent, DB_NAME + ".import");
        File tmpWal = new File(parent, DB_NAME + "-wal.import");
        File tmpShm = new File(parent, DB_NAME + "-shm.import");
        deleteQuiet(tmpDb); deleteQuiet(tmpWal); deleteQuiet(tmpShm);

        JSONObject prefs = null;
        boolean sawDb = false;
        ZipInputStream zip = new ZipInputStream(new BufferedInputStream(raw));
        try {
            ZipEntry e;
            byte[] buf = new byte[8192];
            while ((e = zip.getNextEntry()) != null) {
                String name = e.getName();
                if (name == null || name.contains("..")) continue;
                if (DB_NAME.equals(name)) {
                    copyToFile(zip, tmpDb, buf);
                    sawDb = true;
                } else if ((DB_NAME + "-wal").equals(name)) {
                    copyToFile(zip, tmpWal, buf);
                } else if ((DB_NAME + "-shm").equals(name)) {
                    copyToFile(zip, tmpShm, buf);
                } else if ("prefs.json".equals(name)) {
                    prefs = new JSONObject(readAll(zip, buf));
                }
                zip.closeEntry();
            }
        } finally {
            zip.close();
        }
        if (!sawDb) {
            deleteQuiet(tmpDb); deleteQuiet(tmpWal); deleteQuiet(tmpShm);
            throw new IllegalArgumentException("Backup has no " + DB_NAME);
        }

        // Replace DB files atomically-ish: delete old sidecars, then rename.
        File oldWal = new File(db.getPath() + "-wal");
        File oldShm = new File(db.getPath() + "-shm");
        deleteQuiet(db); deleteQuiet(oldWal); deleteQuiet(oldShm);
        renameOrThrow(tmpDb, db);
        if (tmpWal.isFile()) renameOrThrow(tmpWal, oldWal); else deleteQuiet(oldWal);
        if (tmpShm.isFile()) renameOrThrow(tmpShm, oldShm); else deleteQuiet(oldShm);

        if (prefs != null) {
            SharedPreferences sp = c.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = sp.edit();
            ed.clear();
            JSONArray keys = prefs.names();
            if (keys != null) {
                for (int i = 0; i < keys.length(); i++) {
                    String key = keys.getString(i);
                    JSONObject item = prefs.optJSONObject(key);
                    if (item == null) continue;
                    String type = item.optString("type", "");
                    if ("bool".equals(type)) ed.putBoolean(key, item.optBoolean("value"));
                    else if ("int".equals(type)) ed.putInt(key, item.optInt("value"));
                    else if ("long".equals(type)) ed.putLong(key, item.optLong("value"));
                    else if ("float".equals(type)) ed.putFloat(key, (float) item.optDouble("value"));
                    else if ("string".equals(type)) ed.putString(key, item.optString("value", ""));
                }
            }
            ed.commit();
        }
    }

    private static void putFileIfExists(ZipOutputStream zip, String name, File f) throws Exception {
        if (f.isFile()) putFile(zip, name, f);
    }

    private static void putFile(ZipOutputStream zip, String name, File f) throws Exception {
        ZipEntry e = new ZipEntry(name);
        e.setTime(f.lastModified());
        zip.putNextEntry(e);
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) zip.write(buf, 0, n);
        } finally {
            in.close();
        }
        zip.closeEntry();
    }

    private static void putEntry(ZipOutputStream zip, String name, byte[] data) throws Exception {
        ZipEntry e = new ZipEntry(name);
        zip.putNextEntry(e);
        zip.write(data);
        zip.closeEntry();
    }

    private static void copyToFile(InputStream in, File out, byte[] buf) throws Exception {
        FileOutputStream fos = new FileOutputStream(out);
        try {
            int n;
            while ((n = in.read(buf)) >= 0) fos.write(buf, 0, n);
        } finally {
            fos.close();
        }
    }

    private static String readAll(InputStream in, byte[] buf) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        int n;
        while ((n = in.read(buf)) >= 0) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static void renameOrThrow(File src, File dst) throws Exception {
        if (!src.renameTo(dst)) throw new java.io.IOException("Rename failed: " + src + " -> " + dst);
    }

    private static void deleteQuiet(File f) {
        if (f != null && f.exists()) f.delete();
    }
}
