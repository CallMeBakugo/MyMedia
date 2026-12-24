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
    Library(Context c) {
        super(c, "library.db", null, 12);
        context = c;
        prefs = c.getSharedPreferences("library", 0);
        Secrets.migrate(prefs, "token");
        Secrets.migrate(c.getSharedPreferences("audiobookshelf", 0), "access", "refresh");
        Secrets.migrate(c.getSharedPreferences("nextcloudPodcasts", 0), "password");
    }
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE tracks(id TEXT PRIMARY KEY, scope TEXT NOT NULL, data TEXT NOT NULL)");
        db.execSQL("CREATE INDEX track_scope ON tracks(scope)");
        db.execSQL("CREATE TABLE copies(id TEXT PRIMARY KEY, uri TEXT NOT NULL)");
        db.execSQL("CREATE TABLE jobs(id TEXT PRIMARY KEY, tree TEXT NOT NULL, partial TEXT DEFAULT '', "
            + "error TEXT DEFAULT '')");
        onUpgrade(db, 1, 12);
    }
    public void onUpgrade(SQLiteDatabase db, int old, int next) {
        if (old < 7)
            BookLibrary.schema(db);
        if (old < 8) {
            db.execSQL("ALTER TABLE book_jobs ADD COLUMN generation TEXT NOT NULL DEFAULT ''");
            db.execSQL("ALTER TABLE book_files ADD COLUMN validator TEXT NOT NULL DEFAULT ''");
        }
        if (old < 3) {
            Podcasts.create(db);
            db.execSQL("CREATE TABLE restore_settings(id INTEGER PRIMARY KEY,settings TEXT,video TEXT)");
        }
        if (old < 4)
            db.execSQL("ALTER TABLE feeds ADD COLUMN subscribed INTEGER NOT NULL DEFAULT 1");
        if (old < 6) {
            db.execSQL("CREATE TABLE phone_cache(uri TEXT PRIMARY KEY,fingerprint TEXT UNIQUE,data TEXT)");
            GPodder.schema(db);
        }
        if (old < 5) {
            db.execSQL("ALTER TABLE episodes ADD COLUMN notes TEXT NOT NULL DEFAULT ''");
            db.execSQL("ALTER TABLE episodes ADD COLUMN website TEXT NOT NULL DEFAULT ''");
        }
        if (old < 2) {
            db.execSQL("ALTER TABLE tracks ADD COLUMN video INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE jobs ADD COLUMN captions TEXT NOT NULL DEFAULT '[]'");
            db.execSQL("ALTER TABLE copies ADD COLUMN captions TEXT NOT NULL DEFAULT '[]'");
            db.execSQL("CREATE TABLE watch(id TEXT PRIMARY KEY, scope TEXT NOT NULL, position INTEGER, "
                       + "played INTEGER, stamp INTEGER, dirty INTEGER)");
        }
        if (old < 9)
            db.execSQL("ALTER TABLE episodes ADD COLUMN bytes INTEGER NOT NULL DEFAULT 0");
        if (old < 10)
            db.execSQL("ALTER TABLE episodes ADD COLUMN downloadRequest TEXT NOT NULL DEFAULT ''");
        if (old < 11 && next >= 11) {
            try (Cursor c = db.rawQuery("SELECT id,login,password FROM feeds WHERE login<>'' OR password<>''", null)) {
                while (c.moveToNext()) {
                    String id = c.getString(0);
                    db.execSQL("UPDATE feeds SET login=?,password=? WHERE id=?", new Object[] {
                        Secrets.seal(id + ":login", c.getString(1)), Secrets.seal(id + ":password", c.getString(2)), id});
                }
            }
        }
        if (old < 12 && next >= 12)
            Podcasts.protectUrls(db);
    }
    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        try (Cursor c = db.rawQuery("PRAGMA secure_delete=ON", null)) { c.moveToFirst(); }
    }
    @Override
    public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        PortableBackup.finishRestore(db, context);
    }
    Set<String> videoLibraries() {
        return prefs.getStringSet("videoLibraries:" + scope(), Collections.emptySet());
    }
    void applyWatch(Track t) {
        if (!t.video)
            return;
        try (Cursor c = getReadableDatabase().rawQuery(
                 "SELECT position,played,stamp,dirty FROM watch WHERE id=?", new String[] {t.id})) {
            if (c.moveToFirst() && (c.getInt(3) != 0 || c.getLong(2) >= t.lastPlayed)) {
                t.resumeMs = c.getLong(0);
                t.watched = c.getInt(1) != 0;
            }
        }
    }
    String scope() {
        return prefs.getString("scope", "");
    }
    boolean offline() {
        return prefs.getBoolean("offline", false);
    }
    synchronized void replace(String scope, List<Track> tracks, boolean video) throws JSONException {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("tracks",
                "scope=? AND video=" + (video ? 1 : 0)
                    + " AND id NOT IN (SELECT id FROM copies) AND id NOT IN (SELECT id FROM jobs)",
                new String[] {scope});
            for (Track t : tracks)
                db.execSQL("INSERT OR REPLACE INTO tracks(id,scope,data,video) VALUES(?,?,?,?)",
                    new Object[] {t.id, scope, t.json().toString(), video ? 1 : 0});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
    List<Track> remoteTracks(boolean downloadedVideosOnly) {
        List<Track> list = new ArrayList<>();
        try (Cursor c =
                 getReadableDatabase().rawQuery("SELECT data,w.position,w.played,w.stamp,w.dirty FROM tracks "
                                                + "t LEFT JOIN watch w ON t.id=w.id WHERE t.scope=?"
                         + (downloadedVideosOnly ? " AND t.video=1 AND t.id IN (SELECT id FROM copies)" : ""),
                     new String[] {scope()})) {
            while (c.moveToNext()) try {
                    Track t = Track.from(new JSONObject(c.getString(0)));
                    if (!c.isNull(3) && (c.getInt(4) != 0 || c.getLong(3) >= t.lastPlayed)) {
                        t.resumeMs = c.getLong(1);
                        t.watched = c.getInt(2) != 0;
                    }
                    list.add(t);
                } catch (JSONException ignored) {
                }
        }
        return list;
    }
    String value(String sql, String... args) {
        try (Cursor c = getReadableDatabase().rawQuery(sql, args)) {
            return c.moveToFirst() ? c.getString(0) : "";
        }
    }
    Track track(String id) throws JSONException {
        Track t = Track.from(new JSONObject(value("SELECT data FROM tracks WHERE id=?", id)));
        applyWatch(t);
        return t;
    }
    String saved(String id) {
        return value("SELECT uri FROM copies WHERE id=?", id);
    }
    boolean readable(String uri) {
        if (uri.isEmpty())
            return false;
        try (ParcelFileDescriptor fd = context.getContentResolver().openFileDescriptor(Uri.parse(uri), "r")) {
            if (fd == null || fd.getStatSize() == 0)
                return false;
            try (java.io.InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(
                     ParcelFileDescriptor.dup(fd.getFileDescriptor()))) {
                return in.read() >= 0;
            }
        } catch (Exception e) {
            return false;
        }
    }
    Map<String, String> available() {
        Map<String, String> map = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                 "SELECT id,uri FROM copies JOIN tracks USING(id) WHERE scope=?", new String[] {scope()})) {
            while (c.moveToNext())
                if (readable(c.getString(1)) && VideoCaptions.complete(this, c.getString(0)))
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
        if (!video) {
            // The folder picker may also grant the music scanner access to audiobook downloads.
            copies = new ArrayList<>(copies);
            try (Cursor c = getReadableDatabase().rawQuery("SELECT uri FROM book_files", null)) {
                while (c.moveToNext()) copies.add(c.getString(0));
            }
        }
        if (prefs.contains(PhoneFolders.key(video)))
            return PhoneFolders.scan(this, video, copies);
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
