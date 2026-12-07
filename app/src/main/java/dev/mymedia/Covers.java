package dev.mymedia;

import android.graphics.*;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.*;
import android.widget.ImageView;
import java.io.*;
import java.net.HttpURLConnection;
import java.util.*;
import java.util.concurrent.*;

final class Covers {
    private final LruCache<String, Bitmap> cache = new LruCache<>(80);
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Library lib;
    Covers(Library l) {
        lib = l;
    }
    void close() {
        pool.shutdownNow();
    }
    void show(ImageView target, Track track) {
        String key = (track.remote() ? lib.scope() : "device") + track.image;
        target.setTag(key);
        boolean book = track.id.startsWith("abs:");
        target.setImageResource(book ? R.drawable.nav_books : R.drawable.record);
        if (track.image.isEmpty())
            return;
        Bitmap known = cache.get(key);
        if (known != null) {
            target.setImageBitmap(known);
            return;
        }
        pool.execute(() -> {
            try {
                Bitmap art = cache.get(key);
                if (art == null && !book && !track.remote()) {
                    art = lib.context.getContentResolver().loadThumbnail(
                        Uri.parse(track.uri), new Size(112, 112), null);
                } else if (art == null) {
                    File dir = new File(lib.context.getFilesDir(), "covers");
                    dir.mkdirs();
                    File file =
                        new File(dir, UUID.nameUUIDFromBytes(key.getBytes("UTF-8")).toString() + ".jpg");
                    if (file.exists())
                        art = BitmapFactory.decodeFile(file.getPath());
                    if (art == null && !lib.offline()
                        && (book || track.id.startsWith("jf:" + lib.scope() + ":"))) {
                        ShelfApi shelf = new ShelfApi(lib);
                        if (book && !track.id.startsWith("abs:" + shelf.scope + ":"))
                            return;
                        HttpURLConnection c = book
                            ? shelf.request(
                                  "/api/items/" + BookLibrary.remote(track.image) + "/cover?width=200", "GET",
                                  null, null)
                            : new Jellyfin(lib).connection("/Items/" + Uri.encode(track.image)
                                  + "/Images/Primary?maxWidth=200&maxHeight=200&quality=82");
                        try {
                            Jellyfin.check(c);
                            try (InputStream in = c.getInputStream()) {
                                art = BitmapFactory.decodeStream(in);
                            }
                        } finally {
                            c.disconnect();
                        }
                        if (art != null) {
                            File tmp = File.createTempFile("art", ".tmp", dir);
                            try (OutputStream out = new FileOutputStream(tmp)) {
                                art.compress(Bitmap.CompressFormat.JPEG, 86, out);
                            }
                            if (!tmp.renameTo(file))
                                tmp.delete();
                        }
                    }
                }
                if (art != null) {
                    cache.put(key, art);
                    Bitmap bitmap = art;
                    main.post(() -> {
                        if (key.equals(target.getTag()))
                            target.setImageBitmap(bitmap);
                    });
                }
            } catch (Exception ignored) {
            }
        });
    }
}
