package dev.mymedia;

import static org.junit.Assert.*;

import androidx.media3.common.*;
import androidx.media3.common.audio.AudioProcessor.AudioFormat;
import androidx.media3.decoder.ffmpeg.FfmpegLibrary;
import androidx.media3.extractor.metadata.vorbis.VorbisComment;
import androidx.media3.extractor.metadata.id3.TextInformationFrame;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.nio.*;
import java.util.Collections;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public class AudioPlaybackTest {
    @Test public void softwareDecodersLoad() {
        assertTrue(FfmpegLibrary.isAvailable());
        for (String mime : new String[]{MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_AC3,
                MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_TRUEHD, MimeTypes.AUDIO_ALAC}) {
            assertTrue(mime, FfmpegLibrary.supportsFormat(mime));
        }
        assertFalse(FfmpegLibrary.supportsFormat(MimeTypes.VIDEO_H264));
    }

    @Test public void trackAlbumPeakAndUntagged() {
        Metadata tags = new Metadata(
            new TextInformationFrame("TXXX", "ReplayGain_Track_Gain", Collections.singletonList("-6.0206 dB")),
            new VorbisComment("REPLAYGAIN_ALBUM_GAIN", "+12.00 dB"),
            new VorbisComment("REPLAYGAIN_ALBUM_PEAK", "0.80"));
        assertEquals(.5f, ReplayGain.multiplier(ReplayGain.Mode.TRACK, tags), .0001f);
        assertEquals(1.25f, ReplayGain.multiplier(ReplayGain.Mode.ALBUM, tags), .0001f);
        assertEquals(1f, ReplayGain.multiplier(ReplayGain.Mode.OFF, tags), 0f);
        assertEquals(1f, ReplayGain.multiplier(ReplayGain.Mode.TRACK, null), 0f);
        Metadata r128 = new Metadata(new VorbisComment("R128_TRACK_GAIN", "-1280"));
        assertEquals(1f, ReplayGain.multiplier(ReplayGain.Mode.ALBUM, r128), .0001f);
        Metadata invalid = new Metadata(new VorbisComment("REPLAYGAIN_TRACK_GAIN", "NaN"));
        assertEquals(1f, ReplayGain.multiplier(ReplayGain.Mode.TRACK, invalid), 0f);
    }

    @Test public void nextTrackGainStartsOnlyAfterFlush() throws Exception {
        ReplayGain processor = new ReplayGain();
        AudioFormat pcm = new AudioFormat(48000, 1, C.ENCODING_PCM_16BIT);
        processor.configureTags(ReplayGain.Mode.TRACK, new Metadata(new VorbisComment("REPLAYGAIN_TRACK_GAIN", "-6.0206")));
        processor.configure(pcm);
        processor.flush();
        processor.configureTags(ReplayGain.Mode.TRACK, new Metadata(new VorbisComment("REPLAYGAIN_TRACK_GAIN", "+6.0206")));
        processor.configure(pcm);
        assertEquals(4000, sample(processor, 8000));
        processor.flush();
        assertEquals(16000, sample(processor, 8000));
        assertEquals(Short.MAX_VALUE, sample(processor, 32000));
        assertEquals(Short.MIN_VALUE, sample(processor, -32000));
        processor.configureTags(ReplayGain.Mode.TRACK, null);
        assertEquals(AudioFormat.NOT_SET, processor.configure(pcm));
    }

    private static short sample(ReplayGain processor, int sample) {
        ByteBuffer input = ByteBuffer.allocateDirect(2).order(ByteOrder.nativeOrder());
        input.putShort((short) sample).flip();
        processor.queueInput(input);
        return processor.getOutput().getShort();
    }
}
