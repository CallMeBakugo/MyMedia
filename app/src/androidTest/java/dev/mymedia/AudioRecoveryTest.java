package dev.mymedia;

import static org.junit.Assert.*;

import android.content.Context;
import android.net.Uri;
import androidx.media3.common.*;
import androidx.media3.exoplayer.*;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public class AudioRecoveryTest {
    @Test public void advertisedDecoderFailureRetriesOnceAndRestoresPlatformOnNextTrack() throws Exception {
        var test = InstrumentationRegistry.getInstrumentation();
        Context context = test.getTargetContext();
        File tone = new File(context.getCacheDir(), "recovery-tone.flac");
        try (InputStream in = test.getContext().getAssets().open("tone.flac");
             OutputStream out = new FileOutputStream(tone)) {
            byte[] buf = new byte[4096];
            int count;
            while ((count = in.read(buf)) != -1) out.write(buf, 0, count);
        }

        CountDownLatch ended = new CountDownLatch(1);
        List<String> decoders = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger recoveries = new AtomicInteger();
        AtomicReference<PlaybackException> failure = new AtomicReference<>();
        AtomicReference<ExoPlayer> player = new AtomicReference<>();
        test.runOnMainSync(() -> {
            PlaybackRenderers renderers = new PlaybackRenderers(context, null) {
                @Override protected MediaCodecAdapter.Factory getCodecAdapterFactory() {
                    MediaCodecAdapter.Factory platform = super.getCodecAdapterFactory();
                    return config -> {
                        if (MimeTypes.AUDIO_FLAC.equals(config.format.sampleMimeType) && recoveries.get() == 0)
                            throw new IOException("Simulated platform audio initialization failure");
                        return platform.createAdapter(config);
                    };
                }
            };
            AudioRecovery recovery = renderers.recovery;
            ExoPlayer ex = new ExoPlayer.Builder(context, renderers).setTrackSelector(recovery).build();
            player.set(ex);
            recovery.attach(ex);
            ex.addAnalyticsListener(new AnalyticsListener() {
                @Override public void onAudioDecoderInitialized(EventTime event, String name, long start, long duration) {
                    decoders.add(name);
                }
            });
            ex.addListener(new Player.Listener() {
                @Override public void onPlayerError(PlaybackException error) {
                    if (recovery.handles(error)) recoveries.incrementAndGet();
                    else { failure.set(error); ended.countDown(); }
                }
                @Override public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_ENDED) ended.countDown();
                }
            });
            for (String id : new String[]{"first", "second"}) {
                ex.addMediaItem(new MediaItem.Builder().setMediaId(id).setUri(Uri.fromFile(tone)).build());
            }
            ex.prepare();
            ex.play();
        });
        try {
            assertTrue("Queue stalled", ended.await(15, TimeUnit.SECONDS));
            assertNull(failure.get());
            assertEquals(1, recoveries.get());
            assertTrue(decoders.toString(), decoders.size() >= 2);
            assertTrue(decoders.toString(), decoders.get(0).startsWith("ffmpeg"));
            assertFalse(decoders.toString(), decoders.get(decoders.size() - 1).startsWith("ffmpeg"));
        } finally {
            test.runOnMainSync(() -> player.get().release());
            tone.delete();
        }
    }
}
