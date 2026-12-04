package dev.mymedia;

import android.net.Uri;
import org.json.JSONException;
import org.json.JSONObject;

final class Track {
    String id = "", title = "", artist = "", album = "", albumArtist = "", albumId = "", ext = "", uri = "",
           folder = "", image = "";
    String libraryId = "", seriesId = "", series = "", sourceId = "";
    org.json.JSONArray captions = new org.json.JSONArray();
    long duration, bytes, resumeMs, lastPlayed;
    boolean watched;
    String episodeName() {
        return seriesId.isEmpty()
            ? title
            : String.format(java.util.Locale.ROOT, "S%02d E%02d · %s", disc, number, title);
    }
    int disc, number;
    boolean favorite, video;
    boolean remote() {
        return id.startsWith("jf:");
    }
    String albumKey() {
        return remote() && !albumId.isEmpty() ? id.substring(0, id.lastIndexOf(':') + 1) + albumId
                                              : albumArtist + "\n" + album;
    }
    String serverId() {
        return id.substring(id.lastIndexOf(':') + 1);
    }
    JSONObject json() throws JSONException {
        return new JSONObject()
            .put("id", id)
            .put("title", title)
            .put("artist", artist)
            .put("album", album)
            .put("albumArtist", albumArtist)
            .put("albumId", albumId)
            .put("ext", ext)
            .put("uri", uri)
            .put("folder", folder)
            .put("image", image)
            .put("duration", duration)
            .put("bytes", bytes)
            .put("disc", disc)
            .put("number", number)
            .put("favorite", favorite)
            .put("video", video)
            .put("libraryId", libraryId)
            .put("seriesId", seriesId)
            .put("series", series)
            .put("sourceId", sourceId)
            .put("captions", captions)
            .put("resumeMs", resumeMs)
            .put("watched", watched)
            .put("lastPlayed", lastPlayed);
    }
    static Track from(JSONObject j) {
        Track t = new Track();
        t.id = j.optString("id");
        t.title = j.optString("title");
        t.artist = j.optString("artist");
        t.album = j.optString("album");
        t.albumArtist = j.optString("albumArtist");
        t.albumId = j.optString("albumId");
        t.ext = j.optString("ext");
        t.uri = j.optString("uri");
        t.folder = j.optString("folder");
        t.image = j.optString("image");
        t.duration = j.optLong("duration");
        t.bytes = j.optLong("bytes");
        t.disc = j.optInt("disc");
        t.number = j.optInt("number");
        t.favorite = j.optBoolean("favorite");
        t.video = j.optBoolean("video");
        t.libraryId = j.optString("libraryId");
        t.seriesId = j.optString("seriesId");
        t.series = j.optString("series");
        t.sourceId = j.optString("sourceId");
        if (j.optJSONArray("captions") != null)
            t.captions = j.optJSONArray("captions");
        t.resumeMs = j.optLong("resumeMs");
        t.watched = j.optBoolean("watched");
        t.lastPlayed = j.optLong("lastPlayed");
        return t;
    }
}
