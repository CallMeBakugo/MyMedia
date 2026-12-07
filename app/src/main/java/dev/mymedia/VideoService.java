package dev.mymedia;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.Uri;
import android.os.*;
import android.widget.Toast;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.session.*;
import java.util.*;
import org.json.*;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class VideoService extends MediaSessionService {
    final class Local extends Binder {
        VideoService service() {
            return VideoService.this;
        }
    }
    ExoPlayer player;
    AudioRecovery recovery;
    private MediaSession session;
    private Listening timer;
    private static VideoService instance;
    static VideoService active() {
        return instance == null || instance.activeRequest.isEmpty() ? null : instance;
    }
    void closeCurrent() {
        close(activeRequest);
    }
    private String activeRequest = "";
    Track track;
    private Uri file, subtitle;
    private boolean preview, startedPlaying, finished, restoredAudio, resume;
    private Library lib;
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener accessChanged =
        (prefs, key) -> {
        if (track == null || key == null)
            return;
        if (key.equals("scope") && !track.id.startsWith("jf:" + lib.scope() + ":")) {
            close(activeRequest);
        } else if (file != null && "mymedia".equals(file.getScheme())
            && (key.equals("offline") || key.equals("videoLibraries:" + lib.scope()))
            && (lib.offline() || !lib.videoLibraries().contains(track.libraryId))) {
            long position = player.getCurrentPosition();
            resume = player.getPlayWhenReady();
            try {
                resolveVideo();
                load(position);
            } catch (Exception unavailable) {
                close(activeRequest);
            }
        }
    };
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable bookmark = new Runnable() {
        public void run() {
            if (player != null && player.isPlaying())
                saveWatch(false);
            handler.postDelayed(this, 15000);
        }
    };
    private void resolveVideo() throws Exception {
        boolean local = lib.readable(lib.saved(track.id));
        if ((preview || lib.offline() || !lib.videoLibraries().contains(track.libraryId)) && !local)
            throw new java.io.IOException("Downloaded video is unavailable.");
        if (local && !VideoCaptions.complete(lib, track.id))
            throw new java.io.IOException("The downloaded subtitle files are missing.");
        file = local ? Uri.parse(lib.saved(track.id))
                     : new Uri.Builder().scheme("mymedia").authority("video").appendPath(track.id).build();
    }

    public void onCreate() {
        super.onCreate();
        instance = this;
        lib = Library.get(this);
        setMediaNotificationProvider(
            new DefaultMediaNotificationProvider.Builder(this).setNotificationId(4802).build());
        PlaybackRenderers renderers = new PlaybackRenderers(this, null);
        recovery = renderers.recovery;
        player = new ExoPlayer.Builder(this, renderers)
                     .setSeekBackIncrementMs(PlaybackScrubber.SKIP_MS)
                     .setSeekForwardIncrementMs(PlaybackScrubber.SKIP_MS)
                     .setTrackSelector(recovery)
                     .setMediaSourceFactory(new DefaultMediaSourceFactory(() -> new TrackSource(lib)))
                     .build();
        recovery.attach(player);
        timer = new Listening(lib, player, true);
        player.setAudioAttributes(new AudioAttributes.Builder()
                                      .setUsage(C.USAGE_MEDIA)
                                      .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                                      .build(),
            true);
        player.setHandleAudioBecomingNoisy(true);

        session = new MediaSession.Builder(this, player).setId("video").build();
        addSession(session);
        lib.prefs.registerOnSharedPreferenceChangeListener(accessChanged);
        player.addListener(new Player.Listener() {
            public void onIsPlayingChanged(boolean playing) {
                if (playing)
                    startedPlaying = true;
                else if (!finished)
                    saveWatch(false);
            }
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_ENDED && !finished && track != null) {
                    finished = true;
                    saveWatch(true);
                    if (!preview && !track.seriesId.isEmpty())
                        handler.post(VideoService.this::nextEpisode);
                }
            }
            public void onTracksChanged(Tracks tracks) {
                if (track == null || tracks.isEmpty() || restoredAudio)
                    return;
                restoredAudio = true;
                if (preview && tracks.containsType(C.TRACK_TYPE_AUDIO)
                    && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO))
                    Toast
                        .makeText(VideoService.this, "This phone cannot decode the audio in this copy.",
                            Toast.LENGTH_LONG)
                        .show();
                int selected = lib.prefs.getInt("audio:" + track.id, -1), index = 0;
                for (Tracks.Group group : tracks.getGroups())
                    if (group.getType() == C.TRACK_TYPE_AUDIO) {
                        for (int i = 0; i < group.length; i++, index++)
                            if (index == selected && group.isTrackSupported(i)) {
                                player.setTrackSelectionParameters(player.getTrackSelectionParameters()
                                        .buildUpon()
                                        .setOverrideForType(
                                            new TrackSelectionOverride(group.getMediaTrackGroup(), i))
                                        .build());
                                return;
                            }
                    }
            }
        });
        handler.postDelayed(bookmark, 15000);
    }
    void open(Intent request, String key) throws Exception {
        if (key.equals(activeRequest))
            return;
        closePlayback();
        String id = request.getStringExtra("id");
        file = request.getData();
        preview = request.getBooleanExtra("preview", false);
        if (id != null) {
            if (!id.startsWith("jf:" + lib.scope() + ":"))
                throw new java.io.IOException("Video account changed.");
            track = lib.track(id);
            resolveVideo();
        } else if (file == null || !"content".equals(file.getScheme()))
            throw new java.io.IOException("Unavailable video.");
        activeRequest = key;
        resume = true;
        subtitle = null;
        restoredAudio = false;
        startedPlaying = false;
        finished = false;
        notificationTarget();
        load(track == null ? getSharedPreferences("VideoActivity", 0).getLong(file.toString(), 0)
                : preview  ? 0
                           : track.resumeMs);
    }
    Intent reopen() {
        Intent open = new Intent(this, VideoActivity.class)
                          .putExtra("requestKey", activeRequest)
                          .putExtra("preview", preview)
                          .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (track != null)
            open.putExtra("id", track.id);
        else
            open.setData(file);
        return open;
    }
    private void notificationTarget() {
        Intent open = reopen();
        session.setSessionActivity(PendingIntent.getActivity(
            this, 2, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
    }
    void chooseSubtitle(Uri uri) {
        subtitle = uri;
        resume = player.getPlayWhenReady();
        load(player.getCurrentPosition());
    }
    private void load(long position) {
        player.setWakeMode("mymedia".equals(file.getScheme()) ? C.WAKE_MODE_NETWORK : C.WAKE_MODE_LOCAL);
        String title = track == null ? PhoneFolders.name(this, file) : track.episodeName();
        MediaItem.Builder item =
            new MediaItem.Builder()
                .setMediaId(preview     ? "preview"
                        : track == null ? "Local video|" + file
                                        : (track.seriesId.isEmpty() ? "Movies|" : "TV shows|") + track.id)
                .setUri(file)
                .setMediaMetadata(new MediaMetadata.Builder()
                        .setTitle(title)
                        .setArtist(track == null ? "" : track.series)
                        .build());
        List<MediaItem.SubtitleConfiguration> configs = new ArrayList<>();
        if (track != null && subtitle == null) {
            boolean local = "content".equals(file.getScheme());
            JSONArray caps = local ? VideoCaptions.saved(lib, track.id) : track.captions;
            for (int i = 0; i < caps.length(); i++) {
                JSONObject cap = caps.optJSONObject(i);
                Uri uri = local ? Uri.fromFile(VideoCaptions.file(lib, track.id, cap))
                                : new Uri.Builder()
                                      .scheme("mymedia")
                                      .authority("caption")
                                      .appendPath(track.id)
                                      .appendQueryParameter("source", cap.optString("source"))
                                      .appendQueryParameter("index", cap.optString("index"))
                                      .build();
                configs.add(new MediaItem.SubtitleConfiguration.Builder(uri)
                        .setMimeType(MimeTypes.TEXT_VTT)
                        .setLanguage(cap.optString("language"))
                        .setLabel(cap.optString("label"))
                        .setSelectionFlags(local && i == 0 ? C.SELECTION_FLAG_DEFAULT : 0)
                        .build());
            }
        }
        if (subtitle != null) {
            String name = subtitle.getLastPathSegment();
            String type = getContentResolver().getType(subtitle);
            if (name != null) {
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".vtt"))
                    type = MimeTypes.TEXT_VTT;
                else if (lower.endsWith(".ass") || lower.endsWith(".ssa"))
                    type = MimeTypes.TEXT_SSA;
                else if (lower.endsWith(".srt"))
                    type = MimeTypes.APPLICATION_SUBRIP;
            }
            if (type == null || type.equals("text/plain") || type.equals("application/octet-stream"))
                type = MimeTypes.APPLICATION_SUBRIP;
            configs.add(new MediaItem.SubtitleConfiguration.Builder(subtitle)
                    .setMimeType(type)
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build());
        }
        item.setSubtitleConfigurations(configs);
        player.setMediaItem(item.build(), position);
        player.prepare();
        player.setPlayWhenReady(resume);
    }
    private void saveAudio() {
        if (track == null || player == null)
            return;
        int index = 0;
        for (Tracks.Group group : player.getCurrentTracks().getGroups())
            if (group.getType() == C.TRACK_TYPE_AUDIO) {
                for (int i = 0; i < group.length; i++, index++)
                    if (group.isTrackSelected(i)) {
                        lib.prefs.edit().putInt("audio:" + track.id, index).apply();
                        return;
                    }
            }
    }
    private void saveWatch(boolean ended) {
        if (track == null || preview || player == null || !startedPlaying || (!ended && finished))
            return;
        long pos = player.getCurrentPosition();
        if (!ended && pos == track.resumeMs)
            return;
        WatchSync.record(lib, track, pos, ended);
    }
    private void nextEpisode() {
        if (player == null || track == null || !finished)
            return;
        List<Track> candidates = lib.remoteTracks(true);
        candidates.sort(TravelLibrary.ORDER);
        for (Track next : candidates)
            if (next.video && next.seriesId.equals(track.seriesId)
                && TravelLibrary.ORDER.compare(next, track) > 0 && !next.watched
                && lib.readable(lib.saved(next.id)) && VideoCaptions.complete(lib, next.id)) {
                saveAudio();
                track = next;
                subtitle = null;
                restoredAudio = false;
                startedPlaying = false;
                finished = false;
                resume = true;
                try {
                    resolveVideo();
                    notificationTarget();
                    load(next.resumeMs);
                } catch (Exception e) {
                    Toast.makeText(this, Downloads.message(e), Toast.LENGTH_LONG).show();
                }
                return;
            }
    }

    private void closePlayback() {
        if (activeRequest.isEmpty())
            return;
        saveAudio();
        saveWatch(false);
        if (track == null && file != null)
            getSharedPreferences("VideoActivity", 0)
                .edit()
                .putLong(file.toString(),
                    player.getPlaybackState() == Player.STATE_ENDED ? 0 : player.getCurrentPosition())
                .apply();
        startedPlaying = false;
        player.stop();
        player.clearMediaItems();
        activeRequest = "";
        track = null;
        file = null;
    }
    void close(String key) {
        if (activeRequest.isEmpty() || key.equals(activeRequest)) {
            closePlayback();
            stopSelf();
        }
    }
    @Override
    public IBinder onBind(Intent intent) {
        return "local".equals(intent.getAction()) ? new Local() : super.onBind(intent);
    }
    @Override
    public MediaSession onGetSession(MediaSession.ControllerInfo controller) {
        return session;
    }
    @Override
    public void onDestroy() {
        instance = null;
        lib.prefs.unregisterOnSharedPreferenceChangeListener(accessChanged);
        handler.removeCallbacksAndMessages(null);
        closePlayback();
        timer.close();
        session.release();
        recovery.detach();
        player.release();
        super.onDestroy();
    }
}
