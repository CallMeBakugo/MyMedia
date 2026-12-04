package dev.mymedia;

import android.net.Uri;
import java.io.*;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.json.*;

final class VideoCaptions {
    static String path(String id, String source, int index) {
        return "/Videos/" + Uri.encode(id) + "/" + Uri.encode(source) + "/Subtitles/" + index + "/Stream.vtt";
    }
    static File file(Library lib, String id, JSONObject caption) {
        String key = id + "/" + caption.optString("source") + "/" + caption.optInt("index");
        return new File(new File(lib.context.getFilesDir(), "captions"),
            UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)) + ".vtt");
    }
    static JSONArray saved(Library lib, String id) {
        String value = lib.value("SELECT captions FROM copies WHERE id=?", id);
        try {
            return new JSONArray(value);
        } catch (JSONException ignored) {
            return new JSONArray();
        }
    }
    static boolean complete(Library lib, String id) {
        JSONArray caps = saved(lib, id);
        for (int i = 0; i < caps.length(); i++)
            if (!file(lib, id, caps.optJSONObject(i)).isFile())
                return false;
        return true;
    }
    static void fetch(Jellyfin api, Track track, JSONArray selected) throws Exception {
        for (int i = 0; i < selected.length(); i++) {
            JSONObject caption = selected.getJSONObject(i);
            File dest = file(api.lib, track.id, caption);
            dest.getParentFile().mkdirs();
            File tmp = File.createTempFile("subtitle", ".part", dest.getParentFile());
            HttpURLConnection conn =
                api.connection(path(track.serverId(), caption.getString("source"), caption.getInt("index")));
            try {
                Jellyfin.check(conn);
                try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (api.lib.offline())
                            throw new InterruptedIOException();
                        out.write(buf, 0, n);
                    }
                }
                try (BufferedReader r = new BufferedReader(
                         new InputStreamReader(new FileInputStream(tmp), StandardCharsets.UTF_8))) {
                    String header = r.readLine();
                    if (header == null || !header.replace("\ufeff", "").startsWith("WEBVTT"))
                        throw new IOException("Jellyfin did not return WebVTT subtitles.");
                }
                if (!tmp.renameTo(dest))
                    throw new IOException("Could not save subtitles.");
            } finally {
                conn.disconnect();
                tmp.delete();
            }
        }
    }
}
