package dev.mymedia;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.util.*;
import java.io.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.json.*;

final class PortableBackup {
    static final byte[] MAGIC = {'M', 'y', 'M', 'e', 'd', 'i', 'a', 1};
    private static final Set<String> SEALED = Set.of("url", "login", "password", "guid", "website");
    static final String[] TABLES = {
        "feeds", "episodes", "listening", "imported_time", "watch", "tracks", "books", "book_progress"};
    static final String[] COLUMNS = {"id,url,title,automatic,checked,login,password,subscribed",
        "id,feed,title,url,published,inbox,played,position,notes,website,guid,total", "day,kind,item,title,ms",
        "item,month,title,ms", "id,scope,position,played,stamp,dirty", "id,scope,data,video",
        "id,scope,title,author,length,visible,parts,chapters", "id,pos,finished,stamp,dirty"};
    static Cipher cipher(char[] pass, byte[] salt, byte[] nonce, int mode) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(pass, salt, 210000, 256);
        try {
            byte[] raw =
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(raw, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(MAGIC);
            Arrays.fill(raw, (byte) 0);
            return cipher;
        } finally {
            spec.clearPassword();
        }
    }
    static boolean portable(String key) {
        return Arrays
                   .asList("server", "replayGain", "offline", "introduced", "queue", "current", "position",
                       "pod.queue", "pod.current", "pod.currentId", "pod.position", "pod.downloadsOnly",
                       "spoken")
                   .contains(key)
            || key.startsWith("videoLibraries:") || key.startsWith("audio:jf:");
    }
    static JSONObject prefs(SharedPreferences pref, boolean video) throws Exception {
        JSONObject result = new JSONObject();
        for (Map.Entry<String, ?> e : pref.getAll().entrySet()) {
            if (!video && !portable(e.getKey()))
                continue;
            Object v = e.getValue();
            result.put(e.getKey(), v instanceof Set ? new JSONArray((Set<?>) v) : v);
        }
        return result;
    }
    static final class InvalidPodcastUrl extends IOException {}
    static void write(Library lib, Uri uri, char[] pass) throws Exception {
        // A migrated library can contain URLs that restore rejects. Validate the same
        // snapshot we serialize before opening the destination for truncation.
        File staged = File.createTempFile("backup", ".encrypted", lib.context.getCacheDir());
        try {
            writeEncrypted(lib, staged, pass);
            try (OutputStream out = lib.context.getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new IOException("Backup destination unavailable.");
                java.nio.file.Files.copy(staged.toPath(), out);
            }
        } finally {
            staged.delete();
        }
    }
    private static void writeEncrypted(Library lib, File staged, char[] pass) throws Exception {
        byte[] salt = new byte[16], nonce = new byte[12];
        SecureRandom rand = new SecureRandom();
        rand.nextBytes(salt);
        rand.nextBytes(nonce);
        try (OutputStream out = new FileOutputStream(staged)) {
            out.write(MAGIC);
            out.write(salt);
            out.write(nonce);
            try (JsonWriter w = new JsonWriter(
                     new OutputStreamWriter(new GZIPOutputStream(new CipherOutputStream(
                                                out, cipher(pass, salt, nonce, Cipher.ENCRYPT_MODE))),
                         "UTF-8"))) {
                SQLiteDatabase db = lib.getReadableDatabase();
                db.beginTransactionNonExclusive();
                try {
                    w.beginObject();
                    w.name("settings")
                        .value(prefs(lib.prefs, false).put("mediaStoreVersion", mediaStoreVersion(lib)).toString());
                    w.name("videoPositions")
                        .value(prefs(lib.context.getSharedPreferences("VideoActivity", 0), true).toString());
                    for (int t = 0; t < TABLES.length; t++) {
                        w.name(TABLES[t]).beginArray();
                        try (Cursor c = db.rawQuery("SELECT " + COLUMNS[t] + " FROM " + TABLES[t], null)) {
                            while (c.moveToNext()) {
                                w.beginArray();
                                for (int i = 0; i < c.getColumnCount(); i++) {
                                    if (c.isNull(i))
                                        w.nullValue();
                                    else if (c.getType(i) == Cursor.FIELD_TYPE_INTEGER)
                                        w.value(c.getLong(i));
                                    else if ((t == 0 || t == 1) && SEALED.contains(c.getColumnName(i))) {
                                        String column = c.getColumnName(i);
                                        String value = Secrets.open(c.getString(0) + ":" + column, c.getString(i));
                                        if (column.equals("url") && !Podcasts.validUrl(value))
                                            throw new InvalidPodcastUrl();
                                        w.value(value);
                                    } else
                                        w.value(c.getString(i));
                                }
                                w.endArray();
                            }
                        }
                        w.endArray();
                    }
                    w.endObject();
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            }
        }
    }
    private static String mediaStoreVersion(Library lib) {
        try {
            List<String> versions = new ArrayList<>();
            for (String volume : android.provider.MediaStore.getExternalVolumeNames(lib.context)) {
                String version = android.provider.MediaStore.getVersion(lib.context, volume);
                if (version == null || version.isEmpty()) return "";
                versions.add(volume + ":" + version);
            }
            Collections.sort(versions);
            return versions.isEmpty() ? "" : Podcasts.hash(String.join("\n", versions));
        } catch (RuntimeException unavailable) {
            return "";
        }
    }
    private static String matchKey(Track t) {
        return t.artist + "\n" + t.album + "\n" + t.title + "\n" + t.bytes + "\n" + t.duration;
    }
    // MediaStore row IDs can refer to completely different recordings on another phone.
    static void relinkLocalQueue(Library lib, JSONObject settings) throws Exception {
        if (!settings.has("queue"))
            return;
        Map<String, Track> matches = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (Track t : lib.device(false, Collections.emptyList())) {
            String key = matchKey(t);
            if (matches.put(key, t) != null)
                ambiguous.add(key);
        }
        JSONArray original = new JSONArray(settings.getString("queue")), linked = new JSONArray();
        int oldIndex = settings.optInt("current", 0), newIndex = 0;
        boolean found = false;
        for (int i = 0; i < original.length(); i++) {
            Track t = Track.from(original.getJSONObject(i));
            if (!t.remote()) {
                String key = matchKey(t);
                t = matches.get(key);
                if (t == null || ambiguous.contains(key))
                    continue;
            }
            if (i == oldIndex) {
                newIndex = linked.length();
                found = true;
            }
            linked.put(t.json());
        }
        settings.put("queue", linked.toString()).put("current", newIndex);
        if (!found)
            settings.put("position", 0);
    }
    static void apply(SharedPreferences pref, String json, boolean video) throws Exception {
        SharedPreferences.Editor edit = pref.edit();
        JSONObject data = new JSONObject(json);
        for (Iterator<String> it = data.keys(); it.hasNext();) {
            String key = it.next();
            if (!video && !portable(key))
                continue;
            // A restored hint must never change the host of an existing Jellyfin session.
            if (key.equals("server") && !pref.getString("scope", "").isEmpty())
                continue;
            Object value = data.get(key);
            if (video || key.endsWith("position"))
                edit.putLong(key, data.getLong(key));
            else if (key.endsWith("current") || key.startsWith("audio:"))
                edit.putInt(key, data.getInt(key));
            else if (value instanceof Boolean)
                edit.putBoolean(key, (Boolean) value);
            else if (value instanceof JSONArray a) {
                Set<String> set = new HashSet<>();
                for (int i = 0; i < a.length(); i++)
                    set.add(a.getString(i));
                edit.putStringSet(key, set);
            } else
                edit.putString(key, data.getString(key));
        }
        if (!edit.commit())
            throw new IOException("Could not write settings.");
    }
    static void restore(Library lib, Uri uri, char[] pass) throws Exception {
        File verified = File.createTempFile("restore", ".encrypted", lib.context.getCacheDir());
        byte[] salt = new byte[16], nonce = new byte[12];
        try {
            try (DataInputStream in =
                     new DataInputStream(lib.context.getContentResolver().openInputStream(uri));
                OutputStream out = new FileOutputStream(verified)) {
                byte[] magic = new byte[MAGIC.length];
                in.readFully(magic);
                if (!Arrays.equals(magic, MAGIC))
                    throw new IOException("Unknown backup version.");
                in.readFully(salt);
                in.readFully(nonce);
                Cipher c = cipher(pass, salt, nonce, Cipher.DECRYPT_MODE);
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) {
                    c.update(buf, 0, n);
                    out.write(buf, 0, n);
                }
                c.doFinal();
            }
            SQLiteDatabase db = lib.getWritableDatabase();
            JSONObject settings = null, video = null;
            try (JsonReader r = new JsonReader(
                     new InputStreamReader(new GZIPInputStream(new CipherInputStream(new FileInputStream(verified),
                         cipher(pass, salt, nonce, Cipher.DECRYPT_MODE))), "UTF-8"))) {
                db.beginTransaction();
                try {
                    r.beginObject();
                    Set<String> found = new HashSet<>();
                    while (r.hasNext()) {
                        String name = r.nextName();
                        if (!found.add(name))
                            throw new IOException("Duplicate section.");
                        if (name.equals("settings")) {
                            settings = new JSONObject(r.nextString());
                            continue;
                        }
                        if (name.equals("videoPositions")) {
                            video = new JSONObject(r.nextString());
                            continue;
                        }
                        int t = Arrays.asList(TABLES).indexOf(name);
                        if (t < 0)
                            throw new IOException("Unknown backup section.");
                        String[] cols = COLUMNS[t].split(",");
                        boolean episodes = name.equals("episodes");
                        String sql = "INSERT INTO " + name + "(" + COLUMNS[t] + (episodes ? ",urlHash" : "") + ") VALUES("
                            + String.join(",", Collections.nCopies(cols.length + (episodes ? 1 : 0), "?")) + ") ON CONFLICT("
                            + (name.equals("listening")            ? "day,kind,item"
                                    : name.equals("imported_time") ? "item"
                                                                   : "id")
                            + ") DO ";
                        sql += switch (name) {
                            case "listening", "imported_time" -> "UPDATE SET ms=MAX(ms,excluded.ms)";
                            case "feeds" -> "UPDATE SET subscribed=2,automatic=excluded.automatic,error='' "
                                + "WHERE excluded.subscribed=2";
                            case "episodes" ->
                                "UPDATE SET "
                                    + "played=MAX(played,excluded.played),inbox=MIN(inbox,excluded.inbox),"
                                    + "guid=CASE WHEN guid='' THEN excluded.guid ELSE guid "
                                    + "END,total=MAX(total,excluded.total),"
                                    + "notes=CASE WHEN notes='' THEN excluded.notes ELSE notes END,"
                                    + "website=CASE WHEN website='' THEN excluded.website ELSE website END,"
                                    + "position=CASE WHEN MAX(played,excluded.played)=1 THEN 0 WHEN "
                                    + "position>0 "
                                    + "THEN position ELSE excluded.position END";
                            case "books" -> "NOTHING";
                            case "book_progress" ->
                                "UPDATE SET pos=excluded.pos,finished=excluded.finished,stamp=excluded.stamp,"
                                    + "dirty=excluded.dirty WHERE excluded.stamp>stamp";
                            case "watch" ->
                                "UPDATE SET "
                                    + "position=excluded.position,played=excluded.played,stamp=excluded."
                                      + "stamp,"
                                    + "dirty=excluded.dirty WHERE excluded.stamp>stamp";
                            default -> "NOTHING";
                        };
                        r.beginArray();
                        while (r.hasNext()) {
                            r.beginArray();
                            Object[] row = new Object[cols.length];
                            for (int i = 0; i < row.length; i++) {
                                if (name.equals("feeds") && cols[i].equals("subscribed") && !r.hasNext()) {
                                    row[i] = 1; // The first portable backup format predates unsubscribe.
                                    continue;
                                }
                                if (name.equals("episodes") && i >= 8 && !r.hasNext()) {
                                    row[i] = cols[i].equals("total")
                                        ? 0
                                        : ""; // Older backups have fewer episode columns.
                                    continue;
                                }
                                if (r.peek() == JsonToken.NULL)
                                    r.nextNull();
                                else
                                    row[i] = r.nextString();
                            }
                            r.endArray();
                            if (name.equals("feeds")) {
                                Podcasts.https((String) row[1]);
                                if (!Podcasts.hash((String) row[1]).equals(row[0]))
                                    throw new IOException("Invalid feed ID.");
                                row[1] = Secrets.seal(row[0] + ":url", (String) row[1]);
                                row[5] = Secrets.seal(row[0] + ":login", (String) row[5]);
                                row[6] = Secrets.seal(row[0] + ":password", (String) row[6]);
                            } else if (episodes) {
                                Podcasts.https((String) row[3]);
                                row = Arrays.copyOf(row, row.length + 1);
                                row[cols.length] = Podcasts.hash((String) row[3]);
                                row[3] = Secrets.seal(row[0] + ":url", (String) row[3]);
                                row[9] = Secrets.seal(row[0] + ":website", EpisodeNotes.webUrl("", (String) row[9]));
                                row[10] = Secrets.seal(row[0] + ":guid", (String) row[10]);
                            }
                            db.execSQL(sql, row);
                        }
                        r.endArray();
                    }
                    r.endObject();
                    if (!(found.size() == TABLES.length + 2
                            || found.size() == TABLES.length && !found.contains("books")
                                && !found.contains("book_progress"))
                        || settings == null || video == null)
                        throw new IOException("Incomplete backup.");
                    db.execSQL("UPDATE episodes SET inbox=0,wanted=CASE WHEN wanted=1 THEN 0 ELSE wanted END,"
                        + "error=CASE WHEN wanted=1 THEN '' ELSE error END WHERE feed IN "
                        + "(SELECT id FROM feeds WHERE subscribed=2)");
                    String version = mediaStoreVersion(lib);
                    if (version.isEmpty() || !version.equals(settings.optString("mediaStoreVersion"))) {
                        relinkLocalQueue(lib, settings);
                        video = new JSONObject();
                    }
                    db.execSQL("INSERT OR REPLACE INTO restore_settings VALUES(1,?,?)",
                        new Object[] {settings.toString(), video.toString()});
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            }
            finishRestore(db, lib.context);
        } finally {
            verified.delete();
        }
    }
    static void finishRestore(SQLiteDatabase db, Context ctx) {
        try (Cursor c = db.rawQuery("SELECT settings,video FROM restore_settings WHERE id=1", null)) {
            if (!c.moveToFirst())
                return;
            apply(ctx.getSharedPreferences("library", 0), c.getString(0), false);
            apply(ctx.getSharedPreferences("VideoActivity", 0), c.getString(1), true);
            db.delete("restore_settings", "id=1", null);
        } catch (Exception e) {
            throw new IllegalStateException("Could not restore preferences.", e);
        }
    }
}
