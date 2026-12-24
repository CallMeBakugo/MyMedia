package dev.mymedia;

import android.net.Uri;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

final class Jellyfin {
    final Library lib;
    final String base, token, user, scope;
    private String displayName = "";
    Jellyfin(Library lib) {
        this(lib, lib.prefs.getString("server", ""), Secrets.open("token", lib.prefs.getString("secure.token", "")),
            lib.prefs.getString("user", ""));
    }
    private Jellyfin(Library lib, String base, String token, String user) {
        this.lib = lib;
        this.base = base;
        this.token = token;
        this.user = user;
        scope = UUID.nameUUIDFromBytes((base + "\n" + user).getBytes(StandardCharsets.UTF_8)).toString();
    }
    static Jellyfin login(Library lib, String address, String name, String password) throws Exception {
        URI uri = new URI(address.trim()).normalize();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
            || uri.getQuery() != null || uri.getFragment() != null)
            throw new IOException("Enter an HTTPS server address, including any Jellyfin base path.");
        String base = uri.toASCIIString().replaceAll("/+$", "");
        Jellyfin anonymous = new Jellyfin(lib, base, "", "");
        JSONObject res = anonymous.json(
            "/Users/AuthenticateByName", new JSONObject().put("Username", name).put("Pw", password));
        JSONObject profile = res.getJSONObject("User");
        Jellyfin signedIn = new Jellyfin(lib, base, res.getString("AccessToken"), profile.getString("Id"));
        signedIn.displayName = profile.optString("Name", "").trim();
        if (signedIn.displayName.isEmpty())
            signedIn.displayName = name.trim();
        return signedIn;
    }
    void remember() {
        lib.prefs.edit()
            .putString("server", base)
            .putString("secure.token", Secrets.seal("token", token))
            .putString("user", user)
            .putString("jellyfinName", displayName)
            .putString("scope", scope)
            .commit();
    }
    static synchronized String deviceId(Library lib, String base) {
        URI uri = URI.create(base).normalize();
        int port = uri.getPort();
        String key = "device:" + Podcasts.hash(uri.getHost().toLowerCase(Locale.ROOT)
            + (port == -1 || port == 443 ? "" : ":" + port) + uri.getRawPath().replaceAll("/+$", ""));
        String device = lib.prefs.getString(key, null);
        if (device == null) {
            device = UUID.randomUUID().toString();
            lib.prefs.edit().remove("device").putString(key, device).commit();
        }
        return device;
    }
    HttpURLConnection connection(String path) throws IOException {
        if (lib.offline())
            throw new IOException("Offline mode is on.");
        if (!token.isEmpty() && !scope.equals(lib.scope()))
            throw new IOException("Account changed.");
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setConnectTimeout(9000);
        c.setReadTimeout(18000);
        c.setInstanceFollowRedirects(false);
        String device = deviceId(lib, base);
        String auth = "MediaBrowser Client=\"MyMedia\", Device=\"Android\", DeviceId=\"" + device
            + "\", Version=\"" + BuildConfig.VERSION_NAME + "\"";
        if (!token.isEmpty())
            auth += ", Token=\"" + token + "\"";
        c.setRequestProperty("Authorization", auth);
        c.setRequestProperty("Accept-Encoding", "identity");
        return c;
    }
    static void check(HttpURLConnection c) throws IOException {
        int code = c.getResponseCode();
        if (code < 200 || code >= 300)
            throw new HttpError(code);
    }
    static final class HttpError extends IOException {
        final int code;
        HttpError(int code) {
            super(code == 401     ? "Sign in again (401)."
                    : code == 403 ? "Access denied by Jellyfin (403)."
                                  : "Jellyfin returned HTTP " + code + ".");
            this.code = code;
        }
    }
    JSONObject json(String path, JSONObject body) throws Exception {
        HttpURLConnection c = connection(path);
        try {
            if (body != null) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            check(c);
            try (InputStream in = c.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                return (JSONObject) normalizeFields(new JSONObject(out.toString("UTF-8")));
            }
        } finally {
            c.disconnect();
        }
    }
    // Older servers return PascalCase DTOs. Newer ones default to camelCase.
    private static Object normalizeFields(Object value) throws JSONException {
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            for (int i = 0; i < array.length(); i++) array.put(i, normalizeFields(array.get(i)));
        } else if (value instanceof JSONObject) {
            JSONObject original = (JSONObject) value, normalized = new JSONObject();
            for (Iterator<String> keys = original.keys(); keys.hasNext();) {
                String key = keys.next();
                String name = key.isEmpty() ? key : Character.toUpperCase(key.charAt(0)) + key.substring(1);
                normalized.put(name, normalizeFields(original.get(key)));
            }
            return normalized;
        }
        return value;
    }
    static boolean videoLibrary(String type) {
        return "movies".equalsIgnoreCase(type) || "tvshows".equalsIgnoreCase(type)
            || "mixed".equalsIgnoreCase(type);
    }
    static long timestamp(String raw) {
        try {
            return java.time.Instant.parse(raw).toEpochMilli();
        } catch (Exception e) {
            return 0;
        }
    }
    DownloadPrompt.Size downloadSize(List<Track> tracks) {
        DownloadPrompt.Size size = new DownloadPrompt.Size();
        for (Track t : tracks) {
            if (Thread.currentThread().isInterrupted())
                break;
            long bytes = t.bytes;
            if (bytes <= 0 && t.id.startsWith("jf:" + scope + ":")) {
                try {
                    bytes = DownloadPrompt.head(connection("/Items/" + Uri.encode(t.serverId()) + "/Download"));
                } catch (IOException unavailable) {
                    bytes = -1;
                }
            }
            size.add(bytes);
        }
        return size;
    }
    JSONArray views() throws Exception {
        return json("/UserViews?UserId=" + Uri.encode(user), null).getJSONArray("Items");
    }
    List<Track> catalog(Set<String> selectedVideoLibraries) throws Exception {
        boolean video = selectedVideoLibraries != null;
        JSONArray views = views();
        List<Track> tracks = new ArrayList<>();
        for (int v = 0; v < views.length(); v++) {
            JSONObject view = views.getJSONObject(v);
            String category = view.optString("CollectionType");
            if (video ? !selectedVideoLibraries.contains(view.getString("Id")) || !videoLibrary(category)
                      : !"music".equalsIgnoreCase(category))
                continue;
            int start = 0;
            while (true) {
                String path = "/Items?Recursive=true&IncludeItemTypes=" + (video ? "Movie,Episode" : "Audio")
                    + "&Limit=200&Fields=MediaSources" + (video ? ",MediaStreams" : "")
                    + "&EnableUserData=true"
                    + "&SortBy=SortName&UserId=" + Uri.encode(user)
                    + "&ParentId=" + Uri.encode(view.getString("Id")) + "&StartIndex=" + start;
                JSONObject page = json(path, null);
                JSONArray items = page.getJSONArray("Items");
                for (int i = 0; i < items.length(); i++) {
                    JSONObject j = items.getJSONObject(i);
                    if (video ? !("Movie".equalsIgnoreCase(j.optString("Type"))
                                    || "Episode".equalsIgnoreCase(j.optString("Type")))
                              : !"Audio".equalsIgnoreCase(j.optString("Type")))
                        continue;
                    Track t = new Track();
                    t.id = "jf:" + scope + ":" + j.getString("Id");
                    t.title = j.optString("Name", "Untitled");
                    JSONArray artists = j.optJSONArray("Artists");
                    List<String> names = new ArrayList<>();
                    if (artists != null)
                        for (int k = 0; k < artists.length(); k++) names.add(artists.getString(k));
                    t.artist = names.isEmpty() ? "Unknown artist" : String.join(", ", names);
                    t.album = j.optString("Album", "Unknown album");
                    t.albumArtist = j.optString("AlbumArtist", t.artist);
                    t.albumId = j.optString("AlbumId");
                    t.number = j.optInt("IndexNumber");
                    t.disc = j.optInt("ParentIndexNumber");
                    t.duration = j.optLong("RunTimeTicks") / 10000;
                    t.ext = j.optString("Container");
                    t.bytes = j.optLong("Size");
                    JSONArray sources = j.optJSONArray("MediaSources");
                    if (sources != null && sources.length() > 0) {
                        JSONObject source = sources.getJSONObject(0);
                        t.ext = source.optString("Container", t.ext);
                        t.bytes = source.optLong("Size", t.bytes);
                        String filename = source.optString("Path");
                        int dot = filename.lastIndexOf('.');
                        if (dot >= 0 && filename.substring(dot + 1).matches("[a-zA-Z0-9]{1,8}"))
                            t.ext = filename.substring(dot + 1);
                    }
                    if (j.has("AlbumPrimaryImageTag"))
                        t.image = t.albumId;
                    else if (j.optJSONObject("ImageTags") != null
                        && j.optJSONObject("ImageTags").has("Primary"))
                        t.image = t.serverId();
                    JSONObject u = j.optJSONObject("UserData");
                    t.favorite = u != null && u.optBoolean("IsFavorite");
                    if (video) {
                        t.video = true;
                        t.libraryId = view.getString("Id");
                        if ("Episode".equalsIgnoreCase(j.optString("Type"))) {
                            t.seriesId = j.optString("SeriesId", t.id);
                            t.series = j.optString("SeriesName", "Episodes");
                        }
                        if (t.image.isEmpty() && j.has("SeriesPrimaryImageTag") && !t.seriesId.isEmpty())
                            t.image = t.seriesId;
                        if (u != null) {
                            t.watched = u.optBoolean("Played");
                            t.resumeMs = u.optLong("PlaybackPositionTicks") / 10000;
                            t.lastPlayed = timestamp(u.optString("LastPlayedDate"));
                        }
                        JSONObject media = sources == null ? null : sources.optJSONObject(0);
                        t.sourceId = media == null ? t.serverId() : media.optString("Id", t.serverId());
                        JSONArray streams = media == null ? null : media.optJSONArray("MediaStreams");
                        if (streams == null)
                            streams = j.optJSONArray("MediaStreams");
                        if (streams != null)
                            for (int k = 0; k < streams.length(); k++) {
                                JSONObject stream = streams.getJSONObject(k);
                                if (!stream.optBoolean("IsExternal")
                                    || !"Subtitle".equalsIgnoreCase(stream.optString("Type")))
                                    continue;
                                String codec = stream.optString("Codec").toLowerCase(Locale.ROOT);
                                if (!Arrays
                                        .asList("srt", "subrip", "ass", "ssa", "webvtt", "vtt", "mov_text",
                                            "ttml")
                                        .contains(codec))
                                    continue;
                                t.captions.put(new JSONObject()
                                        .put("index", stream.getInt("Index"))
                                        .put("language", stream.optString("Language", "und"))
                                        .put("label",
                                            stream.optString(
                                                "DisplayTitle", stream.optString("Language", "Subtitles")))
                                        .put("source", t.sourceId));
                            }
                    }
                    tracks.add(t);
                }
                start += items.length();
                if (items.length() == 0 || start >= page.optInt("TotalRecordCount", Integer.MAX_VALUE))
                    break;
            }
        }
        return tracks;
    }
}
