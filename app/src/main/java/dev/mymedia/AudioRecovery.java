package dev.mymedia;

import android.os.Handler;
import android.content.Context;
import androidx.media3.common.*;
import androidx.media3.decoder.ffmpeg.FfmpegLibrary;
import androidx.media3.exoplayer.*;
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;

/** One software retry if a platform audio decoder advertises support but fails on the actual stream. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class AudioRecovery extends DefaultTrackSelector implements Player.Listener {
    private ExoPlayer player;
    private Handler handler;
    private volatile String failedMime;
    private PlaybackException retrying;

    AudioRecovery(Context context) { super(context); }

    void attach(ExoPlayer player) {
        this.player = player;
        handler = new Handler(player.getApplicationLooper());
        player.addListener(this);
    }

    boolean useSoftwareFor(Format format) {
        String mime = failedMime;
        return mime != null && mime.equals(format.sampleMimeType);
    }

    boolean handles(PlaybackException error) { return retrying == error; }

    @Override public void onPlayerError(PlaybackException error) {
        if (failedMime != null || !(error instanceof ExoPlaybackException ex)
            || ex.type != ExoPlaybackException.TYPE_RENDERER || ex.rendererIndex < 0
            || !(player.getRenderer(ex.rendererIndex) instanceof MediaCodecAudioRenderer)
            || (error.errorCode != PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                && error.errorCode != PlaybackException.ERROR_CODE_DECODING_FAILED)
            || ex.rendererFormat == null || ex.rendererFormat.cryptoType != C.CRYPTO_TYPE_NONE
            || ex.rendererFormat.sampleMimeType == null || !FfmpegLibrary.supportsFormat(ex.rendererFormat.sampleMimeType))
            return;
        retrying = error;
        handler.post(() -> {
            if (retrying != error || player.getPlayerError() != error || player.getCurrentMediaItem() == null) return;
            failedMime = ex.rendererFormat.sampleMimeType;
            invalidate();
            player.prepare();
        });
    }

    @Override public void onMediaItemTransition(MediaItem item, int reason) {
        retrying = null;
        if (failedMime != null) {
            failedMime = null;
            invalidate();
        }
    }

    void detach() {
        handler.removeCallbacksAndMessages(null);
        player.removeListener(this);
    }
}
