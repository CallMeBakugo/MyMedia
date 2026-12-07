package dev.mymedia;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.media3.common.Player;

final class PlaybackScrubber extends LinearLayout {
    private final Player player;
    private final MusicService book;
    private final SeekBar bar;
    private final TextView elapsed, duration;
    private boolean dragging;
    private String held;
    private final Runnable tick = this::update;

    PlaybackScrubber(Context context, Player player) {
        this(context, player, null);
    }
    PlaybackScrubber(Context context, Player player, MusicService book) {
        super(context);
        this.book = book;
        this.player = player;
        float density = getResources().getDisplayMetrics().density;
        int inset = Math.round(12 * density);
        setPadding(inset, 0, inset, 0);
        setMinimumHeight(Math.round(32 * density));
        setGravity(Gravity.CENTER_VERTICAL);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setBackgroundColor(0xd0101817);
        elapsed = clock(context);
        duration = clock(context);
        bar = new SeekBar(context);
        bar.setMax(10000);
        bar.setContentDescription("Playback position");
        addView(elapsed);
        addView(bar, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        addView(duration);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
                held = id();
            }
            public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                if (user && length() > 0) {
                    long target = length() * progress / bar.getMax();
                    showTime(target, length());
                    if (!dragging && player.isCurrentMediaItemSeekable())
                        seek(target);
                }
            }
            public void onStopTrackingTouch(SeekBar bar) {
                if (held.equals(id()) && player.isCurrentMediaItemSeekable() && length() > 0)
                    seek(length() * bar.getProgress() / bar.getMax());
                dragging = false;
                update();
            }
        });
    }
    private static TextView clock(Context context) {
        TextView text = new TextView(context);
        text.setTextSize(12);
        text.setTextColor(MainActivity.INK);
        text.setFontFeatureSettings("tnum");
        text.setSingleLine();
        text.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return text;
    }
    private long length() {
        return book == null ? player.getDuration() : book.bookDuration();
    }
    private void seek(long ms) {
        if (book == null)
            player.seekTo(ms);
        else
            book.seekBook(ms);
    }
    private String id() {
        if (book != null && book.current() != null)
            return book.current().albumId;
        return player.getCurrentMediaItem() == null ? "" : player.getCurrentMediaItem().mediaId;
    }
    private void showTime(long position, long total) {
        String left = MainActivity.time(position);
        String right = total > 0 ? MainActivity.time(total) : "—";
        if (!right.contentEquals(duration.getText())) {
            duration.setText(right);
            elapsed.setMinWidth((int) Math.ceil(elapsed.getPaint().measureText(right)));
        }
        if (!left.contentEquals(elapsed.getText()))
            elapsed.setText(left);
        bar.setStateDescription(total > 0 ? left + " of " + right : left + ", duration unknown");
    }
    private void update() {
        removeCallbacks(tick);
        if (!isShown() || !isAttachedToWindow())
            return;
        long total = length(), pos = book == null ? player.getCurrentPosition() : book.bookPosition();
        bar.setEnabled(total > 0 && player.isCurrentMediaItemSeekable());
        if (!dragging) {
            bar.setProgress(total > 0 ? (int) (bar.getMax() * pos / total) : 0);
            Long knownDuration = player.getMediaMetadata().durationMs;
            showTime(pos, total <= 0 && knownDuration != null ? knownDuration : total);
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
