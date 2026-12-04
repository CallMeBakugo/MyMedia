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
    boolean spoken, changing;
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
        if (spoken == podcasts)
            return;
        savePosition();
        player.pause();
        changing = true;
        try {
            player.clearMediaItems();
            queue.clear();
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
        List<Track> list = stored(spoken);
        if (!list.isEmpty())
            setQueue(
                list, lib.prefs.getInt(slot("current"), 0), lib.prefs.getLong(slot("position"), 0), false);
    }
    void playEpisode(Track t) {
        long resume = pods.episode(t.id).resumeMs;
        switchQueue(true);
        int index = 0;
        while (index < queue.size() && !queue.get(index).id.equals(t.id)) index++;
        if (index == queue.size())
            enqueue(t, false);
        player.seekTo(index, resume);
        player.prepare();
        player.play();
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
            for (int i = 0; i < queue.size(); i++) {
                if (queue.get(i).id.equals(id)
                    && (i != player.getCurrentMediaItemIndex()
                        || player.getPlaybackState() == Player.STATE_ENDED)) {
                    queue.remove(i);
                    player.removeMediaItem(i);
                    persistQueue();
                    savePosition();
                    break;
                }
            }
        });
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
        listening = new Listening(lib, player, false);
        player.addListener(new Player.Listener() {
            public void onIsPlayingChanged(boolean playing) {
                timer.removeCallbacks(bookmark);
                if (playing) timer.postDelayed(bookmark, 30000);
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
                        || t.id.startsWith("pod:") && !pods.ready(t.id))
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
        MediaMetadata md =
            new MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).setAlbumTitle(t.album).build();
        return new MediaItem.Builder().setMediaId(t.id).setUri(uri).setMediaMetadata(md).build();
    }
    private void persistQueue() {
        lib.prefs.edit().putString(slot("queue"), encodeQueue(queue)).apply();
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
        List<Track> tracks = spoken ? queue : stored(true);
        int from = indexOf(tracks, id), to = indexOf(tracks, neighbor);
        if (from < 0 || to < 0 || from == to) return;
        if (from < to) to--;
        if (after) to++;
        if (from == to) return;

        int currentIndex = spoken ? player.getCurrentMediaItemIndex() : lib.prefs.getInt("pod.current", 0);
        Track selected = tracks.get(Math.max(0, Math.min(currentIndex, tracks.size() - 1)));
        tracks.add(to, tracks.remove(from));
        if (spoken) player.moveMediaItem(from, to);
        SharedPreferences.Editor change = lib.prefs.edit().putString("pod.queue", encodeQueue(tracks))
            .putInt("pod.current", tracks.indexOf(selected));
        if (spoken) change.putLong("pod.position", player.getCurrentPosition());
        change.apply();
    }
    void enqueue(Track t, boolean next) {
        boolean podcast = t.id.startsWith("pod:");
        if (podcast != spoken) {
            List<Track> other = stored(podcast);
            if (podcast && other.stream().anyMatch(x -> x.id.equals(t.id)))
                return;
            String prefix = podcast ? "pod." : "";
            int idx = Math.min(other.size(), Math.max(0, lib.prefs.getInt(prefix + "current", 0) + 1));
            other.add(next ? idx : other.size(), t);
            lib.prefs.edit().putString(prefix + "queue", encodeQueue(other)).apply();
            return;
        }
        if (podcast && queue.stream().anyMatch(x -> x.id.equals(t.id)))
            return;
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
        if (spoken && player.getPlaybackState() != Player.STATE_ENDED)
            rememberEpisode(current().id, player.getCurrentPosition());
        lib.prefs.edit()
            .putInt(slot("current"), player.getCurrentMediaItemIndex())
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
