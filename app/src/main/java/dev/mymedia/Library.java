package dev.mymedia;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import java.util.*;
import org.json.*;

final class Library extends SQLiteOpenHelper {
    private static Library instance;
    final Context context;
    final SharedPreferences prefs;
    static synchronized Library get(Context c) {
        if (instance == null)
            instance = new Library(c.getApplicationContext());
        return instance;
    }
    private Library(Context c) {
        super(c, "library.db", null, 1);
        context = c;
        prefs = c.getSharedPreferences("library", 0);
    }
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE tracks(id TEXT PRIMARY KEY, scope TEXT NOT NULL, data TEXT NOT NULL)");
        db.execSQL("CREATE INDEX track_scope ON tracks(scope)");
        db.execSQL("CREATE TABLE copies(id TEXT PRIMARY KEY, uri TEXT NOT NULL)");
        db.execSQL("CREATE TABLE jobs(id TEXT PRIMARY KEY, tree TEXT NOT NULL, partial TEXT DEFAULT '', "
            + "error TEXT DEFAULT '')");
    }
    public void onUpgrade(SQLiteDatabase db, int old, int next) {}
    String scope() {
        return prefs.getString("scope", "");
    }
    boolean offline() {
        return prefs.getBoolean("offline", false);
    }
    synchronized void replace(String scope, List<Track> tracks) throws JSONException {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("tracks",
                "scope=? AND id NOT IN (SELECT id FROM copies) AND id NOT IN (SELECT id FROM jobs)",
                new String[] {scope});
            for (Track t : tracks)
                db.execSQL("INSERT OR REPLACE INTO tracks VALUES(?,?,?)",
                    new Object[] {t.id, scope, t.json().toString()});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
    List<Track> remoteTracks() {
        List<Track> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                 "SELECT data FROM tracks WHERE scope=?", new String[] {scope()})) {
            while (c.moveToNext()) try {
                    list.add(Track.from(new JSONObject(c.getString(0))));
                } catch (JSONException ignored) {
                }
        }
        return list;
    }
    String value(String sql, String id) {
        try (Cursor c = getReadableDatabase().rawQuery(sql, new String[] {id})) {
            return c.moveToFirst() ? c.getString(0) : "";
        }
    }
    Track track(String id) throws JSONException {
        return Track.from(new JSONObject(value("SELECT data FROM tracks WHERE id=?", id)));
    }
    String saved(String id) {
        return value("SELECT uri FROM copies WHERE id=?", id);
    }
    boolean readable(String uri) {
        if (uri.isEmpty())
            return false;
        try (ParcelFileDescriptor fd = context.getContentResolver().openFileDescriptor(Uri.parse(uri), "r")) {
            return fd != null;
        } catch (Exception e) {
            return false;
        }
    }
    Map<String, String> available() {
        Map<String, String> map = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                 "SELECT id,uri FROM copies JOIN tracks USING(id) WHERE scope=?", new String[] {scope()})) {
            while (c.moveToNext())
                if (readable(c.getString(1)))
                    map.put(c.getString(0), c.getString(1));
        }
        return map;
    }
    Map<String, String> jobStates() {
        Map<String, String> states = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                 "SELECT id,error FROM jobs JOIN tracks USING(id) WHERE scope=?", new String[] {scope()})) {
            while (c.moveToNext()) states.put(c.getString(0), c.getString(1));
        }
        return states;
    }
    List<Track> device(boolean video, Collection<String> copies) {
        Set<String> paths = new HashSet<>(), mediaIds = new HashSet<>();
        for (String copy : copies) try {
                Uri doc = Uri.parse(copy);
                if ("com.android.externalstorage.documents".equals(doc.getAuthority()))
                    paths.add(DocumentsContract.getDocumentId(doc).toLowerCase(Locale.ROOT));
                Uri indexed = MediaStore.getMediaUri(context, doc);
                if (indexed != null)
                    mediaIds.add(indexed.toString());
            } catch (RuntimeException ignored) {
            }
        List<Track> result = new ArrayList<>();
        for (String volume : MediaStore.getExternalVolumeNames(context)) {
            Uri base = video ? MediaStore.Video.Media.getContentUri(volume)
                             : MediaStore.Audio.Media.getContentUri(volume);
            String[] cols = video
                ? new String[] {"_id", "title", "_display_name", "relative_path", "duration", "_size"}
                : new String[] {"_id", "title", "_display_name", "relative_path", "duration", "_size",
                      "artist", "album", "album_artist", "track", "album_id"};
            try (Cursor c =
                     context.getContentResolver().query(base, cols, null, null, "title COLLATE NOCASE")) {
                if (c == null)
                    continue;
                while (c.moveToNext()) {
                    Track t = new Track();
                    t.uri = ContentUris.withAppendedId(base, c.getLong(0)).toString();
                    t.id = t.uri;
                    t.video = video;
                    t.title = clean(c.getString(1), c.getString(2));
                    t.folder = clean(c.getString(3), "");
                    String storage = "external_primary".equals(volume) ? "primary" : volume;
                    if (mediaIds.contains(t.uri)
                        || paths.contains(
                            (storage + ":" + t.folder + c.getString(2)).toLowerCase(Locale.ROOT)))
                        continue;
                    t.duration = c.getLong(4);
                    t.bytes = c.getLong(5);
                    if (!video) {
                        t.artist = clean(c.getString(6), "Unknown artist");
                        t.album = clean(c.getString(7), "Unknown album");
                        t.albumArtist = clean(c.getString(8), t.artist);
                        int index = c.getInt(9);
                        t.disc = index / 1000;
                        t.number = index % 1000;
                        t.image = "content://media/" + volume + "/audio/albumart/" + c.getLong(10);
                    }
                    result.add(t);
                }
            } catch (SecurityException ignored) {
            }
        }
        return result;
    }
    static String clean(String s, String fallback) {
        return s == null || s.trim().isEmpty() || s.equals("<unknown>") ? fallback : s;
    }
    void changed() {
        context.sendBroadcast(new Intent("dev.mymedia.CHANGED").setPackage(context.getPackageName()));
    }
}
