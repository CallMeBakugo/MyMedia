package dev.mymedia;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.datasource.*;
import java.io.*;
import java.net.HttpURLConnection;

/** Resolves a Jellyfin ID at open time, including when advancing an existing queue. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class TrackSource implements DataSource {
    final Library lib;
    final DataSource local;
    HttpURLConnection conn;
    InputStream input;
    Uri uri;
    long remaining = C.LENGTH_UNSET;
    TrackSource(Library lib) {
        this.lib = lib;
        local = new DefaultDataSource.Factory(lib.context).createDataSource();
    }
    public void addTransferListener(TransferListener listener) {
        local.addTransferListener(listener);
    }
    public Uri getUri() {
        return uri;
    }
    public long open(DataSpec spec) throws IOException {
        uri = spec.uri;
        if (!"mymedia".equals(uri.getScheme())) {
            if (!"content".equals(uri.getScheme())
                && !("file".equals(uri.getScheme())
                    && new File(uri.getPath())
                        .getCanonicalFile()
                        .getParentFile()
                        .equals(new File(lib.context.getFilesDir(), "captions").getCanonicalFile())))
                throw new IOException("Unsupported media source.");
            return local.open(spec);
        }
        String id = uri.getLastPathSegment();
        if ("podcast".equals(uri.getHost()) && id != null && id.startsWith("pod:")) {
            Podcasts pod = new Podcasts(lib);
            if (pod.ready(id)) {
                uri = Uri.fromFile(pod.file(id));
                return local.open(spec.withUri(uri));
            }
            String range = spec.position == 0 && spec.length == C.LENGTH_UNSET
                ? null
                : "bytes=" + spec.position + "-"
                    + (spec.length == C.LENGTH_UNSET ? "" : Long.toString(spec.position + spec.length - 1));
            conn = pod.audio(id, range);
            return startNetwork(spec);
        }
        if ("book".equals(uri.getHost()) && id != null) {
            BookLibrary books = new BookLibrary(lib);
            if (!id.startsWith("abs:" + books.api.scope + ":"))
                throw new IOException("Wrong audiobook account.");
            String copy = books.copy(id);
            if (lib.readable(copy)) {
                uri = Uri.parse(copy);
                return local.open(spec.withUri(uri));
            }
            String range = spec.position == 0 && spec.length == C.LENGTH_UNSET ? null
                                                                               : "bytes=" + spec.position + "-"
                    + (spec.length == C.LENGTH_UNSET ? "" : spec.position + spec.length - 1);
            conn = books.api.file(id, false, range);
            return startNetwork(spec);
        }
        String saved = lib.saved(id);
        boolean caption = "caption".equals(uri.getHost());
        if (!caption && lib.readable(saved)) {
            uri = Uri.parse(saved);
            return local.open(spec.withUri(uri));
        }
        if (lib.offline())
            throw new IOException("This song is unavailable offline.");
        Jellyfin api = new Jellyfin(lib);
        if (id == null || !id.startsWith("jf:" + api.scope + ":"))
            throw new IOException("Sign in to this song’s server.");
        String item = id.substring(id.lastIndexOf(':') + 1);
        String path;
        if (caption)
            path = VideoCaptions.path(
                item, uri.getQueryParameter("source"), Integer.parseInt(uri.getQueryParameter("index")));
        else
            path = ("/" + ("video".equals(uri.getHost()) ? "Videos" : "Audio") + "/" + Uri.encode(item)
                + "/stream?Static=true&UserId=" + Uri.encode(api.user));
        conn = api.connection(path);
        if (spec.position != 0 || spec.length != C.LENGTH_UNSET)
            conn.setRequestProperty("Range",
                "bytes=" + spec.position + "-"
                    + (spec.length == C.LENGTH_UNSET ? "" : String.valueOf(spec.position + spec.length - 1)));
        Jellyfin.check(conn);
        return startNetwork(spec);
    }
    private long startNetwork(DataSpec spec) throws IOException {
        input = conn.getInputStream();
        long count = conn.getContentLengthLong();
        if (conn.getResponseCode() == 200 && spec.position > 0) {
            long left = spec.position;
            while (left > 0) {
                long n = input.skip(left);
                if (n == 0) {
                    if (input.read() < 0)
                        throw new EOFException();
                    n = 1;
                }
                left -= n;
            }
            if (count >= 0)
                count -= spec.position;
        }
        remaining = spec.length != C.LENGTH_UNSET ? spec.length : count;
        return remaining;
    }
    public int read(byte[] buffer, int off, int len) throws IOException {
        if (input == null)
            return local.read(buffer, off, len);
        if (lib.offline())
            throw new IOException("Offline mode is on.");
        if (len == 0)
            return 0;
        if (remaining == 0)
            return C.RESULT_END_OF_INPUT;
        int n = input.read(buffer, off, remaining < 0 ? len : (int) Math.min(len, remaining));
        if (n < 0 && remaining > 0)
            throw new EOFException("Stream interrupted");
        if (n > 0 && remaining >= 0)
            remaining -= n;
        return n;
    }
    public void close() throws IOException {
        try {
            if (input != null)
                input.close();
            else
                local.close();
        } finally {
            if (conn != null)
                conn.disconnect();
            conn = null;
            input = null;
            uri = null;
        }
    }
}
