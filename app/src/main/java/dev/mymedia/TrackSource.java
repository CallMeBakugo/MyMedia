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
            if (!"content".equals(uri.getScheme()))
                throw new IOException("Unsupported media source.");
            return local.open(spec);
        }
        String id = uri.getLastPathSegment();
        String saved = lib.saved(id);
        if (lib.readable(saved)) {
            uri = Uri.parse(saved);
            return local.open(spec.withUri(uri));
        }
        if (lib.offline())
            throw new IOException("This song is unavailable offline.");
        Jellyfin api = new Jellyfin(lib);
        if (id == null || !id.startsWith("jf:" + api.scope + ":"))
            throw new IOException("Sign in to this song’s server.");
        String item = id.substring(id.lastIndexOf(':') + 1);
        conn = api.connection(
            "/Audio/" + Uri.encode(item) + "/stream?Static=true&UserId=" + Uri.encode(api.user));
        if (spec.position != 0 || spec.length != C.LENGTH_UNSET)
            conn.setRequestProperty("Range",
                "bytes=" + spec.position + "-"
                    + (spec.length == C.LENGTH_UNSET ? "" : String.valueOf(spec.position + spec.length - 1)));
        Jellyfin.check(conn);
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
        return spec.length != C.LENGTH_UNSET ? spec.length : count;
    }
    public int read(byte[] buffer, int off, int len) throws IOException {
        if (input == null)
            return local.read(buffer, off, len);
        if (lib.offline())
            throw new IOException("Offline mode is on.");
        return input.read(buffer, off, len);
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
