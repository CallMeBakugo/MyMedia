package dev.mymedia;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import java.util.ArrayList;
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil.DecoderQueryException;
import androidx.media3.common.*;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.audio.*;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
class PlaybackRenderers extends DefaultRenderersFactory {
    final AudioRecovery recovery;
    private final SharedPreferences musicPrefs;

    PlaybackRenderers(Context context, SharedPreferences musicPrefs) {
        super(context);
        this.musicPrefs = musicPrefs;
        recovery = new AudioRecovery(context);
        setEnableDecoderFallback(true);
    }

    @Override protected void buildAudioRenderers(Context context, int extensionMode, MediaCodecSelector codecs,
            boolean decoderFallback, AudioSink sink, Handler handler, AudioRendererEventListener listener,
            ArrayList<Renderer> renderers) {
        renderers.add(new MediaCodecAudioRenderer(context, getCodecAdapterFactory(), codecs, decoderFallback,
                handler, listener, sink) {
            @Override protected int supportsFormat(MediaCodecSelector selector, Format format)
                    throws DecoderQueryException {
                if (recovery.useSoftwareFor(format))
                    return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE);
                return super.supportsFormat(selector, format);
            }
        });
        renderers.add(new FfmpegAudioRenderer(handler, listener, sink));
    }

    static ReplayGain.Mode gainMode(SharedPreferences prefs) {
        return switch (prefs.getString("replayGain", "OFF")) {
            case "TRACK" -> ReplayGain.Mode.TRACK;
            case "ALBUM" -> ReplayGain.Mode.ALBUM;
            default -> ReplayGain.Mode.OFF;
        };
    }

    @Override protected AudioSink buildAudioSink(Context context, boolean floatOutput, boolean playbackParams) {
        if (musicPrefs == null) return super.buildAudioSink(context, floatOutput, playbackParams);
        ReplayGain gain = new ReplayGain();
        DefaultAudioSink sink = new DefaultAudioSink.Builder(context)
            .setEnableAudioTrackPlaybackParams(playbackParams)
            .setAudioProcessors(new AudioProcessor[]{gain}).build();
        return new ForwardingAudioSink(sink) {
            @Override public void configure(Format format, int bufferSize, int[] channels)
                    throws ConfigurationException {
                gain.configureTags(gainMode(musicPrefs), format.metadata);
                super.configure(format, bufferSize, channels);
            }
            // Encoded passthrough bypasses PCM effects. Ask the renderer for decoded audio in gain mode.
            @Override public int getFormatSupport(Format format) {
                if (gainMode(musicPrefs) != ReplayGain.Mode.OFF && !MimeTypes.AUDIO_RAW.equals(format.sampleMimeType))
                    return AudioSink.SINK_FORMAT_UNSUPPORTED;
                return super.getFormatSupport(format);
            }
            @Override public boolean supportsFormat(Format format) {
                return getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED;
            }
        };
    }
}
