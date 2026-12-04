package dev.mymedia;

import android.net.Uri;
import org.json.JSONException;
import org.json.JSONObject;

final class Track {
    String id = "", title = "", artist = "", album = "", albumArtist = "", albumId = "", ext = "", uri = "",
           folder = "", image = "";
    long duration, bytes;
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
            .put("video", video);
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
        return t;
    }
}
