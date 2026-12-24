package dev.mymedia;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.*;
import java.time.*;
import java.util.*;
import org.xmlpull.v1.XmlPullParser;

final class HistoryImport {
    static int opml(Podcasts pod, Uri uri) throws Exception {
        try (InputStream in = pod.lib.context.getContentResolver().openInputStream(uri)) {
            XmlPullParser xml = Podcasts.parser(new ByteArrayInputStream(Podcasts.read(in, 8 << 20)));
            Set<String> urls = new LinkedHashSet<>();
            for (int event = xml.next(); event != XmlPullParser.END_DOCUMENT; event = xml.next())
                if (event == XmlPullParser.START_TAG && "outline".equals(xml.getName())) {
                    String value = xml.getAttributeValue(null, "xmlUrl");
                    if (value != null && Podcasts.validUrl(value))
                        urls.add(Podcasts.https(value).toExternalForm());
                }
            if (urls.isEmpty())
                throw new IOException("No HTTPS podcast feeds found.");
            pod.db.beginTransaction();
            try {
                for (String url : urls) {
                    String id = Podcasts.hash(url);
                    if (pod.lib.value("SELECT id FROM feeds WHERE id=?", id).isEmpty())
                        pod.subscribe(url, "", "", false);
                    else
                        pod.db.execSQL("UPDATE feeds SET subscribed=1 WHERE id=? AND subscribed=0", new Object[]{id});
                }
                pod.db.setTransactionSuccessful();
            } finally {
                pod.db.endTransaction();
            }
            return urls.size();
        }
    }
    static String antenna(Podcasts pod, Uri uri) throws Exception {
        File copy = File.createTempFile("pod-import", ".db", pod.lib.context.getCacheDir());
        try {
            try (InputStream in = pod.lib.context.getContentResolver().openInputStream(uri);
                OutputStream out = new FileOutputStream(copy)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1)
                    out.write(buf, 0, n);
            }
            try (SQLiteDatabase source = SQLiteDatabase.openDatabase(copy.getPath(), null,
                     SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
                Map<Long, String> feeds = new HashMap<>();
                int episodes = 0;
                long imported = 0;
                pod.db.beginTransaction();
                try {
                    try (Cursor c = source.rawQuery(
                             "SELECT id,title,download_url,username,password FROM Feeds", null)) {
                        while (c.moveToNext()) {
                            String url = c.getString(2);
                            if (url == null || !Podcasts.validUrl(url))
                                continue;
                            url = Podcasts.https(url).toExternalForm();
                            String id = Podcasts.hash(url);
                            feeds.put(c.getLong(0), id);
                            pod.db.execSQL(
                                "INSERT OR IGNORE INTO feeds(id,url,title,login,password) VALUES(?,?,?,?,?)",
                                new Object[] {id, Secrets.seal(id + ":url", url), text(c, 1),
                                    Secrets.seal(id + ":login", text(c, 3)), Secrets.seal(id + ":password", text(c, 4))});
                        }
                    }
                    List<String> columns;
                    try (Cursor schema = source.rawQuery("SELECT * FROM FeedItems LIMIT 0", null)) {
                        columns = Arrays.asList(schema.getColumnNames());
                    }
                    String notes = columns.contains("description") ? "substr(i.description,1,65536)" : "''";
                    String website = columns.contains("link") ? "i.link" : "''";
                    String duration;
                    try (Cursor schema = source.rawQuery("SELECT * FROM FeedMedia LIMIT 0", null)) {
                        duration = schema.getColumnIndex("duration") >= 0 ? "m.duration" : "0";
                    }
                    try (Cursor c = source.rawQuery(
                             "SELECT "
                             + "i.feed,i.item_identifier,i.title,i.pubDate,i.read,m.download_url,m.position,"
                             + "m.played_duration,m.last_played_time,i.id," + notes + "," + website + "," + duration
                             + " FROM FeedItems i JOIN FeedMedia m "
                             + "ON m.feeditem=i.id ORDER BY i.pubDate DESC",
                             null)) {
                        Map<String, Integer> seen = new HashMap<>();
                        while (c.moveToNext()) {
                            String feed = feeds.get(c.getLong(0)), url = text(c, 5);
                            String key = Podcasts.episodeId(feed == null ? "legacy-" + c.getLong(0) : feed,
                                text(c, 1), url.isEmpty() ? "item-" + c.getLong(9) : url);
                            if (feed != null && Podcasts.validUrl(url)) {
                                int rank = seen.merge(feed, 1, Integer::sum);
                                int played = c.getInt(4) > 0 ? 1 : 0;
                                pod.db.execSQL("INSERT OR IGNORE INTO "
                                               + "episodes(id,feed,title,url,urlHash,published,inbox,played,position)"
                                               + " VALUES(?,?,?,?,?,?,?,?,?)",
                                    new Object[] {key, feed, text(c, 2), Secrets.seal(key + ":url", url),
                                        Podcasts.hash(url), c.getLong(3),
                                        rank <= 3 && played == 0 ? 1 : 0, played, c.getLong(6)});
                                // A user may already have imported the subscription through OPML.
                                long seconds = c.getLong(12) / 1000;
                                pod.db.execSQL("UPDATE episodes SET played=MAX(played,?),inbox=CASE WHEN ?>0 "
                                               + "THEN 0 ELSE inbox END,"
                                        + "total=CASE WHEN total<=1 AND ?>0 THEN ? ELSE total END,"
                                        + "notes=CASE WHEN notes='' THEN ? ELSE notes END,"
                                        + "website=CASE WHEN website='' THEN ? ELSE website END,"
                                        + "position=CASE WHEN played=0 AND position=0 THEN ? ELSE position "
                                          + "END WHERE id=?",
                                    new Object[] {played, played, seconds, seconds, text(c, 10),
                                        Secrets.seal(key + ":website", EpisodeNotes.webUrl("", text(c, 11))), c.getLong(6), key});
                                episodes++;
                            }
                            long time = c.getLong(7), stamp = c.getLong(8);
                            if (time <= 0)
                                continue;
                            String month = stamp <= 0
                                ? ""
                                : YearMonth.from(Instant.ofEpochMilli(stamp).atZone(ZoneOffset.UTC))
                                      .toString();
                            pod.db.execSQL(
                                "INSERT INTO imported_time VALUES(?,?,?,?) ON CONFLICT(item) DO UPDATE SET "
                                    + "month=excluded.month,ms=excluded.ms WHERE excluded.ms>ms",
                                new Object[] {key, month, text(c, 2), time});
                            imported += time;
                        }
                    }
                    pod.db.execSQL("UPDATE episodes SET inbox=0 WHERE inbox=1 AND feed IN "
                        + "(SELECT id FROM feeds WHERE subscribed=2)");
                    for (String feed : feeds.values())
                        pod.db.execSQL(
                            "UPDATE feeds SET subscribed=1,checked=MAX(checked,1) WHERE id=? AND subscribed<>2", new Object[] {feed});
                    pod.db.setTransactionSuccessful();
                } finally {
                    pod.db.endTransaction();
                }
                return feeds.size() + " subscriptions · " + episodes + " episodes · "
                    + Listening.duration(imported) + " in source history";
            }
        } finally {
            SQLiteDatabase.deleteDatabase(copy);
        }
    }
    private static String text(Cursor c, int column) {
        return c.isNull(column) ? "" : c.getString(column);
    }
}
