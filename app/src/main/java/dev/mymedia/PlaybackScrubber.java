package dev.mymedia;

import android.content.Context;
import android.view.View;
import android.widget.SeekBar;
import androidx.media3.common.Player;

final class PlaybackScrubber extends SeekBar {
    private final Player player;
    private boolean dragging;
    private String held;
    private final Runnable tick = this::update;
    PlaybackScrubber(Context context, Player player) {
        super(context);
        this.player = player;
        setMax(10000);
        setContentDescription("Playback position");
        setOnSeekBarChangeListener(new OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
                held = id();
            }
            public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                if (user && !dragging)
                    seek(progress);
            }
            public void onStopTrackingTouch(SeekBar bar) {
                if (held.equals(id()))
                    seek(getProgress());
                dragging = false;
                update();
            }
        });
    }
    private String id() {
        return player.getCurrentMediaItem() == null ? "" : player.getCurrentMediaItem().mediaId;
    }
    private void seek(int value) {
        if (player.isCurrentMediaItemSeekable() && player.getDuration() > 0)
            player.seekTo(player.getDuration() * value / getMax());
    }
    private void update() {
        removeCallbacks(tick);
        if (!isShown() || !isAttachedToWindow())
            return;
        long total = player.getDuration(), pos = player.getCurrentPosition();
        setEnabled(total > 0 && player.isCurrentMediaItemSeekable());
        if (!dragging) {
            setProgress(total > 0 ? (int) (getMax() * pos / total) : 0);
            setStateDescription(MainActivity.time(pos) + " of " + MainActivity.time(total));
        }
        postDelayed(tick, player.isPlaying() ? 500 : 1000);
    }
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        post(tick);
    }
    protected void onVisibilityChanged(View v, int visibility) {
        super.onVisibilityChanged(v, visibility);
        if (tick != null && visibility == VISIBLE)
            post(tick);
    }
    protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }
}
