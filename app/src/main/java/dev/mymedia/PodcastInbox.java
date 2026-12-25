package dev.mymedia;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.DividerItemDecoration;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class PodcastInbox extends RecyclerView {
    private final LinearLayoutManager layout;
    private final MediaHub hub;
    private final Set<ViewHolder> swiping = new HashSet<>();
    private boolean touching, redrawPending;

    PodcastInbox(MediaHub hub, List<String> ids, List<String> titles, List<String> details) {
        super(hub.a);
        this.hub = hub;
        MainActivity a = hub.a;
        layout = new LinearLayoutManager(a);
        setLayoutManager(layout);
        addItemDecoration(new DividerItemDecoration(a, DividerItemDecoration.VERTICAL));
        setAdapter(new Adapter<Row>() {
            @Override public int getItemCount() { return ids.size(); }
            @Override public Row onCreateViewHolder(ViewGroup parent, int type) {
                Row row = new Row(a);
                row.itemView.setOnClickListener(v -> hub.episode(row.id));
                ViewCompat.addAccessibilityAction(row.itemView, "Download episode", (v, args) -> {
                    hub.inboxAction(row.id, true);
                    return true;
                });
                ViewCompat.addAccessibilityAction(row.itemView, "Dismiss from inbox", (v, args) -> {
                    hub.inboxAction(row.id, false);
                    return true;
                });
                return row;
            }
            @Override public void onBindViewHolder(Row row, int index) {
                row.id = ids.get(index);
                row.title.setText(titles.get(index));
                row.detail.setText(details.get(index));
            }
        });
        layout.onRestoreInstanceState(hub.inboxScroll);
        new ItemTouchHelper(new InboxSwipes(a)).attachToRecyclerView(this);
    }

    // A download broadcast or the preceding row's swipe can finish during the next gesture.
    // Keep this list attached until ItemTouchHelper delivers every pending action.
    boolean deferRedraw() {
        redrawPending = touching || !swiping.isEmpty();
        return redrawPending;
    }
    private void redrawWhenIdle() {
        if (redrawPending && isAttachedToWindow() && !touching && swiping.isEmpty()) {
            redrawPending = false;
            post(() -> {
                if (isAttachedToWindow()) hub.redraw();
            });
        }
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) touching = true;
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touching = false;
            redrawWhenIdle();
        }
        return handled;
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        hub.inboxList = this;
    }
    @Override protected void onDetachedFromWindow() {
        hub.inboxList = null;
        if (getChildCount() > 0)
            hub.inboxScroll = layout.onSaveInstanceState();
        super.onDetachedFromWindow();
    }

    private static final class Row extends ViewHolder {
        final TextView title, detail;
        String id;
        Row(MainActivity a) {
            super(a.col());
            LinearLayout row = (LinearLayout) itemView;
            row.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
            row.setBackground(a.selectableBackground());
            row.setFocusable(true);
            a.pad(row, 4, 10);
            title = a.label("", 16, a.palette.text, true);
            detail = a.label("", 13, a.palette.secondary, false);
            row.addView(title);
            row.addView(detail);
        }
    }

    private final class InboxSwipes extends ItemTouchHelper.SimpleCallback {
        private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int padding, distance;
        InboxSwipes(MainActivity a) {
            super(0, ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT);
            padding = a.dp(12);
            distance = a.dp(96);
            label.setTextSize(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 14, a.getResources().getDisplayMetrics()));
            label.setTypeface(Typeface.DEFAULT_BOLD);
            label.setColor(a.palette.background);
        }
        @Override public boolean onMove(RecyclerView list, ViewHolder from, ViewHolder to) { return false; }
        @Override public float getSwipeThreshold(ViewHolder row) {
            return Math.min(0.4f, (float) distance / Math.max(1, getWidth()));
        }
        @Override public void onSelectedChanged(ViewHolder holder, int state) {
            if (state == ItemTouchHelper.ACTION_STATE_SWIPE) swiping.add(holder);
            super.onSelectedChanged(holder, state);
        }
        @Override public void clearView(RecyclerView list, ViewHolder holder) {
            super.clearView(list, holder);
            swiping.remove(holder);
            redrawWhenIdle();
        }
        @Override public void onSwiped(ViewHolder holder, int direction) {
            swiping.remove(holder);
            hub.inboxAction(((Row) holder).id, direction == ItemTouchHelper.RIGHT);
            // ItemTouchHelper leaves the row offscreen until the list is rebound. A cancelled
            // download still belongs in the same place in the Inbox.
            if (direction == ItemTouchHelper.RIGHT)
                hub.redraw();
        }
        @Override public void onChildDraw(Canvas canvas, RecyclerView list, ViewHolder holder, float dx,
                                          float dy, int state, boolean active) {
            if (dx != 0) {
                View row = holder.itemView;
                boolean right = dx > 0;
                float left = row.getLeft(), end = row.getRight();
                canvas.save();
                canvas.clipRect(right ? left : end + dx, row.getTop(), right ? left + dx : end, row.getBottom());
                canvas.drawColor(right ? hub.a.palette.accent : hub.a.palette.notice);
                label.setTextAlign(right ? Paint.Align.LEFT : Paint.Align.RIGHT);
                float baseline = (row.getTop() + row.getBottom() - label.ascent() - label.descent()) / 2f;
                canvas.drawText(right ? "Download" : "Dismiss", right ? left + padding : end - padding, baseline, label);
                canvas.restore();
            }
            super.onChildDraw(canvas, list, holder, dx, dy, state, active);
        }
    }
}
