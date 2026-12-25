package dev.mymedia;

import android.app.AlertDialog;
import android.content.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import androidx.media3.common.Player;
import androidx.recyclerview.widget.*;
import java.util.*;

final class PodcastQueue {
    private final MainActivity a;
    private final MusicService music;
    private final List<Track> rows = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private final RecyclerView list;
    private final TextView empty;
    private final ItemTouchHelper drag;
    private AlertDialog dialog;
    private boolean embedded;
    private boolean listening;
    void embed(LinearLayout parent) {
        embedded = true;
        parent.addView(empty);
        a.stretch(parent, list);
        list.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {
                listen();
            }
            public void onViewDetachedFromWindow(View v) {
                stop();
            }
        });
        listen();
    }
    private void listen() {
        if (!listening) {
            music.player.addListener(playback);
            music.lib.prefs.registerOnSharedPreferenceChangeListener(saved);
            listening = true;
        }
        refresh();
    }
    private void stop() {
        if (!listening)
            return;
        music.player.removeListener(playback);
        music.lib.prefs.unregisterOnSharedPreferenceChangeListener(saved);
        list.removeCallbacks(refresh);
        listening = false;
    }
    private String moving, neighbor;
    private boolean after, cancelled;
    private final Player.Listener playback = new Player.Listener() {
        @Override public void onEvents(Player p, Player.Events events) {
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_IS_PLAYING_CHANGED)) scheduleRefresh();
        }
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener saved = (prefs, key) -> {
        if ("pod.queue".equals(key)) scheduleRefresh();
    };
    private final Runnable refresh = this::refresh;
    PodcastQueue(MainActivity a) {
        this.a = a;
        music = a.music;
        empty = a.label("Your podcast queue is empty.", 16, a.palette.secondary, false);
        list = new RecyclerView(a) {
            private Row pressed;
            private float startY;
            private final int slop = ViewConfiguration.get(a).getScaledTouchSlop();
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        View cell = findChildViewUnder(event.getX(), event.getY());
                        Row row = cell == null ? null : (Row)getChildViewHolder(cell);
                        pressed = null;
                        if (row != null && rows.size() > 1) {
                            float x = event.getX() - cell.getX(), y = event.getY() - cell.getY();
                            if (x >= row.handle.getLeft() && x < row.handle.getRight()
                                && y >= row.handle.getTop() && y < row.handle.getBottom()) pressed = row;
                        }
                        startY = event.getY();
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        if (pressed != null && Math.abs(event.getY() - startY) > slop) {
                            drag.startDrag(pressed);
                            pressed = null;
                        }
                    }
                    case MotionEvent.ACTION_CANCEL -> {
                        cancelled = true;
                        pressed = null;
                    }
                    case MotionEvent.ACTION_UP -> pressed = null;
                }
                return super.dispatchTouchEvent(event);
            }
        };
        list.setLayoutManager(new LinearLayoutManager(a));
        list.setAdapter(adapter);
        drag = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
            @Override public boolean isLongPressDragEnabled() { return false; }
            @Override public RecyclerView.ViewHolder chooseDropTarget(RecyclerView.ViewHolder item,
                    List<RecyclerView.ViewHolder> targets, int x, int y) {
                int middle = y + item.itemView.getHeight() / 2;
                boolean down = y > item.itemView.getTop();
                RecyclerView.ViewHolder best = null;
                for (RecyclerView.ViewHolder target : targets) {
                    int threshold = down ? target.itemView.getTop() + target.itemView.getHeight() / 4
                        : target.itemView.getBottom() - target.itemView.getHeight() / 4;
                    boolean later = target.getBindingAdapterPosition() > item.getBindingAdapterPosition();
                    if (down == later && (down ? middle >= threshold : middle <= threshold)
                        && (best == null || (down ? target.itemView.getTop() > best.itemView.getTop()
                            : target.itemView.getTop() < best.itemView.getTop()))) best = target;
                }
                return best;
            }
            @Override public void onSwiped(RecyclerView.ViewHolder item, int direction) {}
            @Override public boolean onMove(RecyclerView parent, RecyclerView.ViewHolder item,
                                             RecyclerView.ViewHolder target) {
                int from = item.getBindingAdapterPosition(), to = target.getBindingAdapterPosition();
                if (from < 0 || to < 0 || from == to) return false;
                neighbor = rows.get(to).id;
                after = from < to;
                rows.add(to, rows.remove(from));
                adapter.notifyItemMoved(from, to);
                return true;
            }
            @Override public void clearView(RecyclerView parent, RecyclerView.ViewHolder item) {
                super.clearView(parent, item);
                item.itemView.setBackground(a.selectableBackground());
            }
            @Override public void onSelectedChanged(RecyclerView.ViewHolder item, int state) {
                super.onSelectedChanged(item, state);
                if (state == ItemTouchHelper.ACTION_STATE_DRAG) {
                    item.itemView.setBackground(a.shape(a.palette.card, 12));
                    moving = ((Row)item).track.id;
                    neighbor = null;
                    cancelled = false;
                } else if (state == ItemTouchHelper.ACTION_STATE_IDLE && moving != null) {
                    if (!cancelled && neighbor != null) music.moveEpisode(moving, neighbor, after);
                    moving = null;
                    scheduleRefresh();
                }
            }
        });
        drag.attachToRecyclerView(list);
    }
    void show() {
        LinearLayout panel = a.col();
        a.pad(panel, 16, 8);
        panel.addView(empty);
        panel.addView(list);
        dialog = new AlertDialog.Builder(a).setTitle("Podcast queue").setView(panel)
            .setNegativeButton("Close", null).create();
        dialog.setOnDismissListener(d -> stop());
        dialog.show();
        listen();
    }
    private void scheduleRefresh() {
        if (listening && moving == null) {
            list.removeCallbacks(refresh);
            list.post(refresh);
        }
    }
    private void refresh() {
        if (moving != null || !listening)
            return;
        rows.clear();
        rows.addAll(music.stored(true));
        if (embedded) {
            Set<String> ready = music.pods.copies();
            rows.removeIf(t -> !ready.contains(t.id));
            empty.setText("No downloaded episodes.");
        }
        empty.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
        list.setVisibility(rows.isEmpty() ? View.GONE : View.VISIBLE);
        adapter.notifyDataSetChanged();
    }
    private final class Row extends RecyclerView.ViewHolder {
        Track track;
        final TextView title, subtitle;
        final ImageButton handle;
        Row(LinearLayout row) {
            super(row);
            row.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
            a.pad(row, 4, 6);
            row.setMinimumHeight(a.dp(60));
            row.setBackground(a.selectableBackground());
            LinearLayout words = a.col();
            a.weight(row, words);
            title = a.label("", 16, a.palette.text, true);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(title);
            subtitle = a.label("", 13, a.palette.secondary, false);
            words.addView(subtitle);
            if (embedded)
                a.headerAction(row, R.drawable.nav_more, "Episode options", () -> a.hub.episode(track.id));
            handle = new ImageButton(a);
            handle.setImageResource(R.drawable.queue_handle);
            handle.setColorFilter(a.palette.secondary);
            handle.setBackground(a.selectableBackground());
            row.addView(handle, a.dp(48), a.dp(48));
            // Keyboard and accessibility users can activate the handle to choose a direction.
            handle.setOnClickListener(v -> moves(this));
            row.setOnClickListener(v -> {
                if (!music.pods.ready(track.id) && music.lib.offline()) {
                    a.toast("This episode needs a download for offline playback.");
                    return;
                }
                a.startService(new Intent(a, MusicService.class));
                music.playEpisode(track, embedded);
                if (dialog != null)
                    dialog.dismiss();
            });
        }
    }
    private void moves(Row row) {
        int at = row.getBindingAdapterPosition();
        if (at < 0) return;
        PopupMenu menu = new PopupMenu(a, row.handle);
        if (at > 0) menu.getMenu().add(0, 1, 0, "Move up");
        if (at + 1 < rows.size()) menu.getMenu().add(0, 2, 0, "Move down");
        menu.setOnMenuItemClickListener(item -> {
            int index = row.getBindingAdapterPosition();
            boolean down = item.getItemId() == 2;
            int target = index + (down ? 1 : -1);
            if (index >= 0 && target >= 0 && target < rows.size())
                music.moveEpisode(row.track.id, rows.get(target).id, down);
            return true;
        });
        menu.show();
    }
    private final class Adapter extends RecyclerView.Adapter<Row> {
        @Override public Row onCreateViewHolder(ViewGroup parent, int type) { return new Row(a.line()); }
        @Override public int getItemCount() { return rows.size(); }
        @Override public void onBindViewHolder(Row row, int position) {
            Track t = rows.get(position);
            row.track = t;
            row.title.setText(t.title);
            boolean current = music.spoken && music.current() != null && t.id.equals(music.current().id);
            String detail = MediaHub.episodeSubtitle(t.artist, music.pods.durationSeconds(t.id));
            row.subtitle.setText((current ? (music.player.isPlaying() ? "Playing · " : "Current · ") : "") + detail);
            row.subtitle.setTextColor(current ? a.palette.accent : a.palette.secondary);
            row.handle.setVisibility(rows.size() > 1 ? View.VISIBLE : View.INVISIBLE);
            row.handle.setContentDescription("Reorder " + t.title);
        }
    }
}
