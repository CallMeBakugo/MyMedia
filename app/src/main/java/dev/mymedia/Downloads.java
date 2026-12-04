package dev.mymedia;

import android.app.job.*;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;
import java.io.*;
import java.net.HttpURLConnection;
import java.util.*;
import java.util.concurrent.*;

public final class Downloads extends JobService {
    private static final int JOB = 2401;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static boolean active;
    private volatile int generation;
    static void queue(Library lib, List<Track> tracks, String tree) {
        queue(lib, tracks, tree, Collections.emptyMap());
    }
    static void queue(
        Library lib, List<Track> tracks, String tree, Map<String, org.json.JSONArray> captions) {
        SQLiteDatabase db = lib.getWritableDatabase();
        db.beginTransaction();
        try {
            for (Track t : tracks)
                if (t.remote() && (!lib.readable(lib.saved(t.id)) || !VideoCaptions.complete(lib, t.id))) {
                    String selected = captions.getOrDefault(t.id, new org.json.JSONArray()).toString();
                    db.execSQL("INSERT OR IGNORE INTO jobs(id,tree,captions) VALUES(?,?,?)",
                        new Object[] {t.id, tree, selected});
                    db.execSQL("UPDATE jobs SET tree=?,captions=?,error='' WHERE id=? AND error<>''",
                        new Object[] {tree, selected, t.id});
                }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        schedule(lib);
        lib.changed();
    }
    static synchronized void schedule(Library lib) {
        if (active || lib.offline() || lib.scope().isEmpty())
            return;
        if (lib.value("SELECT jobs.id FROM jobs JOIN tracks USING(id) WHERE scope=? AND error='' LIMIT 1",
                   lib.scope())
                .isEmpty())
            return;
        JobScheduler js = lib.context.getSystemService(JobScheduler.class);
        if (js.getPendingJob(JOB) == null)
            js.schedule(new JobInfo.Builder(JOB, new ComponentName(lib.context, Downloads.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .setOverrideDeadline(1000)
                    .build());
    }
    static void suspend(Library lib) {
        lib.context.getSystemService(JobScheduler.class).cancel(JOB);
    }
    @Override
    public boolean onStartJob(JobParameters params) {
        Library lib = Library.get(this);
        int run = ++generation;
        synchronized (Downloads.class) {
            active = true;
        }
        worker.execute(() -> {
            boolean retry = false;
            while (run == generation && !lib.offline()) {
                String id = lib.value("SELECT jobs.id FROM jobs JOIN tracks USING(id) WHERE scope=? AND "
                        + "error='' ORDER BY jobs.rowid LIMIT 1",
                    lib.scope());
                if (id.isEmpty())
                    break;
                try {
                    copy(lib, id, run);
                } catch (Exception e) {
                    if (run != generation || lib.offline())
                        break;
                    boolean network = e instanceof java.net.SocketException
                        || e instanceof java.net.SocketTimeoutException
                        || e instanceof java.net.UnknownHostException
                        || (e instanceof Jellyfin.HttpError && ((Jellyfin.HttpError) e).code >= 500);
                    if (network) {
                        retry = true;
                        break;
                    }
                    lib.getWritableDatabase().execSQL(
                        "UPDATE jobs SET error=? WHERE id=?", new Object[] {message(e), id});
                }
                lib.changed();
            }
            boolean again = retry;
            getMainExecutor().execute(() -> {
                if (run != generation)
                    return;
                synchronized (Downloads.class) {
                    active = false;
                }
                jobFinished(params, again);
                lib.changed();
                if (!again)
                    new android.os.Handler(getMainLooper()).postDelayed(() -> schedule(lib), 300);
            });
        });
        return true;
    }
    @Override
    public boolean onStopJob(JobParameters p) {
        generation++;
        synchronized (Downloads.class) {
            active = false;
        }
        return !Library.get(this).offline();
    }
    static String message(Exception e) {
        return e.getLocalizedMessage() == null ? "Transfer failed. Try again." : e.getLocalizedMessage();
    }
    private void guard(Library lib, int run, String scope, Track item) throws IOException {
        if (run != generation || lib.offline() || !scope.equals(lib.scope()))
            throw new InterruptedIOException("Transfer paused");
        if (item.video && !lib.videoLibraries().contains(item.libraryId))
            throw new IOException("Enable this video library to resume downloading.");
    }
    private void copy(Library lib, String id, int run) throws Exception {
        Track t = lib.track(id);
        Jellyfin api = new Jellyfin(lib);
        if (!id.startsWith("jf:" + api.scope + ":"))
            throw new IOException("Account changed");
        org.json.JSONArray caps =
            new org.json.JSONArray(lib.value("SELECT captions FROM jobs WHERE id=?", id));
        guard(lib, run, api.scope, t);
        if (t.video) {
            VideoCaptions.fetch(api, t, caps);
            // Repair missing sidecars without writing another multi-gigabyte video.
            if (lib.readable(lib.saved(id))) {
                SQLiteDatabase db = lib.getWritableDatabase();
                db.beginTransaction();
                try {
                    db.execSQL("UPDATE copies SET captions=? WHERE id=?", new Object[] {caps.toString(), id});
                    db.delete("jobs", "id=?", new String[] {id});
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
                return;
            }
        }
        File dir = new File(getFilesDir(), "transfers");
        dir.mkdirs();
        String key = UUID.nameUUIDFromBytes(id.getBytes("UTF-8")).toString();
        File file = new File(dir, key + ".part");
        String validator = lib.prefs.getString("etag:" + id, "");
        long offset = validator.isEmpty() ? 0 : file.length();
        HttpURLConnection c = api.connection("/Items/" + Uri.encode(t.serverId()) + "/Download");
        try {
            if (offset > 0) {
                c.setRequestProperty("Range", "bytes=" + offset + "-");
                c.setRequestProperty("If-Range", validator);
            }
            if (c.getResponseCode() == 416 && offset > 0) {
                file.delete();
                lib.prefs.edit().remove("etag:" + id).commit();
                throw new java.net.SocketException("Restarting transfer");
            }
            Jellyfin.check(c);
            boolean append = c.getResponseCode() == 206 && offset > 0;
            if (append
                && !String.valueOf(c.getHeaderField("Content-Range")).startsWith("bytes " + offset + "-"))
                throw new IOException("Server returned an unexpected file range.");
            String etag = c.getHeaderField("ETag");
            if (etag == null || etag.startsWith("W/"))
                etag = c.getHeaderField("Last-Modified");

            long length = c.getContentLengthLong(), count = 0;
            try (InputStream in = c.getInputStream();
                FileOutputStream out = new FileOutputStream(file, append)) {
                lib.prefs.edit().putString("etag:" + id, etag == null ? "" : etag).commit();
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) != -1) {
                    guard(lib, run, api.scope, t);
                    out.write(b, 0, n);
                    count += n;
                }
                out.getFD().sync();
            }
            if ((length >= 0 && count != length) || file.length() == 0
                || (t.video && t.bytes > 0 && file.length() != t.bytes))
                throw new EOFException("Incomplete download. Tap to retry.");
        } finally {
            c.disconnect();
        }
        guard(lib, run, api.scope, t);
        ContentResolver resolver = getContentResolver();
        String stale = lib.value("SELECT partial FROM jobs WHERE id=?", id);
        if (!stale.isEmpty())
            try {
                DocumentsContract.deleteDocument(resolver, Uri.parse(stale));
            } catch (FileNotFoundException ignored) {
            }
        Uri tree = Uri.parse(lib.value("SELECT tree FROM jobs WHERE id=?", id));
        Uri parent =
            DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        String ext = t.ext.toLowerCase(Locale.ROOT);
        if (!ext.matches("[a-z0-9]{1,8}"))
            ext = "audio";
        String name = (t.video ? (t.series.isEmpty() ? t.title : t.series + " - " + t.episodeName())
                               : t.artist + " - " + t.title)
                          .replaceAll("[\\p{Cntrl}/\\\\:*?\"<>|]", "_");
        if (name.length() > 100)
            name = name.substring(0, 100);
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (mime == null)
            mime = (t.video ? "video/" : "audio/") + ext;
        Uri dest = DocumentsContract.createDocument(resolver, parent, mime, name + "." + ext);
        if (dest == null)
            throw new IOException("Choose a writable download folder.");
        SQLiteDatabase db = lib.getWritableDatabase();
        db.execSQL("UPDATE jobs SET partial=? WHERE id=?", new Object[] {dest.toString(), id});
        try {
            try (InputStream in = new FileInputStream(file);
                OutputStream out = resolver.openOutputStream(dest, "w")) {
                if (out == null)
                    throw new IOException("Cannot write to this folder.");
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) != -1) {
                    guard(lib, run, api.scope, t);
                    out.write(b, 0, n);
                }
            }
            guard(lib, run, api.scope, t);
            db.beginTransaction();
            try {
                db.execSQL("INSERT OR REPLACE INTO copies(id,uri,captions) VALUES(?,?,?)",
                    new Object[] {id, dest.toString(), caps.toString()});
                db.delete("jobs", "id=?", new String[] {id});
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Exception e) {
            try {
                DocumentsContract.deleteDocument(resolver, dest);
                db.execSQL("UPDATE jobs SET partial='' WHERE id=?", new Object[] {id});
            } catch (Exception ignored) {
            }
            throw e;
        }
        file.delete();
        lib.prefs.edit().remove("etag:" + id).apply();
    }
}
