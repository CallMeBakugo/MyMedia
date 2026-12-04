package dev.mymedia;

import android.app.AlertDialog;
import android.content.*;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.OpenableColumns;
import java.util.*;
import org.json.JSONObject;

final class PhoneFolders {
    static String key(boolean video) {
        return video ? "browseVideos" : "browseMusic";
    }
    static Set<String> roots(Library lib, boolean video) {
        return new LinkedHashSet<>(lib.prefs.getStringSet(key(video), Collections.emptySet()));
    }
    static void pick(MainActivity a, boolean video) {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                          .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                          .putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                              DocumentsContract.buildDocumentUri("com.android.externalstorage.documents",
                                  video ? "primary:Movies" : "primary:Music"));
        a.startActivityForResult(pick, video ? 15 : 14);
    }
    static void add(MainActivity a, boolean video, Uri tree) {
        try {
            a.getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Set<String> folders = roots(a.lib, video);
            folders.add(tree.toString());
            a.lib.prefs.edit().putStringSet(key(video), folders).apply();
            a.detail = "";
            a.refresh();
        } catch (SecurityException e) {
            a.toast("Choose a folder that grants read access.");
        }
    }
    static void manage(MainActivity a, boolean video) {
        Set<String> folders = roots(a.lib, video);
        if (folders.isEmpty() && !a.lib.prefs.contains(key(video))) {
            pick(a, video);
            return;
        }
        List<String> uris = new ArrayList<>(folders);
        Collections.sort(uris);
        String[] labels =
            uris.stream().map(s -> DocumentsContract.getTreeDocumentId(Uri.parse(s))).toArray(String[] ::new);
        new AlertDialog.Builder(a)
            .setTitle(video ? "Video folders" : "Music folders")
            .setItems(labels,
                (d, i)
                    -> new AlertDialog.Builder(a)
                        .setTitle(labels[i])
                        .setMessage("Remove this folder from the library?")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Remove folder",
                            (dlg, w) -> {
                                String old = uris.get(i);
                                folders.remove(old);
                                a.lib.prefs.edit().putStringSet(key(video), folders).apply();
                                releaseUnused(a, old);
                                a.detail = "";
                                a.refresh();
                            })
                        .show())
            .setNeutralButton("All accessible media",
                (d, w) -> {
                    a.lib.prefs.edit().remove(key(video)).apply();
                    for (String old : folders) releaseUnused(a, old);
                    a.detail = "";
                    if (!a.permitted(video))
                        a.permissions(video);
                    a.refresh();
                })
            .setPositiveButton("Add folder", (d, w) -> pick(a, video))
            .setNegativeButton("Close", null)
            .show();
    }
    private static void releaseUnused(MainActivity a, String tree) {
        if (roots(a.lib, false).contains(tree) || roots(a.lib, true).contains(tree)
            || tree.equals(a.lib.prefs.getString("tree", ""))
            || tree.equals(a.lib.prefs.getString("videoTree", "")))
            return;
        try {
            a.getContentResolver().releasePersistableUriPermission(
                Uri.parse(tree), Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
        }
        a.io.execute(()
                         -> a.lib.getWritableDatabase().delete(
                             "phone_cache", "instr(uri,?)=1", new String[] {tree + "/document/"}));
    }
    static String name(Context context, Uri uri) {
        try (Cursor c = context.getContentResolver().query(
                 uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null)
                return c.getString(0);
        } catch (RuntimeException ignored) {
        }
        return Library.clean(uri.getLastPathSegment(), "Media file");
    }
    static int kind(String mime, String name) {
        if (mime != null && mime.startsWith("video/"))
            return 2;
        if (mime != null && mime.startsWith("audio/"))
            return 1;
        String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (Arrays
                .asList("mp4", "m4v", "mkv", "avi", "webm", "mov", "ts", "mts", "m2ts", "mpeg", "mpg", "3gp",
                    "ogv", "wmv", "flv")
                .contains(ext))
            return 2;
        if (Arrays
                .asList("mp3", "flac", "ogg", "oga", "opus", "m4a", "m4b", "aac", "wav", "aif", "aiff", "wma",
                    "ac3", "eac3", "dts", "alac", "amr", "mka")
                .contains(ext))
            return 1;
        if ("application/ogg".equals(mime) || "application/x-ogg".equals(mime)
            || "application/flac".equals(mime) || "application/x-flac".equals(mime))
            return 1;
        return "application/mp4".equals(mime) || "application/x-matroska".equals(mime) ? 2 : 0;
    }
    static Track metadata(Context c, Uri uri, String name, boolean video) {
        Track t = new Track();
        t.id = t.uri = uri.toString();
        t.title = name;
        t.artist = t.albumArtist = "Unknown artist";
        t.video = video;
        try (MediaMetadataRetriever m = new MediaMetadataRetriever()) {
            m.setDataSource(c, uri);
            t.title = Library.clean(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE), name);
            t.artist = Library.clean(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST), t.artist);
            t.albumArtist =
                Library.clean(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST), t.artist);
            t.album = Library.clean(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM), "");
            t.duration = number(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            t.number = (int) number(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER));
            t.disc = (int) number(m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER));
        } catch (Exception ignored) {
        }
        return t;
    }
    private static long number(String s) {
        try {
            return Long.parseLong(s.split("/", 2)[0]);
        } catch (RuntimeException ignored) {
            return 0;
        }
    }
    static String identity(Uri tree, String id) {
        return tree.getAuthority() + "/" + id;
    }
    static List<Track> scan(Library lib, boolean video, Collection<String> copies) {
        List<Track> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String s : copies) {
            Uri u = Uri.parse(s);
            if (DocumentsContract.isDocumentUri(lib.context, u))
                seen.add(identity(u, DocumentsContract.getDocumentId(u)));
        }
        for (String s : roots(lib, video)) {
            Uri tree = Uri.parse(s);
            ArrayDeque<String[]> dirs = new ArrayDeque<>();
            String root = DocumentsContract.getTreeDocumentId(tree);
            dirs.add(new String[] {root, root});
            while (!dirs.isEmpty()) {
                String[] dir = dirs.removeFirst();
                if (!seen.add(identity(tree, dir[0])))
                    continue;
                Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir[0]);
                try (Cursor c = lib.context.getContentResolver().query(children,
                         new String[] {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
                             Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED},
                         null, null, null)) {
                    while (c != null && c.moveToNext()) {
                        String id = c.getString(0), name = c.getString(1), mime = c.getString(2);
                        if (id == null || name == null)
                            continue;
                        if (Document.MIME_TYPE_DIR.equals(mime)) {
                            dirs.add(new String[] {id, dir[1] + "/" + name});
                            continue;
                        }
                        if (kind(mime, name) != (video ? 2 : 1) || !seen.add(identity(tree, id)))
                            continue;
                        Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                        String stamp = c.getLong(3) + "/" + c.getLong(4);
                        String cached =
                            lib.value("SELECT data FROM phone_cache WHERE fingerprint=?", uri + "|" + stamp);
                        Track t;
                        try {
                            t = Track.from(new JSONObject(cached));
                        } catch (org.json.JSONException missing) {
                            t = metadata(lib.context, uri, name, video);
                            try {
                                lib.getWritableDatabase().execSQL(
                                    "INSERT OR REPLACE INTO phone_cache VALUES(?,?,?)",
                                    new Object[] {uri.toString(), uri + "|" + stamp, t.json().toString()});
                            } catch (org.json.JSONException ignored) {
                            }
                        }
                        t.folder = dir[1];
                        t.bytes = c.getLong(3);
                        if (t.album.isEmpty())
                            t.album = dir[1].substring(dir[1].lastIndexOf('/') + 1);
                        out.add(t);
                    }
                } catch (
                    RuntimeException unavailable) { /* A removed SD card or a revoked tree can be reselected. */
                }
            }
        }
        return out;
    }
}
