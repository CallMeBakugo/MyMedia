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
        try {
            JSONArray saved = new JSONArray(lib.prefs.getString("queue", "[]"));
            List<Track> list = new ArrayList<>();
            for (int i = 0; i < saved.length(); i++) list.add(Track.from(saved.getJSONObject(i)));
            int index = lib.prefs.getInt("current", 0);
            long pos = lib.prefs.getLong("position", 0);
            if (!list.isEmpty())
                setQueue(list, index, pos, false);
        } catch (Exception ignored) {
        }
        player.addListener(new Player.Listener() {
            public void onIsPlayingChanged(boolean playing) {
                timer.removeCallbacks(bookmark);
                if (playing) timer.postDelayed(bookmark, 30000);
                savePosition();
            }
            public void onPositionDiscontinuity(Player.PositionInfo oldPosition, Player.PositionInfo newPosition, int reason) {
                savePosition();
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
        player.setWakeMode(t != null && t.remote() && !lib.readable(lib.saved(t.id)) && !lib.offline()
                ? C.WAKE_MODE_NETWORK
                : C.WAKE_MODE_LOCAL);
    }
    void play(List<Track> list, int index) {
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
        Uri uri = t.remote() ? new Uri.Builder().scheme("mymedia").authority("track").appendPath(t.id).build()
                             : Uri.parse(t.uri);
        MediaMetadata md =
            new MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).setAlbumTitle(t.album).build();
        return new MediaItem.Builder().setMediaId(t.id).setUri(uri).setMediaMetadata(md).build();
    }
    private void persistQueue() {
        JSONArray saved = new JSONArray();
        for (Track track : queue) {
            try {
                saved.put(track.json());
            } catch (JSONException invalid) {
                throw new IllegalStateException(invalid);
            }
        }
        lib.prefs.edit().putString("queue", saved.toString()).apply();
    }
    void enqueue(Track t, boolean next) {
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
        List<Track> keep = new ArrayList<>();
        for (Track t : queue)
            if (!t.remote() || saved.contains(t.id))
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
        lib.prefs.edit().remove("queue").apply();
    }
    private void savePosition() {
        if (current() != null)
            lib.prefs.edit()
                .putInt("current", player.getCurrentMediaItemIndex())
                .putLong("position", player.getCurrentPosition())
                .apply();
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
        timer.removeCallbacks(bookmark);
        savePosition();
        lib.prefs.unregisterOnSharedPreferenceChangeListener(gainChanged);
        recovery.detach();
        player.release();
        session.release();
        super.onDestroy();
    }
}
