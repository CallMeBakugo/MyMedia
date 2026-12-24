package dev.mymedia;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.DatabaseUtils;
import android.media.MediaMetadataRetriever;
import android.util.Xml;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.*;
import java.util.*;
import org.xmlpull.v1.XmlPullParser;

final class Podcasts {
    final Library lib;
    final SQLiteDatabase db;
    private static boolean cleaned;
    Podcasts(Library lib) {
        this.lib = lib;
        db = lib.getWritableDatabase();
        synchronized (Podcasts.class) {
            if (!cleaned) {
                File[] parts = new File(lib.context.getFilesDir(), "podcasts")
                                   .listFiles((dir, name) -> name.endsWith(".part"));
                if (parts != null)
                    for (File part : parts)
                        part.delete();
                cleaned = true;
            }
        }
    }

    static void create(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE feeds(id TEXT PRIMARY KEY,url TEXT UNIQUE NOT NULL,title TEXT NOT NULL,"
            + "automatic INTEGER DEFAULT 0,checked INTEGER DEFAULT 0,error TEXT DEFAULT '',login TEXT "
            + "DEFAULT '',password TEXT DEFAULT '')");
        db.execSQL("CREATE TABLE episodes(id TEXT PRIMARY KEY,feed TEXT NOT NULL,title TEXT NOT NULL,url "
            + "TEXT NOT NULL,"
            + "published INTEGER,inbox INTEGER,played INTEGER DEFAULT 0,position INTEGER DEFAULT 0,wanted "
            + "INTEGER DEFAULT 0,error TEXT DEFAULT '')");
        db.execSQL("CREATE INDEX episode_feed ON episodes(feed,published)");
        db.execSQL("CREATE TABLE listening(day TEXT,kind TEXT,item TEXT,title TEXT,ms INTEGER NOT NULL,"
            + "PRIMARY KEY(day,kind,item))");
        db.execSQL("CREATE TABLE imported_time(item TEXT PRIMARY KEY,month TEXT,title TEXT,ms INTEGER)");
    }
    // SQLiteOpenHelper runs the whole migration in one transaction. Resolve the old
    // sync baseline before replacing the feed URLs with randomized ciphertext.
    static void protectUrls(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE gp_feed(feed TEXT PRIMARY KEY,active INTEGER NOT NULL)");
        db.execSQL("INSERT INTO gp_feed SELECT f.id,g.active FROM gp_sub g JOIN feeds f ON f.url=g.url");
        db.execSQL("DROP TABLE gp_sub");
        db.execSQL("ALTER TABLE gp_feed RENAME TO gp_sub");
        db.execSQL("DROP INDEX episode_enclosure");
        db.execSQL("ALTER TABLE episodes ADD COLUMN urlHash TEXT NOT NULL DEFAULT ''");
        try (Cursor c = db.rawQuery("SELECT id,url FROM feeds ORDER BY rowid", null)) {
            while (c.moveToNext()) {
                String id = c.getString(0);
                db.execSQL("UPDATE feeds SET url=? WHERE id=?",
                    new Object[] {Secrets.seal(id + ":url", c.getString(1)), id});
            }
        }
        try (Cursor c = db.rawQuery("SELECT id,url,guid,website FROM episodes ORDER BY rowid", null)) {
            while (c.moveToNext()) {
                String id = c.getString(0), url = c.getString(1);
                db.execSQL("UPDATE episodes SET url=?,urlHash=?,guid=?,website=? WHERE id=?",
                    new Object[] {Secrets.seal(id + ":url", url), hash(url), Secrets.seal(id + ":guid", c.getString(2)),
                        Secrets.seal(id + ":website", c.getString(3)), id});
            }
        }
        db.execSQL("CREATE INDEX episode_enclosure ON episodes(feed,urlHash)");
    }
    private static final int MAX_REDIRECTS = 20;
    static String hash(String s) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : bytes)
                out.append(String.format(Locale.ROOT, "%02x", b));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
    static URL https(String value) throws IOException {
        if (value == null) throw new IOException("Missing HTTPS address.");
        URL url = new URL(value);
        if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getHost().isEmpty()
            || url.getUserInfo() != null)
            throw new IOException("Use an HTTPS feed address without embedded credentials.");
        return url;
    }
    static boolean validUrl(String value) {
        try {
            https(value);
            return true;
        } catch (IOException invalid) {
            return false;
        }
    }
    String subscribe(String url, String login, String password, boolean automatic) throws IOException {
        url = https(url.trim()).toExternalForm();
        String id = hash(url);
        db.execSQL("INSERT OR IGNORE INTO feeds(id,url,title) VALUES(?,?,?)",
            new Object[] {id, Secrets.seal(id + ":url", url), https(url).getHost()});
        db.execSQL("UPDATE feeds SET subscribed=1,login=?,password=?,automatic=? WHERE id=?",
            new Object[] {Secrets.seal(id + ":login", login), Secrets.seal(id + ":password", password), automatic ? 1 : 0, id});
        return id;
    }
    void editAccess(String id, String login, String password, boolean clear, boolean automatic) {
        db.beginTransaction();
        try {
            // A blank edit may retain a password only for the same feed and username.
            String oldLogin = Secrets.open(id + ":login", lib.value("SELECT login FROM feeds WHERE id=?", id));
            boolean keep = !clear && password.isEmpty() && login.equals(oldLogin);
            db.execSQL("UPDATE feeds SET login=?,password=CASE WHEN ?=1 THEN password ELSE ? END,"
                    + "automatic=? WHERE id=?",
                new Object[] {Secrets.seal(id + ":login", login), keep ? 1 : 0,
                    Secrets.seal(id + ":password", clear ? "" : password), automatic ? 1 : 0, id});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
    void clearInbox() {
        db.execSQL("UPDATE episodes SET inbox=0 WHERE inbox=1");
    }
    // feeds.subscribed is 1 for followed, 0 for unsubscribed and 2 for archived.
    static final int ARCHIVED = 2;
    void unsubscribe(String feed) {
        stopFollowing(feed, 0);
    }
    void archive(String feed) {
        stopFollowing(feed, ARCHIVED);
    }
    void restoreShow(String feed) {
        db.execSQL("UPDATE feeds SET subscribed=1 WHERE id=? AND subscribed=?", new Object[]{feed, ARCHIVED});
    }
    private void stopFollowing(String feed, int state) {
        synchronized (Podcasts.class) {
            db.beginTransaction();
            try {
                db.execSQL("UPDATE feeds SET subscribed=?,automatic=CASE WHEN ?=0 THEN 0 ELSE automatic END,"
                    + "error='' WHERE id=?", new Object[]{state, state, feed});
                db.execSQL("UPDATE episodes SET inbox=0,error=CASE WHEN wanted=1 THEN '' ELSE error END,"
                    + "wanted=CASE WHEN wanted=1 THEN 0 ELSE wanted END WHERE feed=?", new Object[]{feed});
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
    }
    HttpURLConnection connect(String feed, String address, String range) throws IOException {
        return connect(feed, address, range, "GET");
    }
    private HttpURLConnection connect(String feed, String address, String range, String method)
        throws IOException {
        String[] auth;
        try (Cursor c = db.rawQuery("SELECT url,login,password FROM feeds WHERE id=?", new String[] {feed})) {
            if (!c.moveToFirst())
                throw new IOException("Subscription unavailable.");
            auth = new String[] {Secrets.open(feed + ":url", c.getString(0)),
                Secrets.open(feed + ":login", c.getString(1)), Secrets.open(feed + ":password", c.getString(2))};
        }
        URL origin = https(auth[0]), url = https(address);
        Set<String> visited = new HashSet<>();
        // Syndication and ad measurement can legitimately add several HTTPS redirects before the CDN.
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            if (!visited.add(url.toExternalForm()))
                throw new java.net.ProtocolException("Podcast redirect loop.");
            if (lib.offline() || Thread.currentThread().isInterrupted())
                throw new InterruptedIOException();
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod(method);
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(18000);
            conn.setRequestProperty("User-Agent", "MyMedia/" + BuildConfig.VERSION_NAME);
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (range != null)
                conn.setRequestProperty("Range", range);
            if (!auth[1].isEmpty() && origin.getHost().equalsIgnoreCase(url.getHost())
                && origin.getPort() == url.getPort()) {
                String raw = auth[1] + ":" + auth[2];
                conn.setRequestProperty("Authorization",
                    "Basic " + android.util.Base64.encodeToString(raw.getBytes(StandardCharsets.UTF_8), 2));
            }
            boolean keep = false;
            try {
                int status = conn.getResponseCode();
                if (status >= 200 && status < 300) {
                    keep = true;
                    return conn;
                }
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String next = conn.getHeaderField("Location");
                    if (next == null)
                        throw new IOException("Redirect missing its destination.");
                    url = https(new URL(url, next).toString());
                } else
                    throw new HttpException(status);
            } finally {
                if (!keep)
                    conn.disconnect();
            }
        }
        throw new java.net.ProtocolException("Too many podcast redirects.");
    }
    static final class Entry {
        String title = "", url = "", guid = "", notes = "", website = "";
        int notesRank;
        long date, durationSeconds, bytes;
    }
    static final class Feed {
        String title = "";
        List<Entry> entries = new ArrayList<>();
    }
    // RSS publishers use seconds, MM:SS or HH:MM:SS for itunes:duration.
    static long parseDuration(String raw) {
        String[] parts = raw.trim().split(":", -1);
        if (parts.length > 3)
            return 0;
        long seconds = 0;
        for (int i = 0; i < parts.length; i++) {
            if (!parts[i].matches("[0-9]{1,10}"))
                return 0;
            long value = Long.parseLong(parts[i]);
            if (i > 0 && value >= 60)
                return 0;
            seconds = seconds * 60 + value;
        }
        return seconds <= Integer.MAX_VALUE ? seconds : 0;
    }
    static long date(String raw) {
        try {
            return java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli();
        } catch (Exception ignored) {
        }
        for (String pattern : new String[] {
                 "EEE, dd MMM yyyy HH:mm:ss Z", "dd MMM yyyy HH:mm:ss Z", "EEE, dd MMM yyyy HH:mm Z"}) {
            try {
                return new SimpleDateFormat(pattern, Locale.US).parse(raw).getTime();
            } catch (Exception ignored) {
            }
        }
        return 0;
    }
    static XmlPullParser parser(InputStream input) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
        p.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        p.setInput(input, null);
        return p;
    }
    static Feed parse(InputStream input, URL base) throws Exception {
        Feed result = new Feed();
        XmlPullParser p = parser(input);
        Entry e = null;
        int entryDepth = 0;
        boolean valid = false;
        for (int event = p.next(); event != XmlPullParser.END_DOCUMENT; event = p.next()) {
            String name = p.getName();
            if (event == XmlPullParser.END_TAG && e != null && p.getDepth() == entryDepth) {
                if (!e.url.isEmpty())
                    result.entries.add(e);
                e = null;
            }
            if (event != XmlPullParser.START_TAG)
                continue;
            if (p.getDepth() == 1)
                valid = "rss".equals(name) || "feed".equals(name) || "RDF".equals(name);
            if ("item".equals(name) || "entry".equals(name)) {
                e = new Entry();
                entryDepth = p.getDepth();
            } else if ("title".equals(name)
                && (e != null && p.getDepth() == entryDepth + 1
                    || e == null && p.getDepth() <= 3 && result.title.isEmpty())) {
                String title = p.nextText().trim();
                if (e == null)
                    result.title = title;
                else
                    e.title = title;
            } else if (e != null && p.getDepth() == entryDepth + 1) {
                int rank = EpisodeNotes.rank(name, p.getNamespace());
                if (rank > 0) {
                    String notes = EpisodeNotes.read(p);
                    if (!notes.isEmpty() && rank > e.notesRank) {
                        e.notes = notes;
                        e.notesRank = rank;
                    }
                } else if ("link".equals(name) && p.getAttributeValue(null, "rel") == null
                    && p.getAttributeValue(null, "href") == null) {
                    e.website = EpisodeNotes.webUrl(base.toString(), p.nextText());
                } else if ("link".equals(name) && (p.getAttributeValue(null, "rel") == null
                    || "alternate".equals(p.getAttributeValue(null, "rel")))) {
                    e.website = EpisodeNotes.webUrl(base.toString(), p.getAttributeValue(null, "href"));
                } else if ("guid".equals(name) || "id".equals(name))
                    e.guid = p.nextText().trim();
                else if ("duration".equals(name))
                    e.durationSeconds = parseDuration(p.nextText());
                else if ("pubDate".equals(name) || "published".equals(name)
                    || ("updated".equals(name) && e.date == 0))
                    e.date = date(p.nextText().trim());
                else if ("enclosure".equals(name)
                    || ("link".equals(name) && "enclosure".equals(p.getAttributeValue(null, "rel")))) {
                    String raw = p.getAttributeValue(null, "enclosure".equals(name) ? "url" : "href");
                    if (raw != null && e.url.isEmpty())
                        try {
                            e.url = https(new URL(base, raw).toString()).toString();
                            try {
                                e.bytes = Math.max(0, Long.parseLong(p.getAttributeValue(null, "length")));
                            } catch (NumberFormatException ignored) {
                            }
                        } catch (IOException ignored) {
                        }
                }
            }
        }
        if (!valid)
            throw new IOException("Expected a podcast RSS or Atom feed.");
        result.entries.sort((a, b) -> Long.compare(b.date, a.date));
        return result;
    }
    static byte[] read(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int n;
        while ((n = in.read(buffer)) != -1) {
            if (out.size() + n > limit)
                throw new IOException("File exceeds size limit.");
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
    void refresh(String id) throws Exception {
        String address = Secrets.open(id + ":url", lib.value("SELECT url FROM feeds WHERE id=? AND subscribed=1", id));
        if (address.isEmpty()) return;
        HttpURLConnection conn = connect(id, address, null);
        Feed data;
        try (InputStream in = conn.getInputStream()) {
            data = parse(new ByteArrayInputStream(read(in, 16 << 20)), conn.getURL());
        } finally {
            conn.disconnect();
        }
        merge(id, address, data);
    }
    void merge(String id, String address, Feed data) throws IOException {
        db.beginTransaction();
        try {
            if (lib.value("SELECT id FROM feeds WHERE id=? AND subscribed=1", id).isEmpty())
                return;
            boolean first = "0".equals(lib.value("SELECT checked FROM feeds WHERE id=?", id));
            boolean auto = "1".equals(lib.value("SELECT automatic FROM feeds WHERE id=?", id));
            int count = 0;
            Set<String> seen = new HashSet<>();
            for (Entry e : data.entries) {
                String key = episodeId(id, e.guid, e.url);
                if (!seen.add(key))
                    continue;
                int inbox = !first || count < 3 ? 1 : 0;
                db.execSQL("INSERT INTO episodes(id,feed,title,url,urlHash,published,inbox,wanted,bytes,guid,"
                        + "notes,website,total) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET "
                        + "bytes=CASE WHEN excluded.bytes>0 THEN excluded.bytes WHEN urlHash=excluded.urlHash "
                        + "THEN bytes ELSE 0 END,title=excluded.title,url=excluded.url,urlHash=excluded.urlHash,"
                        + "published=excluded.published,guid=COALESCE(NULLIF(excluded.guid,''),guid),"
                        + "notes=COALESCE(NULLIF(excluded.notes,''),notes),"
                        + "website=COALESCE(NULLIF(excluded.website,''),website),"
                        + "total=CASE WHEN total<=1 AND excluded.total>0 THEN excluded.total ELSE total END",
                    new Object[] {key, id, e.title, Secrets.seal(key + ":url", e.url), hash(e.url), e.date,
                        inbox, auto ? inbox : 0, e.bytes, Secrets.seal(key + ":guid", e.guid), e.notes,
                        Secrets.seal(key + ":website", e.website), e.durationSeconds});
                count++;
            }
            db.execSQL("UPDATE feeds SET title=?,checked=?,error='' WHERE id=?",
                new Object[] {data.title.isEmpty() ? https(address).getHost() : data.title,
                    System.currentTimeMillis(), id});
            db.execSQL("UPDATE episodes SET error='' WHERE feed=? AND wanted>0", new Object[] {id});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
    static String episodeId(String feed, String guid, String url) {
        return "pod:" + hash(feed + "\n" + (guid == null || guid.isEmpty() ? url : guid));
    }
    File file(String id) {
        if (!id.matches("pod:[0-9a-f]{64}"))
            throw new IllegalArgumentException("Invalid episode ID");
        return new File(lib.context.getFilesDir(), "podcasts/" + id.substring(4));
    }
    Set<String> copies() {
        Set<String> ids = new HashSet<>();
        File[] files = new File(lib.context.getFilesDir(), "podcasts").listFiles();
        if (files != null)
            for (File file : files)
                if (file.getName().matches("[0-9a-f]{64}") && file.length() > 0)
                    ids.add("pod:" + file.getName());
        return ids;
    }
    // Older sync clients use position=total=1 to mark an episode played with unknown length.
    static final String DISPLAY_DURATION = "CASE WHEN total=1 AND played=1 AND syncStamp>0 THEN 0 ELSE total END";
    long durationSeconds(String id) {
        return DatabaseUtils.longForQuery(db,
            "SELECT COALESCE((SELECT " + DISPLAY_DURATION + " FROM episodes WHERE id=?),0)", new String[] {id});
    }
    // Called on a worker thread. Older downloads may predate duration metadata in the feed cache.
    void fillDownloadDurations() {
        boolean updated = false;
        for (String id : copies()) {
            if (Thread.currentThread().isInterrupted())
                break;
            if (durationSeconds(id) <= 1)
                updated |= readDownloadDuration(id);
        }
        if (updated)
            lib.changed();
    }
    private boolean readDownloadDuration(String id) {
        try (FileInputStream in = new FileInputStream(file(id));
             MediaMetadataRetriever reader = new MediaMetadataRetriever()) {
            reader.setDataSource(in.getFD());
            long seconds = Long.parseLong(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)) / 1000;
            if (seconds > 0) {
                db.execSQL("UPDATE episodes SET total=? WHERE id=?", new Object[] {seconds, id});
                return true;
            }
        } catch (IOException | RuntimeException ignored) {
            // Some containers only report their duration once the player prepares them.
        }
        return false;
    }
    boolean ready(String id) {
        return file(id).length() > 0;
    }
    Track episode(String id) {
        try (Cursor c = db.rawQuery(
                 "SELECT e.title,f.title,e.position FROM episodes e JOIN feeds f ON f.id=e.feed WHERE e.id=?",
                 new String[] {id})) {
            if (!c.moveToFirst())
                throw new IllegalArgumentException("Episode unavailable.");
            Track t = new Track();
            t.id = id;
            t.title = c.getString(0);
            t.artist = c.getString(1);
            t.resumeMs = c.getLong(2);
            return t;
        }
    }
    long downloadSize(String id) throws IOException {
        try (Cursor c = db.rawQuery("SELECT bytes,feed,url FROM episodes WHERE id=?", new String[] {id})) {
            if (!c.moveToFirst())
                return -1;
            long bytes = c.getLong(0);
            if (bytes > 0 || lib.offline())
                return bytes;
            String feed = c.getString(1), url = Secrets.open(id + ":url", c.getString(2));
            try {
                HttpURLConnection head = connect(feed, url, null, "HEAD");
                try {
                    if (head.getResponseCode() == 200)
                        bytes = head.getContentLengthLong();
                } finally {
                    head.disconnect();
                }
            } catch (HttpException unsupported) {
                if (unsupported.status != 405 && unsupported.status != 501 && unsupported.status != 403)
                    throw unsupported;
            }
            if (bytes <= 0) {
                HttpURLConnection probe = connect(feed, url, "bytes=0-0", "GET");
                try {
                    if (probe.getResponseCode() == 200)
                        bytes = probe.getContentLengthLong();
                    else if (probe.getResponseCode() == 206)
                        bytes = rangeTotal(probe.getHeaderField("Content-Range"));
                } finally {
                    probe.disconnect();
                }
            }
            if (bytes > 0)
                db.execSQL("UPDATE episodes SET bytes=? WHERE id=? AND urlHash=? AND bytes=0",
                    new Object[] {bytes, id, hash(url)});
            return bytes;
        }
    }
    static long rangeTotal(String header) {
        if (header == null || !header.matches("(?i)bytes 0-0/[0-9]+"))
            return -1;
        try {
            return Long.parseLong(header.substring(header.indexOf('/') + 1));
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }
    static final class HttpException extends IOException {
        final int status;
        HttpException(int status) {
            super("Server returned HTTP " + status + ".");
            this.status = status;
        }
    }
    HttpURLConnection audio(String id, String range) throws IOException {
        try (Cursor c = db.rawQuery("SELECT feed,url FROM episodes WHERE id=?", new String[] {id})) {
            if (!c.moveToFirst())
                throw new IOException("Episode unavailable.");
            return connect(c.getString(0), Secrets.open(id + ":url", c.getString(1)), range);
        }
    }
    enum DownloadChoice { CONFIRM, QUEUED, ALREADY_QUEUED, ON_PHONE }

    DownloadChoice chooseDownload(String id, boolean confirmed) {
        synchronized (Podcasts.class) {
            DownloadChoice choice;
            ContentValues changes = new ContentValues();
            if (ready(id)) {
                choice = DownloadChoice.ON_PHONE;
            } else if ("2".equals(lib.value("SELECT wanted FROM episodes WHERE id=? AND error=''", id))) {
                choice = DownloadChoice.ALREADY_QUEUED;
            } else {
                if (!confirmed)
                    return DownloadChoice.CONFIRM;
                changes.put("wanted", 2);
                changes.put("downloadRequest", UUID.randomUUID().toString());
                changes.put("error", "");
                choice = DownloadChoice.QUEUED;
            }
            changes.put("inbox", 0);
            db.update("episodes", changes, "id=?", new String[] {id});
            return choice;
        }
    }

    int clearPendingDownloads() {
        synchronized (Podcasts.class) {
            android.content.ContentValues cleared = new android.content.ContentValues();
            cleared.put("wanted", 0);
            cleared.put("error", "");
            cleared.put("downloadRequest", "");
            return db.update("episodes", cleared, "wanted<>0 OR error<>''", null);
        }
    }
    private boolean requested(String id, String request, int type) {
        return !lib.value("SELECT id FROM episodes WHERE id=? AND downloadRequest=? AND wanted=?", id, request,
                       String.valueOf(type))
                    .isEmpty();
    }
    void download(String id, String request, int type) throws Exception {
        File dest = file(id);
        dest.getParentFile().mkdirs();
        if (!ready(id)) {
            File tmp = File.createTempFile("episode-", ".part", dest.getParentFile());
            try {
                HttpURLConnection conn = audio(id, null);
                try (InputStream in = conn.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[65536];
                    long count = 0, lastCheck = 0;
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (lib.offline() || Thread.currentThread().isInterrupted())
                            throw new InterruptedIOException();
                        long now = android.os.SystemClock.elapsedRealtime();
                        if (now - lastCheck >= 1000) {
                            if (!requested(id, request, type))
                                return;
                            lastCheck = now;
                        }
                        out.write(buf, 0, n);
                        count += n;
                    }
                    long length = conn.getContentLengthLong();
                    if (count == 0 || length >= 0 && count != length)
                        throw new EOFException();
                    out.getFD().sync();
                } finally {
                    conn.disconnect();
                }
                synchronized (Podcasts.class) {
                    if (!requested(id, request, type))
                        return;
                    if (!tmp.renameTo(dest))
                        throw new IOException("Could not finish download.");
                }
            } finally {
                tmp.delete();
            }
        }
        readDownloadDuration(id);
        db.execSQL("UPDATE episodes SET wanted=0,error='' WHERE id=? AND downloadRequest=? AND wanted=?",
            new Object[] {id, request, type});
        lib.changed();
    }
    void remove(String id, boolean finished) {
        synchronized (Podcasts.class) {
            db.execSQL("UPDATE episodes SET wanted=0,error=''"
                    + (finished ? ",played=1,inbox=0,position=0" : "") + " WHERE id=?",
                new Object[] {id});
            File copy = file(id);
            if (copy.exists() && !copy.delete())
                db.execSQL(
                    "UPDATE episodes SET error='Could not remove download' WHERE id=?", new Object[] {id});
        }
        lib.changed();
    }
}
