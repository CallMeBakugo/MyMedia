package dev.mymedia;

import android.app.AlertDialog;
import android.content.Context;
import android.text.format.Formatter;
import android.widget.*;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;

/** Metadata-only estimate. Queuing and folder access happen only after confirmation. */
final class DownloadPrompt {
    static final class Size {
        long bytes, largest;
        int unknown;
        void add(long length) {
            if (length <= 0 || length > Long.MAX_VALUE - bytes) {
                unknown++;
                return;
            }
            bytes += length;
            largest = Math.max(largest, length);
        }
        void include(Size other) {
            if (other.bytes > Long.MAX_VALUE - bytes)
                unknown++;
            else
                bytes += other.bytes;
            unknown += other.unknown;
            largest = Math.max(largest, other.largest);
        }
        String message(Context context) {
            int missing = unknown;
            if (missing > 0 && bytes == 0)
                return "File size unavailable from the server.";
            String amount = Formatter.formatFileSize(context, bytes);
            if (missing > 0)
                return "At least " + amount + ". Size unavailable for " + missing
                    + (missing == 1 ? " file." : " files.");
            return "This download will use " + amount + " of storage.";
        }
    }

    interface Estimate {
        Size get() throws Exception;
    }

    static void show(MainActivity a, String title, Estimate estimate, Runnable accept) {
        LinearLayout panel = a.col();
        a.pad(panel, 20, 8);
        show(a, title, panel, estimate, (size, message) -> {}, accept);
    }

    static void show(MainActivity a, String title, LinearLayout panel, Estimate estimate,
        BiConsumer<Size, TextView> loaded, Runnable accept) {
        TextView message = a.label("Checking file size…", 16, MainActivity.INK, true);
        panel.addView(message, 0);
        ScrollView scroll = new ScrollView(a);
        scroll.addView(panel);
        AlertDialog dialog = new AlertDialog.Builder(a)
                                 .setTitle("Download " + title + "?")
                                 .setView(scroll)
                                 .setPositiveButton("Download", (d, w) -> accept.run())
                                 .setNegativeButton("Cancel", null)
                                 .create();
        dialog.show();
        dialog.getButton(-1).setEnabled(false);
        Future<?> lookup = a.net.submit(() -> {
            Size size;
            try {
                size = estimate.get();
            } catch (Exception e) {
                size = new Size();
                size.add(0);
            }
            Size result = size;
            a.runOnUiThread(() -> {
                if (a.isDestroyed() || !dialog.isShowing())
                    return;
                message.setText(result.message(a));
                loaded.accept(result, message);
                dialog.getButton(-1).setEnabled(true);
            });
        });
        dialog.setOnDismissListener(d -> lookup.cancel(true));
    }

    static long head(HttpURLConnection c) throws IOException {
        try {
            c.setRequestMethod("HEAD");
            int code = c.getResponseCode();
            return code == 200 ? c.getContentLengthLong() : -1;
        } finally {
            c.disconnect();
        }
    }
}
