package dev.mymedia;

import androidx.media3.common.C;
import androidx.media3.common.Metadata;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.container.MdtaMetadataEntry;
import androidx.media3.extractor.metadata.flac.VorbisComment;
import androidx.media3.extractor.metadata.id3.InternalFrame;
import androidx.media3.extractor.metadata.id3.TextInformationFrame;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class ReplayGain extends BaseAudioProcessor {
    enum Mode { OFF, TRACK, ALBUM }

    private float pendingGain = 1f;
    private float gain = 1f;

    void configureTags(Mode mode, Metadata metadata) {
        pendingGain = multiplier(mode, metadata);
    }

    static float multiplier(Mode mode, Metadata metadata) {
        if (mode == Mode.OFF || metadata == null) return 1f;
        Tags track = new Tags();
        Tags album = new Tags();
        for (int i = 0; i < metadata.length(); i++) {
            Metadata.Entry entry = metadata.get(i);
            String key;
            String value;
            if (entry instanceof VorbisComment tag) {
                key = tag.key;
                value = tag.value;
            } else if (entry instanceof TextInformationFrame tag && tag.id.equals("TXXX")
                       && tag.description != null && !tag.values.isEmpty()) {
                key = tag.description;
                value = tag.values.get(0);
            } else if (entry instanceof InternalFrame tag) {
                key = tag.description;
                value = tag.text;
            } else if (entry instanceof MdtaMetadataEntry tag
                       && tag.typeIndicator == MdtaMetadataEntry.TYPE_INDICATOR_STRING) {
                key = tag.key;
                value = new String(tag.value, StandardCharsets.UTF_8);
            } else {
                continue;
            }
            switch (key.trim().toUpperCase(Locale.ROOT)) {
                case "REPLAYGAIN_TRACK_GAIN" -> track.db = number(value);
                case "REPLAYGAIN_TRACK_PEAK" -> track.peak = number(value);
                case "REPLAYGAIN_ALBUM_GAIN" -> album.db = number(value);
                case "REPLAYGAIN_ALBUM_PEAK" -> album.peak = number(value);
                case "R128_TRACK_GAIN" -> track.r128 = number(value);
                case "R128_ALBUM_GAIN" -> album.r128 = number(value);
            }
        }
        Tags selected = mode == Mode.ALBUM && album.hasGain() ? album : track;
        if (!selected.hasGain()) return 1f;
        // R128 tags are Q7.8 dB relative to -23 LUFS. Classic ReplayGain targets -18 LUFS.
        double db = Double.isFinite(selected.db) ? selected.db : selected.r128 / 256 + 5;
        double level = Math.pow(10, Math.max(-60, Math.min(30, db)) / 20);
        double peak = selected.peak;
        if (selected == album && track.peak > 0 && !(peak > 0)) peak = track.peak;
        if (peak > 0) level = Math.min(level, 1 / peak);
        return (float) level;
    }

    private static final class Tags {
        double db = Double.NaN, r128 = Double.NaN, peak = Double.NaN;
        boolean hasGain() { return Double.isFinite(db) || Double.isFinite(r128); }
    }

    private static double number(String value) {
        String text = value.trim().toLowerCase(Locale.ROOT);
        if (text.endsWith("db")) text = text.substring(0, text.length() - 2).trim();
        try {
            double parsed = Double.parseDouble(text);
            return Double.isFinite(parsed) ? parsed : Double.NaN;
        } catch (NumberFormatException ignored) {
            return Double.NaN;
        }
    }

    @Override protected AudioFormat onConfigure(AudioFormat format) {
        return pendingGain != 1f && format.encoding == C.ENCODING_PCM_16BIT ? format : AudioFormat.NOT_SET;
    }

    // The audio sink drains the old track before flushing the next track's configuration.
    @Override protected void onFlush() { gain = pendingGain; }

    @Override public void queueInput(ByteBuffer input) {
        ByteBuffer output = replaceOutputBuffer(input.remaining());
        while (input.hasRemaining()) {
            int sample = Math.round(input.getShort() * gain);
            output.putShort((short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, sample)));
        }
        output.flip();
    }
}
