package dev.mymedia;

import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.json.*;

// Nextcloud GPodderSync uses different routes from the hosted gpodder.net service.
final class GPodder {
    final Library lib;
    final Podcasts pod;
    final SharedPreferences account;
    final String base, user, password;
    GPodder(Library lib) {
        this.lib = lib;
        pod = new Podcasts(lib);
        account = lib.context.getSharedPreferences("nextcloudPodcasts", 0);
        base = account.getString("base", "");
        user = account.getString("user", "");
        password = Secrets.open("password", account.getString("secure.password", ""));
    }
    static String server(String input) throws IOException {
        URL url = Podcasts.https(input.trim());
        if (url.getQuery() != null || url.getRef() != null)
            throw new IOException("Enter the Nextcloud base URL.");
        return url.toString().replaceAll("/+$", "");
    }
    static void schema(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE episodes ADD COLUMN guid TEXT NOT NULL DEFAULT ''");
        db.execSQL("ALTER TABLE episodes ADD COLUMN total INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE episodes ADD COLUMN syncStamp INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE episodes ADD COLUMN syncDirty INTEGER NOT NULL DEFAULT 0");
        db.execSQL("CREATE TABLE gp_sub(url TEXT PRIMARY KEY,active INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX episode_enclosure ON episodes(feed,url)");
        db.execSQL("CREATE TRIGGER episode_progress AFTER UPDATE OF played,position ON episodes "
            + "WHEN NEW.played<>OLD.played OR NEW.position/1000<>OLD.position/1000 BEGIN "
            + "UPDATE episodes SET syncStamp=CAST(strftime('%s','now') AS INTEGER),syncDirty=1 WHERE "
            + "id=NEW.id; END");
    }
    static synchronized void configure(Library lib, String base, String user, String pass) {
        GPodder previous = new GPodder(lib);
        if (!base.equals(previous.base) || !user.equals(previous.user)) {
            SQLiteDatabase db = previous.pod.db;
            db.beginTransaction();
            try {
                db.delete("gp_sub", null, null);
                db.execSQL("UPDATE episodes SET syncStamp=0,syncDirty=0");
                previous.account.edit().clear().commit();
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
        previous.account.edit()
            .putString("base", base)
            .putString("user", user)
            .putString("secure.password", Secrets.seal("password", pass))
            .commit();
    }
    JSONObject request(String route, Object body) throws Exception {
        if (lib.offline() || Thread.currentThread().isInterrupted())
            throw new InterruptedIOException();
        HttpURLConnection c =
            (HttpURLConnection) new URL(base + "/index.php/apps/gpoddersync/" + route).openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Authorization",
                "Basic "
                    + Base64.encodeToString(
                        (user + ":" + password).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
            if (body != null) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = c.getResponseCode();
            if (status < 200 || status >= 300)
                throw new IOException("Nextcloud returned HTTP " + status + ".");
            try (InputStream in = c.getInputStream()) {
                return new JSONObject(new String(Podcasts.read(in, 32 << 20), StandardCharsets.UTF_8));
            }
        } finally {
            c.disconnect();
        }
    }
    static synchronized String sync(Library lib) throws Exception {
        GPodder g = new GPodder(lib);
        if (g.base.isEmpty())
            throw new IOException("Connect Nextcloud first.");
        if (lib.offline())
            throw new IOException("Offline mode is on.");
        try {
            List<String> added = g.subscriptions();
            for (String feed : added) {
                try {
                    g.pod.refresh(feed);
                } catch (IOException unavailable) {
                    g.pod.db.execSQL("UPDATE feeds SET error=? WHERE id=?",
                        new Object[] {PodcastJobs.failure(unavailable), feed});
                }
            }
            // Full snapshots include progress another client recorded offline before our last sync.
            JSONArray actions = g.request("episode_action", null).getJSONArray("actions");
            g.receive(actions);
            g.send();
            g.account.edit().putLong("last", System.currentTimeMillis()).remove("error").apply();
            return "Podcasts synced with Nextcloud.";
        } catch (Exception e) {
            String message = e instanceof IOException && e.getMessage() != null
                    && e.getMessage().startsWith("Nextcloud returned HTTP")
                ? e.getMessage()
                : "Sync failed. Check the server address, app password and connection.";
            g.account.edit().putString("error", message).apply();
            throw new IOException(message, e);
        } finally {
            lib.changed();
        }
    }
    private static Set<String> urls(JSONArray entries) {
        Set<String> result = new HashSet<>();
        for (int i = 0; i < entries.length(); i++) try {
                result.add(Podcasts.https(entries.getString(i)).toExternalForm());
            } catch (Exception unsupported) { /* Only HTTPS subscriptions can be played by MyMedia. */
            }
        return result;
    }
    private List<String> subscriptions() throws Exception {
        JSONObject changes = request("subscriptions", null);
        Set<String> remote = urls(changes.getJSONArray("add"));
        Set<String> removed = urls(changes.getJSONArray("remove"));
        Set<String> add = new HashSet<>(), remove = new HashSet<>();
        List<String> fresh = new ArrayList<>();
        Map<String, Boolean> common = new HashMap<>();
        // Snapshot the local intent and remote changes together. A local edit during HTTP upload
        // differs from the acknowledged baseline and is therefore sent on the next sync.
        synchronized (Podcasts.class) {
            pod.db.beginTransaction();
            try {
                Set<String> local = new HashSet<>(), archived = new HashSet<>(), previous = new HashSet<>();
                try (Cursor c = pod.db.rawQuery("SELECT f.id,f.url,f.subscribed,g.active FROM feeds f "
                        + "LEFT JOIN gp_sub g ON g.feed=f.id", null)) {
                    while (c.moveToNext()) {
                        String url = Secrets.open(c.getString(0) + ":url", c.getString(1));
                        if (!Podcasts.validUrl(url)) continue;
                        if (c.getInt(2) == 1) local.add(url);
                        if (c.getInt(2) == Podcasts.ARCHIVED) archived.add(url);
                        if (c.getInt(3) == 1) previous.add(url);
                    }
                }
                Set<String> all = new HashSet<>(remote);
                all.addAll(removed);
                all.addAll(local);
                all.addAll(previous);
                for (String url : all) {
                    boolean here = local.contains(url), was = previous.contains(url),
                            there = remote.contains(url);
                    boolean wanted = here != was ? here : there;
                    if (archived.contains(url))
                        wanted = false;
                    if (wanted != there)
                        (wanted ? add : remove).add(url);
                    String id = Podcasts.hash(url);
                    if (wanted != here) {
                        if (wanted) {
                            pod.db.execSQL("INSERT OR IGNORE INTO feeds(id,url,title) VALUES(?,?,?)",
                                new Object[] {id, Secrets.seal(id + ":url", url), new URL(url).getHost()});
                            pod.db.execSQL("UPDATE feeds SET subscribed=1 WHERE id=?", new Object[] {id});
                            fresh.add(id);
                        } else
                            pod.unsubscribe(id);
                    }
                    common.put(id, wanted);
                }
                pod.db.setTransactionSuccessful();
            } finally {
                pod.db.endTransaction();
            }
        }
        if (!add.isEmpty() || !remove.isEmpty())
            request("subscription_change/create",
                new JSONObject().put("add", new JSONArray(add)).put("remove", new JSONArray(remove)))
                .getLong("timestamp");
        pod.db.beginTransaction();
        try {
            for (Map.Entry<String, Boolean> entry : common.entrySet())
                pod.db.execSQL("INSERT OR REPLACE INTO gp_sub VALUES(?,?)",
                    new Object[] {entry.getKey(), entry.getValue() ? 1 : 0});
            pod.db.setTransactionSuccessful();
        } finally {
            pod.db.endTransaction();
        }
        return fresh;
    }
    static long stamp(String value) {
        try {
            return Instant.parse(value).getEpochSecond();
        } catch (Exception ignored) {
        }
        try {
            return LocalDateTime.parse(value).toEpochSecond(ZoneOffset.UTC);
        } catch (Exception ignored) {
        }
        try {
            return Long.parseLong(value);
        } catch (Exception ignored) {
            return 0;
        }
    }
    void receive(JSONArray actions) throws JSONException {
        pod.db.beginTransaction();
        try {
            for (int i = 0; i < actions.length(); i++) {
                JSONObject x = actions.getJSONObject(i);
                if (!"play".equalsIgnoreCase(x.optString("action")))
                    continue;
                long time = stamp(x.optString("timestamp")), pos = x.optLong("position", -1),
                     total = x.optLong("total", -1);
                if (time <= 0 || pos < 0 || pos > Integer.MAX_VALUE)
                    continue;
                String podcast = x.optString("podcast"), url = x.optString("episode");
                if (!Podcasts.validUrl(podcast) || (!url.isEmpty() && !Podcasts.validUrl(url))) continue;
                String feed = Podcasts.hash(podcast);
                String guid = x.isNull("guid") ? "" : x.optString("guid");
                String id = Podcasts.episodeId(feed, guid, url);
                try (Cursor c =
                         pod.db.rawQuery("SELECT id,syncStamp FROM episodes WHERE feed=? AND (id=? OR urlHash=?) "
                                 + "ORDER BY (id=?) DESC LIMIT 1",
                             new String[] {feed, id, Podcasts.hash(url), id})) {
                    if (!c.moveToFirst() || c.getLong(1) >= time)
                        continue;
                    id = c.getString(0);
                }
                if (id.equals(MusicService.playingPodcast))
                    continue;
                boolean finished = total > 0 && pos >= total;
                // A play action with position=total=1 may only mean "marked played".
                long reportedDuration = (finished && total == 1) || total > Integer.MAX_VALUE ? 0 : total;
                pod.db.execSQL(
                    "UPDATE episodes SET position=?,played=?,inbox=CASE WHEN ?=1 THEN 0 ELSE inbox END,"
                        + "total=MAX(total,?) WHERE id=?",
                    new Object[] {finished ? 0 : pos * 1000, finished ? 1 : 0, finished ? 1 : 0,
                        reportedDuration, id});
                pod.db.execSQL(
                    "UPDATE episodes SET syncDirty=0,syncStamp=? WHERE id=?", new Object[] {time, id});
            }
            pod.db.setTransactionSuccessful();
        } finally {
            pod.db.endTransaction();
        }
    }
    JSONArray pending(List<Object[]> sent) throws JSONException {
        JSONArray batch = new JSONArray();
        try (Cursor c = pod.db.rawQuery("SELECT e.id,f.url,e.url,e.guid,e.position,e.played,e.total,e.syncStamp,f.id "
                + "FROM episodes e JOIN feeds f ON f.id=e.feed WHERE f.subscribed=1 AND (syncDirty=1 OR "
                + "(syncStamp=0 AND (played=1 OR position>=1000))) ORDER BY e.id", null)) {
            // Limit valid actions, so invalid legacy rows cannot starve the rest of the batch.
            while (batch.length() < 100 && c.moveToNext()) {
                String id = c.getString(0);
                String feed = Secrets.open(c.getString(8) + ":url", c.getString(1));
                String url = Secrets.open(id + ":url", c.getString(2));
                if (!Podcasts.validUrl(feed) || !Podcasts.validUrl(url)) continue;
                String guid = Secrets.open(id + ":guid", c.getString(3));
                long total = c.getLong(6), pos = c.getLong(4) / 1000, old = c.getLong(7);
                if (c.getInt(5) != 0)
                    pos = total = Math.max(total, 1);
                long ts = old > 0 ? old : Instant.now().getEpochSecond();
                JSONObject x = new JSONObject()
                                   .put("podcast", feed)
                                   .put("episode", url)
                                   .put("action", "play")
                                   .put("timestamp", Instant.ofEpochSecond(ts).toString())
                                   .put("started", 0)
                                   .put("position", pos)
                                   .put("total", total > 0 ? total : -1);
                if (!guid.isEmpty() && !guid.matches("(?is).*://[^/?#]*@.*"))
                    x.put("guid", guid);
                batch.put(x);
                sent.add(new Object[] {ts, c.getString(0), old, c.getLong(4), c.getInt(5)});
            }
        }
        return batch;
    }
    private void send() throws Exception {
        while (true) {
            List<Object[]> sent = new ArrayList<>();
            JSONArray batch = pending(sent);
            if (sent.isEmpty())
                return;
            request("episode_action/create", batch).getLong("timestamp");
            pod.db.beginTransaction();
            try {
                for (Object[] row : sent)
                    pod.db.execSQL("UPDATE episodes SET syncDirty=0,syncStamp=? "
                            + "WHERE id=? AND syncStamp=? AND position=? AND played=?",
                        row);
                pod.db.setTransactionSuccessful();
            } finally {
                pod.db.endTransaction();
            }
        }
    }
}
