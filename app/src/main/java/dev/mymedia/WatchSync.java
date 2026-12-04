package dev.mymedia;

import android.app.job.*;
import android.content.ComponentName;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.time.Instant;
import java.util.concurrent.*;
import org.json.JSONObject;

/** The newest local bookmark survives process death. Replaying an upload never increments a play count. */
public final class WatchSync extends JobService {
    private static final int JOB = 2402;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile int generation;
    static void record(Library lib, Track track, long position, boolean complete) {
        String scope = lib.scope();
        if (scope.isEmpty() || !track.id.startsWith("jf:" + scope + ":"))
            return;
        boolean played = complete || track.watched;
        long stamp = System.currentTimeMillis();
        lib.getWritableDatabase().execSQL("INSERT OR REPLACE INTO watch VALUES(?,?,?,?,?,1)",
            new Object[] {track.id, scope, complete ? 0 : position, played ? 1 : 0, stamp});
        track.resumeMs = complete ? 0 : position;
        track.watched = played;
        schedule(lib);
    }
    static void schedule(Library lib) {
        if (lib.offline() || lib.scope().isEmpty()
            || lib.value("SELECT id FROM watch WHERE scope=? AND dirty=1 LIMIT 1", lib.scope()).isEmpty())
            return;
        JobScheduler jobs = lib.context.getSystemService(JobScheduler.class);
        if (jobs.getPendingJob(JOB) == null)
            jobs.schedule(new JobInfo.Builder(JOB, new ComponentName(lib.context, WatchSync.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .setMinimumLatency(300)
                    .build());
    }
    public boolean onStartJob(JobParameters params) {
        Library lib = Library.get(this);
        int run = ++generation;
        worker.execute(() -> {
            boolean retry = false;
            Jellyfin api = new Jellyfin(lib);
            SQLiteDatabase db = lib.getWritableDatabase();
            try (Cursor c = db.rawQuery(
                     "SELECT id,position,played,stamp FROM watch WHERE scope=? AND dirty=1 ORDER BY stamp",
                     new String[] {api.scope})) {
                while (
                    run == generation && !lib.offline() && api.scope.equals(lib.scope()) && c.moveToNext()) {
                    String id = c.getString(0);
                    long pos = c.getLong(1), stamp = c.getLong(3);
                    boolean played = c.getInt(2) != 0;
                    String url = "/UserItems/" + Uri.encode(id.substring(id.lastIndexOf(':') + 1))
                        + "/UserData?userId=" + Uri.encode(api.user);
                    try {
                        JSONObject remote = api.json(url, null);
                        long serverTime = Jellyfin.timestamp(remote.optString("LastPlayedDate"));
                        if (serverTime > stamp) {
                            db.execSQL("UPDATE watch SET dirty=0,position=?,played=?,stamp=? WHERE id=? AND "
                                    + "stamp=? AND position=? AND played=?",
                                new Object[] {remote.optLong("PlaybackPositionTicks") / 10000,
                                    remote.optBoolean("Played") ? 1 : 0, serverTime, id, stamp, pos,
                                    played ? 1 : 0});
                        } else {
                            remote.put("PlaybackPositionTicks", pos * 10000)
                                .put("Played", played)
                                .put("LastPlayedDate", Instant.ofEpochMilli(stamp).toString());
                            api.json(url, remote);
                            db.execSQL(
                                "UPDATE watch SET dirty=0 WHERE id=? AND stamp=? AND position=? AND played=?",
                                new Object[] {id, stamp, pos, played ? 1 : 0});
                        }
                    } catch (Exception e) {
                        retry = true;
                    }
                }
            }
            boolean again = retry;
            getMainExecutor().execute(() -> {
                if (run == generation) {
                    jobFinished(params, again);
                    lib.changed();
                    if (!again)
                        new android.os.Handler(getMainLooper()).postDelayed(() -> schedule(lib), 500);
                }
            });
        });
        return true;
    }
    public boolean onStopJob(JobParameters params) {
        generation++;
        return true;
    }
}
