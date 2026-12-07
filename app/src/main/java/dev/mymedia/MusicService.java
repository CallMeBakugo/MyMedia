package dev.mymedia;

import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences;
import android.net.Uri;
import android.os.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.session.*;
import java.util.*;
import org.json.*;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class MusicService extends MediaSessionService {
    final class Local extends Binder {
        MusicService service() {
            return MusicService.this;
        }
    }
    ExoPlayer player;
    AudioRecovery recovery;
    final List<Track> queue = new ArrayList<>();
    private MediaSession session;
    Library lib;
    Listening listening;
    Podcasts pods;
    boolean spoken, changing, reading;
    private long lastBookPosition = -1;
    private boolean lastBookFinished;
    long bookDuration() {
        long ms = 0;
        for (Track t : queue) ms += t.duration;
        return ms;
    }
    long bookPosition() {
        long ms = Math.max(0, player.getCurrentPosition());
        for (int i = 0; i < Math.min(queue.size(), player.getCurrentMediaItemIndex()); i++)
            ms += queue.get(i).duration;
        return ms;
    }
    private static int partAt(List<Track> parts, long position) {
        int i = 0;
        while (i + 1 < parts.size() && position >= parts.get(i).duration) position -= parts.get(i++).duration;
        return i;
    }
    void seekBook(long position) {
        if (!reading || queue.isEmpty())
            return;
        int i = partAt(queue, position);
        for (int n = 0; n < i; n++) position -= queue.get(n).duration;
        player.seekTo(i, Math.max(0, Math.min(position, queue.get(i).duration)));
    }
    void playBook(BookLibrary.Book book, long pos, boolean play) throws org.json.JSONException {
        List<Track> parts = new BookLibrary(lib).tracks(book);
        if (parts.isEmpty())
            return;
        if (play) {
            savePosition();
            player.pause();
        }
        changing = true;
        try {
            reading = true;
            spoken = false;
            lib.prefs.edit().putString("activeBook", book.id()).putBoolean("spoken", false).apply();
            int index = partAt(parts, pos);
            long offset = pos;
            for (int i = 0; i < index; i++) offset -= parts.get(i).duration;
            lastBookPosition = pos;
            lastBookFinished = book.finished() && !play;
            setQueue(parts, index, offset, play);
        } finally {
            changing = false;
        }
    }
    static volatile String playingPodcast = "";
    String slot(String key) {
        return spoken ? "pod." + key : key;
    }
    List<Track> stored(boolean podcast) {
        List<Track> list = new ArrayList<>();
        try {
            JSONArray saved = new JSONArray(lib.prefs.getString(podcast ? "pod.queue" : "queue", "[]"));
            for (int i = 0; i < saved.length(); i++) list.add(Track.from(saved.getJSONObject(i)));
        } catch (JSONException ignored) {
        }
        return list;
    }
    void switchQueue(boolean podcasts) {
        if (!reading && spoken == podcasts)
            return;
        savePosition();
        player.pause();
        changing = true;
        try {
            player.clearMediaItems();
            queue.clear();
            reading = false;
            lib.prefs.edit().remove("activeBook").apply();
            spoken = podcasts;
            lib.prefs.edit().putBoolean("spoken", spoken).apply();
            restoreQueue();
        } finally {
            changing = false;
        }
    }
    void reloadRestored() {
        changing = true;
        try {
            player.pause();
            player.clearMediaItems();
            queue.clear();
            spoken = lib.prefs.getBoolean("spoken", false);
            restoreQueue();
        } finally {
            changing = false;
        }
    }
    void restoreQueue() {
        String bookId = lib.prefs.getString("activeBook", "");
        if (!bookId.isEmpty()) {
            BookLibrary.Book book = new BookLibrary(lib).book(bookId);
            if (book != null)
                try {
                    playBook(book, book.position(), false);
                    return;
                } catch (org.json.JSONException ignored) {
                }
            lib.prefs.edit().remove("activeBook").apply();
        }
        reading = false;
        List<Track> list = stored(spoken);
        if (list.isEmpty())
            return;
        int at = Math.max(0, Math.min(list.size() - 1, lib.prefs.getInt(slot("current"), 0)));
        long pos = lib.prefs.getLong(slot("position"), 0);
        if (spoken) {
            String id = lib.prefs.getString("pod.currentId", list.get(at).id);
            list = playablePodcasts(list);
            if (list.isEmpty())
                return;
            at = Math.max(0, indexOf(list, id));
            String stored = lib.value("SELECT position FROM episodes WHERE id=?", list.get(at).id);
            if (!stored.isEmpty())
                pos = Long.parseLong(stored);
        }
        setQueue(list, at, pos, false);
    }
    List<Track> playablePodcasts(List<Track> all) {
        if (!lib.prefs.getBoolean("pod.downloadsOnly", false) && !lib.offline())
            return all;
        Set<String> ready = pods.copies();
        List<Track> list = new ArrayList<>();
        for (Track t : all)
            if (ready.contains(t.id))
                list.add(t);
        return list;
    }
    void playEpisode(Track t) {
        playEpisode(t, false);
    }
    void playEpisode(Track t, boolean downloadsOnly) {
        if ((downloadsOnly || lib.offline()) && !pods.ready(t.id))
            return;
        long resume = pods.episode(t.id).resumeMs;
        boolean same = spoken && current() != null && current().id.equals(t.id);
        if (same)
            resume = player.getCurrentPosition();
        lib.prefs.edit().putBoolean("pod.downloadsOnly", downloadsOnly).apply();
        switchQueue(true);
        enqueue(t, false);
        alignPodcasts(stored(true));
        int index = indexOf(queue, t.id);
        if (index < 0)
            return;
        if (!same)
            player.seekTo(index, resume);
        player.prepare();
        player.play();
    }
    // Keep the service timeline in the same order as the saved queue without rebuilding the current item.
    void alignPodcasts(List<Track> all) {
        if (!spoken)
            return;
        List<Track> wanted = playablePodcasts(all);
        Set<String> ids = new HashSet<>();
        for (Track t : wanted) ids.add(t.id);
        for (int i = queue.size() - 1; i >= 0; i--)
            if (!ids.contains(queue.get(i).id)) {
                queue.remove(i);
                player.removeMediaItem(i);
            }
        for (int i = 0; i < wanted.size(); i++) {
            Track t = wanted.get(i);
            if (i < queue.size() && queue.get(i).id.equals(t.id))
                continue;
            int from = indexOf(queue, t.id);
            if (from < 0) {
                queue.add(i, t);
                player.addMediaItem(i, mediaItem(t));
            } else {
                queue.add(i, queue.remove(from));
                player.moveMediaItem(from, i);
            }
        }
    }
    void savePodcasts(List<Track> tracks) {
        String id = spoken && current() != null ? current().id : lib.prefs.getString("pod.currentId", "");
        lib.prefs.edit()
            .putString("pod.queue", encodeQueue(tracks))
            .putInt("pod.current", Math.max(0, indexOf(tracks, id)))
            .apply();
        alignPodcasts(tracks);
    }
    void finishEpisode(String id) {
        if (id == null || !id.startsWith("pod:"))
            return;
        pods.remove(id, true);
        PodcastJobs.schedule(lib);
        lib.changed();
        timer.post(() -> {
            if (!spoken || !"1".equals(lib.value("SELECT played FROM episodes WHERE id=?", id)))
                return;
            if (current() != null && id.equals(current().id) && player.getPlaybackState() != Player.STATE_ENDED)
                return;
            List<Track> all = stored(true);
            if (all.removeIf(t -> t.id.equals(id)))
                savePodcasts(all);
        });
    }
    private final android.content.BroadcastReceiver downloadsChanged = new android.content.BroadcastReceiver() {
        public void onReceive(android.content.Context context, Intent intent) {
            reconcileDownloads();
            if (reading && (!player.getPlayWhenReady() || player.getPlaybackState() == Player.STATE_ENDED)
                && current() != null) {
                BookLibrary books = new BookLibrary(lib);
                BookLibrary.Book book = books.book(current().albumId);
                if (book != null
                    && "0".equals(lib.value("SELECT dirty FROM book_progress WHERE id=?", book.id()))
                    && (book.position() != lastBookPosition || book.finished() != lastBookFinished)) {
                    changing = true;
                    try {
                        player.pause();
                        seekBook(book.position());
                        lastBookPosition = book.position();
                        lastBookFinished = book.finished();
                    } finally {
                        changing = false;
                    }
                }
            }
            if (spoken && !player.getPlayWhenReady() && current() != null) {
                String pos = lib.value(
                    "SELECT position FROM episodes WHERE syncDirty=0 AND syncStamp>0 AND played=0 AND id=?",
                    current().id);
                if (!pos.isEmpty() && Math.abs(Long.parseLong(pos) - player.getCurrentPosition()) >= 1000)
                    player.seekTo(Long.parseLong(pos));
            }
        }
    };
    void reconcileDownloads() {
        Set<String> ready = pods.copies();
        Set<String> previous = lib.prefs.getStringSet("pod.wasDownloaded", Collections.emptySet());
        List<Track> tracks = stored(true);
        boolean edited = tracks.removeIf(t -> previous.contains(t.id) && !ready.contains(t.id));
        Set<String> queued = new HashSet<>();
        for (Track t : tracks) queued.add(t.id);
        if (!queued.containsAll(ready)) {
            try (android.database.Cursor c =
                     pods.db.rawQuery("SELECT id FROM episodes ORDER BY published ASC,rowid", null)) {
                while (c.moveToNext()) {
                    String id = c.getString(0);
                    if (!ready.contains(id) || !queued.add(id))
                        continue;
                    Track t = pods.episode(id);
                    tracks.add(t);
                    edited = true;
                }
            }
        }
        if (edited)
            savePodcasts(tracks);
        else if (!ready.equals(previous))
            alignPodcasts(tracks);
        if (!ready.equals(previous))
            lib.prefs.edit().putStringSet("pod.wasDownloaded", new HashSet<>(ready)).apply();
    }
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final Runnable bookmark = new Runnable() {
        public void run() {
            savePosition();
            timer.postDelayed(this, 30000);
        }
    };
    @Override
    public void onCreate() {
        super.onCreate();
        lib = Library.get(this);
        PlaybackRenderers renderers = new PlaybackRenderers(this, lib.prefs);
        recovery = renderers.recovery;
        player = new ExoPlayer.Builder(this, renderers)
                     .setSeekBackIncrementMs(PlaybackScrubber.SKIP_MS)
                     .setSeekForwardIncrementMs(PlaybackScrubber.SKIP_MS)
                     .setTrackSelector(recovery)
                     .setWakeMode(C.WAKE_MODE_LOCAL)
                     .setMediaSourceFactory(new DefaultMediaSourceFactory(() -> new TrackSource(lib))
                             .setLoadErrorHandlingPolicy(
                                 new androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(8)))
                     .build();
        recovery.attach(player);
        player.setAudioAttributes(AudioAttributes.DEFAULT, true);
        player.setHandleAudioBecomingNoisy(true);
        applyOffload();
        lib.prefs.registerOnSharedPreferenceChangeListener(gainChanged);
        session =
            new MediaSession.Builder(this, player)
                .setSessionActivity(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .build();
        addSession(session);
        pods = new Podcasts(lib);
        spoken = lib.prefs.getBoolean("spoken", false);
        restoreQueue();
        androidx.core.content.ContextCompat.registerReceiver(this, downloadsChanged,
            new android.content.IntentFilter("dev.mymedia.CHANGED"),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
        reconcileDownloads();
        listening = new Listening(lib, player, false);
        player.addListener(new Player.Listener() {
            public void onEvents(Player p, Player.Events events) {
                playingPodcast = spoken && p.isPlaying() && current() != null ? current().id : "";
            }
            public void onIsPlayingChanged(boolean playing) {
                timer.removeCallbacks(bookmark);
                if (playing && VideoService.active() != null)
                    VideoService.active().closeCurrent();
                if (playing)
                    timer.postDelayed(bookmark, 30000);
                savePosition();
            }
            public void onPositionDiscontinuity(Player.PositionInfo oldPosition, Player.PositionInfo newPosition, int reason) {
                if (!changing && oldPosition.mediaItem != null
                    && oldPosition.mediaItem.mediaId.startsWith("pod:") && newPosition.mediaItem != null
                    && !oldPosition.mediaItem.mediaId.equals(newPosition.mediaItem.mediaId)) {
                    if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                        finishEpisode(oldPosition.mediaItem.mediaId);
                        if (newPosition.mediaItem.mediaId.startsWith("pod:")) {
                            long resume = pods.episode(newPosition.mediaItem.mediaId).resumeMs;
                            if (resume > 0)
                                player.seekTo(resume);
                        }
                    } else
                        rememberEpisode(oldPosition.mediaItem.mediaId, oldPosition.positionMs);
                }
                savePosition();
            }
            public void onPlaybackStateChanged(int state) {
                if (reading && state == Player.STATE_ENDED)
                    savePosition();
                if (!changing && spoken && state == Player.STATE_ENDED && current() != null)
                    finishEpisode(current().id);
            }
            public void onMediaItemTransition(MediaItem item, int reason) {
                updateWakeMode();
                savePosition();
            }
        });
        updateWakeMode();

    }
    private void applyOffload() {
        boolean off = PlaybackRenderers.gainMode(lib.prefs) == ReplayGain.Mode.OFF;
        AudioOffloadPreferences preferences = new AudioOffloadPreferences.Builder()
            .setAudioOffloadMode(off ? AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
                                     : AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED)
            .setIsGaplessSupportRequired(true).build();
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
            .setAudioOffloadPreferences(preferences).build());
    }

    private final SharedPreferences.OnSharedPreferenceChangeListener gainChanged = (prefs, key) -> {
        if (!"replayGain".equals(key)) return;
        boolean prepared = player.getPlaybackState() == Player.STATE_READY
            || player.getPlaybackState() == Player.STATE_BUFFERING;
        if (prepared) player.stop();
        applyOffload();
        if (prepared) player.prepare();
    };

    private void updateWakeMode() {
        Track t = current();
        player.setWakeMode(t != null
                    && (t.remote() && !lib.readable(lib.saved(t.id))
                        || t.id.startsWith("pod:") && !pods.ready(t.id)
                        || reading && !lib.readable(new BookLibrary(lib).copy(t.id)))
                    && !lib.offline()
                ? C.WAKE_MODE_NETWORK
                : C.WAKE_MODE_LOCAL);
    }
    void play(List<Track> list, int index) {
        switchQueue(false);
        setQueue(list, index, 0, true);
    }
    private void setQueue(List<Track> list, int index, long pos, boolean play) {
        if (list.isEmpty())
            return;
        queue.clear();
        queue.addAll(list);
        List<MediaItem> items = new ArrayList<>();
        for (Track track : list) items.add(mediaItem(track));
        persistQueue();
        player.setPlayWhenReady(false);
        player.setMediaItems(items, Math.max(0, Math.min(items.size() - 1, index)), Math.max(0, pos));
        if (play) {
            player.prepare();
            player.play();
        }
        savePosition();
    }
    private MediaItem mediaItem(Track t) {
        Uri uri = t.id.startsWith("pod:")
            ? new Uri.Builder().scheme("mymedia").authority("podcast").appendPath(t.id).build()
            : t.remote() ? new Uri.Builder().scheme("mymedia").authority("track").appendPath(t.id).build()
                         : Uri.parse(t.uri);
        MediaMetadata.Builder md = new MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).setAlbumTitle(t.album);
        long knownDuration = t.id.startsWith("pod:") ? pods.durationSeconds(t.id) * 1000 : t.duration;
        if (knownDuration > 0)
            md.setDurationMs(knownDuration);
        return new MediaItem.Builder().setMediaId(t.id).setUri(uri).setMediaMetadata(md.build()).build();
    }
    private void persistQueue() {
        if (!reading && !spoken)
            lib.prefs.edit().putString("queue", encodeQueue(queue)).apply();
    }
    private static String encodeQueue(List<Track> tracks) {
        JSONArray saved = new JSONArray();
        for (Track track : tracks) {
            try {
                saved.put(track.json());
            } catch (JSONException invalid) {
                throw new IllegalStateException(invalid);
            }
        }
        return saved.toString();
    }
    private static int indexOf(List<Track> tracks, String id) {
        for (int i = 0; i < tracks.size(); i++)
            if (tracks.get(i).id.equals(id)) return i;
        return -1;
    }
    // Resolve both IDs at drop time in case an episode finished while dragging.
    void moveEpisode(String id, String neighbor, boolean after) {
        List<Track> tracks = stored(true);
        int from = indexOf(tracks, id), to = indexOf(tracks, neighbor);
        if (from < 0 || to < 0 || from == to) return;
        if (from < to) to--;
        if (after) to++;
        if (from == to) return;

        tracks.add(to, tracks.remove(from));
        savePodcasts(tracks);
    }
    void enqueue(Track t, boolean next) {
        boolean podcast = t.id.startsWith("pod:");
        if (podcast) {
            List<Track> all = stored(true);
            if (indexOf(all, t.id) >= 0)
                return;
            int at = next && current() != null ? indexOf(all, current().id) + 1 : all.size();
            all.add(at, t);
            savePodcasts(all);
            return;
        }
        if (spoken || reading) {
            List<Track> other = stored(false);
            int at =
                next ? Math.min(other.size(), Math.max(0, lib.prefs.getInt("current", 0) + 1)) : other.size();
            other.add(at, t);
            lib.prefs.edit().putString("queue", encodeQueue(other)).apply();
            return;
        }
        int at = next && !queue.isEmpty() ? player.getCurrentMediaItemIndex() + 1 : queue.size();
        queue.add(at, t);
        player.addMediaItem(at, mediaItem(t));
        persistQueue();
        savePosition();
    }
    void toggle() {
        if (player.isPlaying()
            || player.getPlayWhenReady() && player.getPlaybackState() == Player.STATE_BUFFERING)
            player.pause();
        else if (!queue.isEmpty()) {
            if (player.getPlaybackState() == Player.STATE_ENDED)
                player.seekTo(0, 0);
            player.prepare();
            player.play();
        }
    }
    Track current() {
        int i = player.getCurrentMediaItemIndex();
        return i >= 0 && i < queue.size() ? queue.get(i) : null;
    }
    void enforceOffline(Set<String> saved) {
        Track current = current();
        if (current == null)
            return;
        if (reading) {
            boolean play = player.getPlayWhenReady();
            savePosition();
            player.pause();
            player.stop();
            if (play && lib.readable(new BookLibrary(lib).copy(current.id))) {
                player.prepare();
                player.play();
            }
            return;
        }
        if (spoken) {
            // Keep the podcast queue intact when switching networks.
            boolean play = player.getPlayWhenReady();
            long pos = player.getCurrentPosition();
            savePosition();
            player.stop();
            if (pods.ready(current.id)) {
                player.seekTo(pos);
                if (play) {
                    player.prepare();
                    player.play();
                }
            } else
                player.pause();
            alignPodcasts(stored(true));
            return;
        }
        List<Track> keep = new ArrayList<>();
        for (Track t : queue)
            if (t.id.startsWith("pod:") ? pods.ready(t.id) : !t.remote() || saved.contains(t.id))
                keep.add(t);
        int index = keep.indexOf(current);
        boolean play = index >= 0 && player.getPlayWhenReady();
        long pos = index >= 0 ? player.getCurrentPosition() : 0;
        if (keep.isEmpty())
            clear();
        else
            setQueue(keep, Math.max(0, index), pos, play);
    }
    void clearMusicQueue() {
        if (spoken || reading)
            lib.prefs.edit().remove("queue").remove("current").remove("position").apply();
        else
            clear();
    }
    void clear() {
        player.stop();
        player.clearMediaItems();
        queue.clear();
        lib.prefs.edit().remove(slot("queue")).apply();
    }
    private void savePosition() {
        if (changing || current() == null || player.getCurrentMediaItem() == null
            || !current().id.equals(player.getCurrentMediaItem().mediaId))
            return;
        if (reading) {
            long pos = bookPosition();
            boolean done = player.getPlaybackState() == Player.STATE_ENDED
                || lastBookFinished && pos == lastBookPosition && !player.getPlayWhenReady();
            if (player.getPlaybackState() != Player.STATE_IDLE
                && (pos != lastBookPosition || done != lastBookFinished)) {
                new BookLibrary(lib).record(current().albumId, pos, done);
                lastBookPosition = pos;
                lastBookFinished = done;
            }
            return;
        }
        if (spoken && player.getDuration() > 0)
            pods.db.execSQL("UPDATE episodes SET total=? WHERE id=? AND total<>?",
                new Object[] {player.getDuration() / 1000, current().id, player.getDuration() / 1000});
        if (spoken && player.getPlaybackState() != Player.STATE_ENDED
            && player.getPlaybackState() != Player.STATE_IDLE)
            rememberEpisode(current().id, player.getCurrentPosition());
        SharedPreferences.Editor edit = lib.prefs.edit();
        if (spoken)
            edit.putString("pod.currentId", current().id);
        edit.putInt(slot("current"), player.getCurrentMediaItemIndex())
            .putLong(slot("position"), player.getCurrentPosition())
            .apply();
    }
    void rememberEpisode(String id, long ms) {
        pods.db.execSQL("UPDATE episodes SET position=? WHERE id=? AND played=0", new Object[] {ms, id});
    }
    @Override
    public IBinder onBind(Intent intent) {
        if ("local".equals(intent.getAction()))
            return new Local();
        return super.onBind(intent);
    }
    @Override
    public MediaSession onGetSession(MediaSession.ControllerInfo info) {
        return session;
    }
    @Override
    public void onDestroy() {
        playingPodcast = "";
        unregisterReceiver(downloadsChanged);
        timer.removeCallbacksAndMessages(null);
        savePosition();
        lib.prefs.unregisterOnSharedPreferenceChangeListener(gainChanged);
        listening.close();
        recovery.detach();
        player.release();
        session.release();
        super.onDestroy();
    }
}
