package dev.mymedia;

import android.content.SharedPreferences;
import android.net.Uri;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

/** Credentials belong to one server and user. All media URLs are built from IDs on that origin. */
final class ShelfApi {
    final Library lib;
    final SharedPreferences account;
    final String base, scope;
    ShelfApi(Library lib) {
        this.lib = lib;
        account = lib.context.getSharedPreferences("audiobookshelf", 0);
        // Read the endpoint and identity from the same account snapshot during sign-in.
        var session = account.getAll();
        base = session.get("server") instanceof String server ? server : "";
        scope = session.get("scope") instanceof String id ? id : "";
    }
    static String baseUrl(String raw) throws IOException {
        URL url;
        try {
            url = Podcasts.https(raw.trim());
        } catch (IOException e) {
            throw new IOException("Enter the server’s HTTPS base address.", e);
        }
        if (url.getQuery() != null || url.getRef() != null)
            throw new IOException("Enter the server’s HTTPS base address.");
        return url.toExternalForm().replaceAll("/+$", "");
    }
    private static HttpURLConnection open(String url, String verb) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(10000);
        c.setReadTimeout(25000);
        c.setRequestMethod(verb);
        c.setRequestProperty("User-Agent", "MyMedia/" + BuildConfig.VERSION_NAME);
        c.setRequestProperty("Accept-Encoding", "identity");
        return c;
    }
    static void check(HttpURLConnection c) throws IOException {
        int status = c.getResponseCode();
        if (status < 200 || status >= 300)
            throw new IOException("Audiobookshelf returned HTTP " + status + ".");
    }
    private static void body(HttpURLConnection c, JSONObject body) throws IOException {
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        try (OutputStream out = c.getOutputStream()) {
            out.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
    private static JSONObject read(HttpURLConnection c) throws IOException, JSONException {
        check(c);
        try (InputStream in = c.getInputStream()) {
            return new JSONObject(new String(Podcasts.read(in, 32 << 20), StandardCharsets.UTF_8));
        }
    }
    static synchronized void login(Library lib, String url, String username, String password) throws Exception {
        if (lib.offline())
            throw new IOException("Turn off offline mode to sign in.");
        String base = baseUrl(url);
        HttpURLConnection c = open(base + "/login", "POST");
        try {
            c.setRequestProperty("x-return-tokens", "true");
            body(c, new JSONObject().put("username", username).put("password", password));
            JSONObject u = read(c).getJSONObject("user");
            String access = u.optString("accessToken", u.optString("token"));
            if (access.isEmpty())
                throw new IOException("The server did not return an access token.");
            String scope = Podcasts.hash(base + "\n" + u.getString("id"));
            lib.context.getSharedPreferences("audiobookshelf", 0)
                .edit()
                .clear()
                .putString("server", base)
                .putString("user", username)
                .putString("scope", scope)
                .putString("secure.access", Secrets.seal("access", access))
                .putString("secure.refresh", Secrets.seal("refresh", u.optString("refreshToken", "")))
                .commit();
        } finally {
            c.disconnect();
        }
    }
    void active() throws IOException {
        if (lib.offline() || Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("Offline.");
        if (scope.isEmpty() || base.isEmpty() || !scope.equals(account.getString("scope", ""))
            || !base.equals(account.getString("server", "")))
            throw new IOException("Sign in to this Audiobookshelf account.");
    }
    private String token() throws IOException {
        synchronized (ShelfApi.class) {
            active();
            return Secrets.open("access", account.getString("secure.access", ""));
        }
    }
    private void renew(String expired) throws IOException {
        synchronized (ShelfApi.class) {
            if (!expired.equals(token()))
                return;
            String refresh = Secrets.open("refresh", account.getString("secure.refresh", ""));
            if (refresh.isEmpty())
                throw new IOException("Sign in to Audiobookshelf again.");
            HttpURLConnection c = open(base + "/auth/refresh", "POST");
            try {
                c.setRequestProperty("x-refresh-token", refresh);
                JSONObject u = read(c).getJSONObject("user");
                account.edit()
                    .putString("secure.access", Secrets.seal("access", u.getString("accessToken")))
                    .putString("secure.refresh", Secrets.seal("refresh", u.getString("refreshToken")))
                    .commit();
            } catch (JSONException e) {
                throw new IOException("Sign in to Audiobookshelf again.", e);
            } finally {
                c.disconnect();
            }
        }
    }
    HttpURLConnection request(String path, String method, JSONObject data, String range) throws IOException {
        return request(path, method, data, range, null);
    }
    private HttpURLConnection request(String path, String method, JSONObject data, String range, String ifRange)
        throws IOException {
        for (int i = 0; i < 2; i++) {
            String access = token();
            HttpURLConnection c = open(base + path, method);
            boolean keep = false;
            try {
                c.setRequestProperty("Authorization", "Bearer " + access);
                if (range != null)
                    c.setRequestProperty("Range", range);
                if (ifRange != null)
                    c.setRequestProperty("If-Range", ifRange);
                if (data != null)
                    body(c, data);
                if (c.getResponseCode() == 401 && i == 0) {
                    renew(access);
                    continue;
                }
                keep = true;
                return c;
            } finally {
                if (!keep)
                    c.disconnect();
            }
        }
        throw new IOException("Sign in to Audiobookshelf again.");
    }
    JSONObject get(String path) throws Exception {
        HttpURLConnection c = request(path, "GET", null, null);
        try {
            return read(c);
        } finally {
            c.disconnect();
        }
    }
    HttpURLConnection file(String partId, boolean download, String range) throws IOException {
        return file(partId, download, range, null);
    }
    HttpURLConnection file(String partId, boolean download, String range, String ifRange) throws IOException {
        String path = filePath(partId, download);
        HttpURLConnection c = request(path, "GET", null, range, ifRange);
        try {
            if (ifRange == null || c.getResponseCode() != 416)
                check(c);
            return c;
        } catch (IOException e) {
            c.disconnect();
            throw e;
        }
    }
    private String filePath(String part, boolean download) throws IOException {
        String[] ids = part.split(":", -1);
        if (ids.length != 4 || !ids[1].equals(scope))
            throw new IOException("Wrong audiobook account.");
        return "/api/items/" + ids[2] + "/file/" + ids[3] + (download ? "/download" : "");
    }
    long fileSize(String part) throws IOException {
        HttpURLConnection c = request(filePath(part, true), "HEAD", null, null);
        try {
            return c.getResponseCode() == 200 ? c.getContentLengthLong() : -1;
        } finally {
            c.disconnect();
        }
    }
    static String key(String scope, String item) {
        return "abs:" + scope + ":" + Uri.encode(item);
    }
}
