package dev.mymedia;

import android.app.job.*;
import android.content.*;
import android.database.Cursor;
import android.net.*;
import java.util.concurrent.*;

public final class PodcastJobs extends JobService {
    private static final int REFRESH = 4806, DOWNLOAD = 4807, MANUAL = 4808, SYNC = 4810;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final java.util.Map<Integer, Future<?>> work = new java.util.HashMap<>();
    static void schedule(Library lib) {
        JobScheduler jobs = lib.context.getSystemService(JobScheduler.class);
        ComponentName service = new ComponentName(lib.context, PodcastJobs.class);
        if (lib.offline()
            || lib.context.getSharedPreferences("nextcloudPodcasts", 0).getString("base", "").isEmpty())
            jobs.cancel(SYNC);
        else if (jobs.getPendingJob(SYNC) == null)
            jobs.schedule(new JobInfo.Builder(SYNC, service)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(60 * 60 * 1000L)
                    .setPersisted(true)
                    .build());
        if (lib.offline() || "0".equals(lib.value("SELECT COUNT(*) FROM feeds WHERE id<>?", ""))) {
            for (int id : new int[] {REFRESH, DOWNLOAD, MANUAL})
                jobs.cancel(id);
            return;
        }

        if ("0".equals(lib.value("SELECT COUNT(*) FROM feeds WHERE subscribed=1 AND id<>?", "")))
            jobs.cancel(REFRESH);
        else if (jobs.getPendingJob(REFRESH) == null)
            jobs.schedule(new JobInfo.Builder(REFRESH, service)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(4 * 60 * 60 * 1000L)
                    .setPersisted(true)
                    .build());
        for (int type : new int[] {1, 2}) {
            int id = type == 1 ? DOWNLOAD : MANUAL;
            if (jobs.getPendingJob(id) == null
                && !"0".equals(lib.value(
                    "SELECT COUNT(*) FROM episodes WHERE wanted=? AND error=''", String.valueOf(type))))
                jobs.schedule(new JobInfo.Builder(id, service)
                        .setRequiredNetworkType(
                            type == 1 ? JobInfo.NETWORK_TYPE_UNMETERED : JobInfo.NETWORK_TYPE_ANY)
                        .setPersisted(true)
                        .build());
        }
    }
    static String failure(Exception e) {
        if (e instanceof Podcasts.HttpException http && (http.status == 401 || http.status == 403))
            return "Podcast host denied access (HTTP " + http.status
                + "). Check the feed address and subscription access.";
        if (e instanceof java.io.IOException && e.getMessage() != null
            && e.getMessage().matches("Server returned HTTP [0-9]+\\."))
            return e.getMessage();
        if (e instanceof java.net.ProtocolException
            && ("Podcast redirect loop.".equals(e.getMessage())
                || "Too many podcast redirects.".equals(e.getMessage())))
            return e.getMessage();
        if (e instanceof java.net.UnknownHostException)
            return "Could not resolve the podcast host. Check DNS and network access.";
        if (e instanceof javax.net.ssl.SSLException)
            return "Could not establish a secure connection to the podcast host.";
        if (e instanceof java.net.SocketTimeoutException)
            return "The podcast host timed out.";
        if (e instanceof java.io.EOFException)
            return "The podcast host sent an incomplete file.";
        return "Could not complete request. Check connection, feed access and storage.";
    }
    static final String PROGRESS = "dev.mymedia.PODCAST_PROGRESS";
    record Progress(int done, int total) {}
    static volatile Progress progress;
    private static void report(Podcasts pod, Progress next) {
        progress = next;
        pod.lib.context.sendBroadcast(new Intent(PROGRESS).setPackage(pod.lib.context.getPackageName()));
    }
    static synchronized int refreshAll(Podcasts pod) {
        int failures = 0;
        try (Cursor c = pod.db.rawQuery("SELECT id FROM feeds WHERE subscribed=1", null)) {
            int done = 0, total = c.getCount();
            report(pod, new Progress(0, total));
            while (c.moveToNext() && !pod.lib.offline() && !Thread.currentThread().isInterrupted()) {
                String id = c.getString(0);
                try {
                    pod.refresh(id);
                } catch (Exception e) {
                    pod.db.execSQL("UPDATE feeds SET error=? WHERE id=? AND subscribed=1", new Object[] {failure(e), id});
                    failures++;
                }
                report(pod, new Progress(++done, total));
            }
        } finally {
            report(pod, null);
        }
        schedule(pod.lib);
        pod.lib.changed();
        return failures;
    }
    @Override
    public boolean onStartJob(JobParameters params) {
        int id = params.getJobId();
        work.put(id, executor.submit(() -> {
            Library lib = Library.get(this);
            Podcasts p = new Podcasts(lib);
            if (!lib.offline()) {
                if (id == SYNC) {
                    try {
                        GPodder.sync(lib);
                    } catch (Exception ignored) { /* Status is saved for Settings. */
                    }
                } else if (id == REFRESH)
                    refreshAll(p);
                else {
                    int type = id == MANUAL ? 2 : 1;
                    // Swiping several episodes can add work after drain opened its database cursor.
                    do {
                        drain(p, type);
                    } while (id == MANUAL && !lib.offline() && !Thread.currentThread().isInterrupted()
                        && !lib.value("SELECT id FROM episodes WHERE wanted=? AND error='' LIMIT 1", "2").isEmpty());
                }
            }
            if (!Thread.currentThread().isInterrupted()) {
                lib.changed();
                jobFinished(params, false);
            }
        }));
        return true;
    }
    private void drain(Podcasts p, int type) {
        try (Cursor c = p.db.rawQuery("SELECT id,feed,downloadRequest FROM episodes WHERE wanted=? AND "
                                      + "error='' ORDER BY published DESC",
                 new String[] {String.valueOf(type)})) {
            java.util.Map<String, Integer> remaining = new java.util.HashMap<>();
            while (c.moveToNext() && !p.lib.offline() && !Thread.currentThread().isInterrupted()) {
                String id = c.getString(0), feed = c.getString(1), request = c.getString(2);
                if (type == 1 && remaining.computeIfAbsent(feed, k -> {
                        int slots = 3;
                        try (Cursor rows =
                                 p.db.rawQuery("SELECT id FROM episodes WHERE feed=?", new String[] {k})) {
                            while (rows.moveToNext() && slots > 0)
                                if (p.ready(rows.getString(0)))
                                    slots--;
                        }
                        return slots;
                    }) <= 0)
                    continue;
                try {
                    if (!String.valueOf(type).equals(p.lib.value("SELECT wanted FROM episodes WHERE id=?", id)))
                        continue;
                    p.download(id, request, type);
                    if (type == 1)
                        remaining.put(feed, remaining.get(feed) - 1);
                } catch (Exception e) {
                    if (!p.lib.offline() && !Thread.currentThread().isInterrupted())
                        p.db.execSQL(
                            "UPDATE episodes SET error=? WHERE id=? AND wanted=? AND downloadRequest=?",
                            new Object[] {failure(e), id, type, request});
                }
            }
        }
    }
    @Override
    public boolean onStopJob(JobParameters params) {
        Future<?> f = work.remove(params.getJobId());
        if (f != null)
            f.cancel(true);
        return true;
    }
    @Override
    public void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }
}
