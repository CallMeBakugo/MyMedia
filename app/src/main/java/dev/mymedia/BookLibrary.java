package dev.mymedia;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.*;
import java.util.*;
import java.net.HttpURLConnection;
import org.json.*;

final class BookLibrary {
    final Library lib;
    final SQLiteDatabase db;
    final ShelfApi api;
    BookLibrary(Library lib) {
        this.lib = lib;
        db = lib.getWritableDatabase();
        api = new ShelfApi(lib);
    }
    static void schema(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE books(id TEXT PRIMARY KEY,scope TEXT,title TEXT,author TEXT,length "
            + "INTEGER,visible INTEGER,parts TEXT DEFAULT '[]',chapters TEXT DEFAULT '[]')");
        db.execSQL("CREATE INDEX books_scope ON books(scope,title)");
        db.execSQL("CREATE TABLE book_progress(id TEXT PRIMARY KEY,pos INTEGER,finished INTEGER,stamp "
            + "INTEGER,dirty INTEGER)");
        db.execSQL("CREATE TABLE book_files(id TEXT PRIMARY KEY,book TEXT,uri TEXT,ready INTEGER)");
        db.execSQL("CREATE TABLE book_jobs(id TEXT PRIMARY KEY,tree TEXT,error TEXT DEFAULT '')");
    }
    record Book(
        String id, String title, String author, long duration, long position, boolean finished, String parts) {}
    private static final String SELECT =
        "SELECT b.id,title,author,length,COALESCE(pos,0),COALESCE(finished,0),parts "
        + "FROM books b LEFT JOIN book_progress p ON b.id=p.id ";
    private Book row(Cursor c) {
        return new Book(c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getLong(4),
            c.getInt(5) != 0, c.getString(6));
    }
    Book book(String id) {
        try (Cursor c = db.rawQuery(SELECT + "WHERE b.id=? AND scope=?", new String[] {id, api.scope})) {
            return c.moveToFirst() ? row(c) : null;
        }
    }
    List<Book> list() {
        List<Book> result = new ArrayList<>();
        try (Cursor c = db.rawQuery(SELECT
                     + ("WHERE scope=? AND (visible=1 OR EXISTS(SELECT 1 FROM book_files f WHERE f.book=b.id)) "
                         + "ORDER BY title COLLATE NOCASE"),
                 new String[] {api.scope})) {
            while (c.moveToNext()) result.add(row(c));
        }
        return result;
    }
    void catalog() throws Exception {
        JSONArray libs = api.get("/api/libraries").getJSONArray("libraries");
        List<Book> catalog = new ArrayList<>();
        for (int i = 0; i < libs.length(); i++) {
            JSONObject shelf = libs.getJSONObject(i);
            if (!"book".equals(shelf.optString("mediaType")))
                continue;
            String path =
                "/api/libraries/" + Uri.encode(shelf.getString("id")) + "/items?minified=1&limit=100&page=";
            int received = 0;
            for (int page = 0;; page++) {
                JSONObject response = api.get(path + page);
                JSONArray rows = response.getJSONArray("results");
                for (int j = 0; j < rows.length(); j++) {
                    JSONObject item = rows.getJSONObject(j), media = item.getJSONObject("media"),
                               meta = media.getJSONObject("metadata");
                    if (media.optInt("numTracks", media.optInt("numAudioFiles", 0)) <= 0)
                        continue;
                    catalog.add(new Book(ShelfApi.key(api.scope, item.getString("id")), meta.getString("title"),
                        meta.optString("authorName", ""), ms(media, "duration"), 0, false, "[]"));
                }
                received += rows.length();
                if (rows.length() == 0 || received >= response.getInt("total"))
                    break;
            }
        }
        db.beginTransaction();
        try {
            api.active();
            db.execSQL("UPDATE books SET visible=0 WHERE scope=?", new Object[] {api.scope});
            for (Book b : catalog)
                db.execSQL("INSERT INTO books(id,scope,title,author,length,visible) VALUES(?,?,?,?,?,1) "
                        + "ON CONFLICT(id) DO UPDATE SET "
                        + "title=excluded.title,author=excluded.author,length=excluded.length,visible=1",
                    new Object[] {b.id, api.scope, b.title, b.author, b.duration});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        JSONObject me = api.get("/api/me");
        JSONArray progress = me.optJSONArray("mediaProgress");
        if (progress != null)
            for (int i = 0; i < progress.length(); i++) {
                JSONObject p = progress.getJSONObject(i);
                if (p.isNull("episodeId") && p.has("libraryItemId"))
                    receive(ShelfApi.key(api.scope, p.getString("libraryItemId")), p);
            }
    }
    static long ms(JSONObject o, String key) {
        return Math.max(0, Math.round(o.optDouble(key, 0) * 1000));
    }
    List<Track> tracks(Book b) throws JSONException {
        List<Track> parts = new ArrayList<>();
        JSONArray rows = new JSONArray(b.parts);
        for (int i = 0; i < rows.length(); i++) parts.add(Track.from(rows.getJSONObject(i)));
        return parts;
    }
    Book expand(String id) throws Exception {
        Book b = book(id);
        if (b == null)
            throw new IOException("Book unavailable.");
        JSONArray parts = new JSONArray();
        JSONObject media = api.get("/api/items/" + remote(id) + "?expanded=1").getJSONObject("media");
        JSONArray tracks = media.getJSONArray("tracks");
        for (int i = 0; i < tracks.length(); i++) {
            JSONObject entry = tracks.getJSONObject(i);
            List<String> path = Uri.parse(entry.getString("contentUrl")).getPathSegments();
            if (path.size() < 4 || !path.get(path.size() - 2).equals("file")
                || !path.get(path.size() - 3).equals(Uri.decode(remote(id))))
                throw new IOException("Unsupported audiobook track.");
            String file = path.get(path.size() - 1);
            JSONObject meta = entry.optJSONObject("metadata");
            Track t = new Track();
            t.id = id + ":" + Uri.encode(file);
            t.albumId = id;
            t.number = i + 1;
            t.album = b.title;
            t.artist = b.author;
            t.title = entry.optString("title", "Part " + (i + 1));
            t.duration = ms(entry, "duration");
            t.bytes = meta == null ? 0 : meta.optLong("size");
            t.ext = meta == null ? "" : meta.optString("ext").replace(".", "");
            t.uri = new Uri.Builder().scheme("mymedia").authority("book").appendPath(t.id).build().toString();
            parts.put(t.json());
        }
        if (parts.length() == 0)
            throw new IOException("This book has no playable audio.");
        db.execSQL("UPDATE books SET parts=?,length=?,chapters=? WHERE id=?",
            new Object[] {parts.toString(), ms(media, "duration"),
                media.optJSONArray("chapters") == null ? "[]" : media.getJSONArray("chapters").toString(), id});
        return book(id);
    }
    static String remote(String id) {
        return id.substring(id.lastIndexOf(':') + 1);
    }
    String copy(String part) {
        return lib.value("SELECT uri FROM book_files WHERE id=? AND ready=1", part);
    }
    boolean ready(Book b) {
        try {
            List<Track> tracks = tracks(b);
            if (tracks.isEmpty())
                return false;
            for (Track t : tracks)
                if (!lib.readable(copy(t.id)))
                    return false;
            return true;
        } catch (JSONException e) {
            return false;
        }
    }
    void record(String id, long pos, boolean finished) {
        if (!id.startsWith("abs:" + api.scope + ":"))
            return;
        db.execSQL("INSERT INTO book_progress VALUES(?,?,?,?,1) ON CONFLICT(id) DO UPDATE SET "
                + "pos=excluded.pos,finished=excluded.finished,stamp=MAX(stamp+1,excluded.stamp),dirty=1",
            new Object[] {id, pos, finished ? 1 : 0, System.currentTimeMillis()});
        BookJobs.schedule(lib);
    }
    private void receive(String id, JSONObject p) {
        long stamp = p.optLong("lastUpdate");
        if (stamp <= 0)
            return;
        db.execSQL("INSERT INTO book_progress(id,pos,finished,stamp,dirty) SELECT ?,?,?,?,0 WHERE "
                + "EXISTS(SELECT 1 FROM books WHERE id=?) "
                + "ON CONFLICT(id) DO UPDATE SET "
                + "pos=excluded.pos,finished=excluded.finished,stamp=excluded.stamp,dirty=0 WHERE "
                + "excluded.stamp>stamp",
            new Object[] {id, ms(p, "currentTime"), p.optBoolean("isFinished") ? 1 : 0, stamp, id});
    }
    void syncOne(String id) throws Exception {
        if (!id.startsWith("abs:" + api.scope + ":"))
            return;
        synchronized (BookLibrary.class) {
            String path = "/api/me/progress/" + remote(id);
            boolean wasFinished = false;
            HttpURLConnection c = api.request(path, "GET", null, null);
            try {
                if (c.getResponseCode() != 404) {
                    ShelfApi.check(c);
                    try (InputStream in = c.getInputStream()) {
                        JSONObject remote = new JSONObject(
                            new String(Podcasts.read(in, 1 << 20), java.nio.charset.StandardCharsets.UTF_8));
                        wasFinished = remote.optBoolean("isFinished");
                        receive(id, remote);
                    }
                }
            } finally {
                c.disconnect();
            }
            try (Cursor row = db.rawQuery("SELECT pos,finished,stamp,length FROM book_progress p JOIN books b "
                         + "ON p.id=b.id WHERE p.id=? AND dirty=1",
                     new String[] {id})) {
                if (!row.moveToFirst())
                    return;
                long pos = row.getLong(0), length = row.getLong(3), stamp = row.getLong(2);
                boolean done = row.getInt(1) != 0;
                JSONObject body = new JSONObject()
                                      .put("currentTime", pos / 1000d)
                                      .put("duration", length / 1000d)
                                      .put("progress",
                                          done              ? 1
                                              : length == 0 ? 0
                                                            : Math.min(1, (double) pos / length))
                                      .put("isFinished", done);
                // Audiobookshelf resets currentTime when changing a finished book to unfinished.
                if (wasFinished && !done && pos > 0)
                    patchProgress(path, new JSONObject().put("isFinished", false));
                patchProgress(path, body);
                // A seek or pause during the upload is still a newer local edit.
                db.execSQL("UPDATE book_progress SET dirty=CASE WHEN stamp=? THEN 0 ELSE 1 END,"
                        + "stamp=CASE WHEN stamp=? THEN stamp ELSE MAX(stamp,?) END WHERE id=? AND dirty=1",
                    new Object[] {stamp, stamp, System.currentTimeMillis() + 1, id});
            }
        }
    }
    private void patchProgress(String path, JSONObject body) throws IOException {
        HttpURLConnection c = api.request(path, "PATCH", body, null);
        try {
            ShelfApi.check(c);
        } finally {
            c.disconnect();
        }
    }
}
