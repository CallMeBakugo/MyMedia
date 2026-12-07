package dev.mymedia;

import android.database.Cursor;
import android.os.*;
import androidx.media3.common.*;
import java.time.*;
import java.util.*;

final class Listening implements Player.Listener {
    final Library lib;
    final Player player;
    final boolean video;
    final Handler handler = new Handler(Looper.getMainLooper());
    final Runnable tick = this::update;
    String kind = "", item = "", title = "";
    long start = -1;
    Listening(Library lib, Player player, boolean video) {
        this.lib = lib;
        this.player = player;
        this.video = video;
        player.addListener(this);
    }
    public void onEvents(Player player, Player.Events events) {
        update();
    }
    void update() {
        checkpoint();
        MediaItem current = player.getCurrentMediaItem();
        if (!player.isPlaying() || current == null || current.mediaId.equals("preview"))
            return;
        item = current.mediaId;
        if (video) {
            int cut = item.indexOf('|');
            kind = cut < 0 ? "Local video" : item.substring(0, cut);
            if (cut >= 0)
                item = item.substring(cut + 1);
        } else
            kind = item.startsWith("abs:") ? "Audiobooks" : item.startsWith("pod:") ? "Podcasts" : "Music";
        title = Objects.toString(current.mediaMetadata.title, "");
        if (kind.equals("Audiobooks")) {
            item = item.substring(0, item.lastIndexOf(':'));
            title = Objects.toString(current.mediaMetadata.albumTitle, title);
        }
        start = SystemClock.elapsedRealtime();
        handler.postDelayed(tick, 30000);
    }
    void checkpoint() {
        handler.removeCallbacks(tick);
        if (start < 0)
            return;
        long elapsed = SystemClock.elapsedRealtime() - start;
        start = -1;
        record
        (lib, kind, item, title, elapsed, System.currentTimeMillis(), ZoneId.systemDefault());
    }
    static void record(
        Library lib, String kind, String item, String title, long elapsed, long end, ZoneId zone) {
        long from = end - elapsed;
        while (from < end) {
            LocalDate day = Instant.ofEpochMilli(from).atZone(zone).toLocalDate();
            long until = Math.min(day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), end);
            lib.getWritableDatabase().execSQL(
                "INSERT INTO listening(day,kind,item,title,ms) VALUES(?,?,?,?,?) "
                    + "ON CONFLICT(day,kind,item) DO UPDATE SET ms=ms+excluded.ms,title=excluded.title",
                new Object[] {day.toString(), kind, item, title, until - from});
            from = until;
        }
    }
    void close() {
        checkpoint();
        player.removeListener(this);
    }
    static String duration(long ms) {
        return ms < 60000 ? ms / 1000 + "s" : ms / 3600000 + "h " + (ms / 60000) % 60 + "m";
    }
    static final String TOTALS =
        "(SELECT day,kind,ms FROM listening UNION ALL SELECT month,'Podcasts',ms FROM imported_time)";
    static String report(Library lib, String period) {
        StringBuilder s = new StringBuilder();
        long total = 0;
        try (Cursor c = lib.getReadableDatabase().rawQuery("SELECT kind,SUM(ms) FROM " + TOTALS
                     + " WHERE day LIKE ? GROUP BY kind ORDER BY SUM(ms) DESC",
                 new String[] {period + "%"})) {
            while (c.moveToNext()) {
                s.append(c.getString(0)).append("   ").append(duration(c.getLong(1))).append("\n");
                total += c.getLong(1);
            }
        }
        int current = 0, longest = 0, run = 0;
        LocalDate last = null, today = LocalDate.now();
        try (Cursor c = lib.getReadableDatabase().rawQuery(
                 "SELECT DISTINCT day FROM listening WHERE ms>0 ORDER BY day", null)) {
            while (c.moveToNext()) {
                LocalDate d = LocalDate.parse(c.getString(0));
                run = last != null && last.plusDays(1).equals(d) ? run + 1 : 1;
                longest = Math.max(longest, run);
                last = d;
            }
        }
        if (last != null && (last.equals(today) || last.equals(today.minusDays(1))))
            current = run;
        return duration(total) + " total\n\n" + s + "\nCurrent streak   " + current
            + (current == 1 ? " day" : " days") + "\nLongest streak   " + longest
            + (longest == 1 ? " day" : " days");
    }
}
