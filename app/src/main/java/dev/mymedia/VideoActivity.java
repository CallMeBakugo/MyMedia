package dev.mymedia;
import android.app.*;
import android.content.*;
import android.graphics.Insets;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;
import java.util.UUID;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class VideoActivity extends Activity {
    private Palette palette;
    private PlayerView view;
    private ExoPlayer player;
    private VideoService service;
    private boolean bound, minimized;
    private PlaybackScrubber timeline;
    private FrameLayout frame;
    private String requestKey;
    private Uri pickedSubtitle;
    private final Player.Listener errors = new Player.Listener() {
        public void onPlayerError(PlaybackException e) {
            if (service != null && service.recovery.handles(e)) return;
            if (!isFinishing())
                new AlertDialog.Builder(VideoActivity.this)
                    .setTitle("Video playback failed")
                    .setMessage(e.getErrorCodeName())
                    .setPositiveButton("Close", (d, w) -> finish())
                    .show();
        }
    };
    private final ServiceConnection connection = new ServiceConnection() {
        public void onServiceConnected(ComponentName n, IBinder b) {
            service = ((VideoService.Local) b).service();
            try {
                service.open(getIntent(), requestKey);
                player = service.player;
                view.setPlayer(player);
                if (timeline != null)
                    frame.removeView(timeline);
                timeline = new PlaybackScrubber(VideoActivity.this, palette, player);
                frame.addView(timeline, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
                timeline.setVisibility(view.isControllerFullyVisible() ? View.GONE : View.VISIBLE);
                player.addListener(errors);
                if (pickedSubtitle != null) {
                    service.chooseSubtitle(pickedSubtitle);
                    pickedSubtitle = null;
                }
            } catch (Exception e) {
                Toast.makeText(VideoActivity.this, Downloads.message(e), Toast.LENGTH_LONG).show();
                finish();
            }
        }
        public void onServiceDisconnected(ComponentName n) {
            service = null;
            player = null;
            view.setPlayer(null);
        }
    };
    public void onCreate(Bundle b) {
        super.onCreate(b);
        palette = new Palette(this, Palette.Choice.read(Library.get(this).prefs));
        requestKey = b != null ? b.getString("requestKey") : getIntent().getStringExtra("requestKey");
        if (b != null && b.getString("id") != null)
            getIntent().putExtra("id", b.getString("id"));
        if (requestKey == null)
            requestKey = UUID.randomUUID().toString();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        frame = new FrameLayout(this);
        view = new PlayerView(this);
        frame.addView(view);
        view.setShowSubtitleButton(true);
        view.setShowNextButton(false);
        view.setShowPreviousButton(false);
        view.setShowRewindButton(true);
        view.setShowFastForwardButton(true);
        LinearLayout actions = new LinearLayout(this);
        Button back = new Button(this);
        back.setText("‹  Library");
        back.setOnClickListener(v -> minimize());
        actions.addView(back);
        Button subs = new Button(this);
        subs.setText("Open subtitles");
        subs.setOnClickListener(v
            -> startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                8));
        actions.addView(subs);
        int gutter = Math.round(12 * getResources().getDisplayMetrics().density);
        frame.setOnApplyWindowInsetsListener((v, insets) -> {
            // Keep the actions clear of the camera even when the status bar is hidden.
            Insets safe = insets.getInsetsIgnoringVisibility(
                WindowInsets.Type.displayCutout() | WindowInsets.Type.systemBars());
            actions.setPadding(safe.left + gutter, safe.top + gutter, safe.right + gutter, 0);
            return insets;
        });
        frame.addView(actions, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        view.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) visibility -> {
            actions.setVisibility(visibility);
            if (timeline != null)
                timeline.setVisibility(visibility == View.VISIBLE ? View.GONE : View.VISIBLE);
        });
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
                    player.seekTo(PlaybackScrubber.skipTarget(
                        player.getCurrentPosition(), player.getDuration(), e.getX() > view.getWidth() / 2f));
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

    private void minimize() {
        minimized = true;
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }
    @Override
    public void onBackPressed() {
        minimize();
    }
    protected void onStart() {
        super.onStart();
        Intent intent = new Intent(this, VideoService.class);
        if (getIntent().getData() != null) {
            intent.setClipData(ClipData.newRawUri("Video", getIntent().getData()));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        startService(intent);
        bound = bindService(intent.setAction("local"), connection, BIND_AUTO_CREATE);
    }
    protected void onStop() {
        if (player != null) {
            player.removeListener(errors);
            view.setPlayer(null);
        }
        if (isFinishing() && !minimized && service != null)
            service.close(requestKey);
        if (bound)
            unbindService(connection);
        bound = false;
        service = null;
        player = null;
        super.onStop();
    }
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == 8 && result == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            Intent hold = new Intent(this, VideoService.class).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            hold.setClipData(ClipData.newRawUri("Subtitle", uri));
            startService(hold);
            if (service != null)
                service.chooseSubtitle(uri);
            else
                pickedSubtitle = uri;
        }
    }
    protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putString("requestKey", requestKey);
        if (service != null && service.track != null)
            getIntent().putExtra("id", service.track.id);
        b.putString("id", getIntent().getStringExtra("id"));
    }
}
