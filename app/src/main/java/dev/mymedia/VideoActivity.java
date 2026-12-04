package dev.mymedia;

import android.app.*;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;
import java.util.*;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class VideoActivity extends Activity {
    private ExoPlayer player;
    private PlayerView view;
    private Uri file, subtitle;
    private boolean resume = true;
    public void onCreate(Bundle b) {
        super.onCreate(b);
        file = getIntent().getData();
        if (file == null || !"content".equals(file.getScheme())) {
            finish();
            return;
        }
        if (b != null) {
            subtitle = b.getParcelable("sub");
            resume = b.getBoolean("resume", true);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout frame = new FrameLayout(this);
        view = new PlayerView(this);
        frame.addView(view);
        view.setShowSubtitleButton(true);
        view.setShowNextButton(false);
        view.setShowPreviousButton(false);
        LinearLayout actions = new LinearLayout(this);
        Button back = new Button(this);
        back.setText("‹  Library");
        back.setOnClickListener(v -> finish());
        actions.addView(back);
        Button subs = new Button(this);
        subs.setText("Open subtitles");
        subs.setOnClickListener(v
            -> startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                8));
        actions.addView(subs);
        frame.addView(actions, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));
        view.setControllerVisibilityListener(
            (PlayerView.ControllerVisibilityListener) actions::setVisibility);
        GestureDetector gestures = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(android.view.MotionEvent e) {
                return true;
            }
            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                view.performClick();
                return true;
            }
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (player != null) {
                    long delta = e.getX() > view.getWidth() / 2f ? 10000 : -10000;
                    player.seekTo(Math.max(0, player.getCurrentPosition() + delta));
                }
                return true;
            }
        });
        view.setOnTouchListener((v, e) -> gestures.onTouchEvent(e));
        setContentView(frame);
        getWindow().getInsetsController().hide(WindowInsets.Type.systemBars());
        getWindow().getInsetsController().setSystemBarsBehavior(
            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);

    }
    protected void onStart() {
        super.onStart();
        if (file == null)
            return;
        player = new ExoPlayer.Builder(this).build();
        player.setAudioAttributes(new AudioAttributes.Builder()
                                      .setUsage(C.USAGE_MEDIA)
                                      .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                                      .build(),
            true);
        player.setHandleAudioBecomingNoisy(true);
        view.setPlayer(player);
        player.addListener(new Player.Listener() {
            public void onPlayerError(PlaybackException e) {
                new AlertDialog.Builder(VideoActivity.this)
                    .setTitle("Video playback failed")
                    .setMessage(e.getErrorCodeName())
                    .setPositiveButton("Close", (d, w) -> finish())
                    .show();
            }
        });
        load(getPreferences(0).getLong(file.toString(), 0));
    }
    private void load(long position) {
        MediaItem.Builder item = new MediaItem.Builder().setUri(file);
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
            item.setSubtitleConfigurations(
                Collections.singletonList(new MediaItem.SubtitleConfiguration.Builder(subtitle)
                        .setMimeType(type)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build()));
        }
        player.setMediaItem(item.build(), position);
        player.prepare();
        player.setPlayWhenReady(resume);
    }
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == 8 && result == RESULT_OK && data != null) {
            subtitle = data.getData();
            if (player != null)
                load(player.getCurrentPosition());
        }
    }
    protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putParcelable("sub", subtitle);
        b.putBoolean("resume", resume);
    }
    protected void onStop() {
        if (player != null) {
            resume = player.getPlayWhenReady();
            long position = player.getPlaybackState() == Player.STATE_ENDED ? 0 : player.getCurrentPosition();
            getPreferences(0).edit().putLong(file.toString(), position).apply();
            view.setPlayer(null);
            player.release();
            player = null;
        }
        super.onStop();
    }
}
