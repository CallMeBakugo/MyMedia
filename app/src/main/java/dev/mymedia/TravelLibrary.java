package dev.mymedia;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.text.format.Formatter;
import android.widget.*;
import java.util.*;
import org.json.*;

final class TravelLibrary {
    private final MainActivity a;
    private final Library lib;
    private boolean loading;
    String availability = "All titles";
    static final Comparator<Track> ORDER =
        Comparator.comparing((Track t) -> t.series, String.CASE_INSENSITIVE_ORDER)
            .thenComparingInt(t -> t.disc)
            .thenComparingInt(t -> t.number)
            .thenComparing(t -> t.title, String.CASE_INSENSITIVE_ORDER);
    TravelLibrary(MainActivity activity) {
        a = activity;
        lib = a.lib;
    }
    void tabs() {
        a.sectionTabs(new String[]{"Phone", "Movies", "Shows", "Downloads"}, a.videoTab, "Video source ", tab -> {
            a.videoTab = tab;
            if (tab.equals("Phone"))
                a.offerFolders(true);
            a.detail = "";
            a.search = "";
            a.list = null;
            a.screen();
        });
    }
    void render() {
        boolean downloads = a.videoTab.equals("Downloads"), shows = a.videoTab.equals("Shows");
        LinearLayout tools = a.line();
        a.pad(tools, 0, 6);
        if (shows && !a.detail.isEmpty() && !lib.offline())
            tools.addView(
                a.action("Download next 3", "Download next 3 unwatched episodes", this::nextThree, true));
        else if (!downloads && !lib.offline()) {
            tools.addView(a.action("Libraries", "Choose video libraries", this::libraries, false));
            a.gap(tools, 5);
            if (!lib.videoLibraries().isEmpty())
                tools.addView(
                    a.action(loading ? "Loading…" : "Refresh", "Refresh videos", this::sync, false));
        }
        if (!downloads && !lib.offline()) {
            a.gap(tools, 5);
            String[] choices = {"All titles", "Downloaded", "Not downloaded"};
            tools.addView(a.action(availability + " ▾", "Filter by download status",
                ()
                    -> new AlertDialog.Builder(a)
                        .setTitle("Download status")
                        .setItems(choices,
                            (d, w) -> {
                                availability = choices[w];
                                a.screen();
                            })
                        .show(),
                false));
        }
        if (tools.getChildCount() > 0) {
            a.fitLibraryTools(tools);
            a.body.addView(tools);
        }
        if (!a.search.isEmpty())
            a.body.addView(a.action("“" + a.search + "”  ×", "Clear search", () -> {
                a.search = "";
                a.screen();
            }, false));
        a.shown = new ArrayList<>();
        a.rows = new ArrayList<>();
        Set<String> enabled = lib.videoLibraries();
        for (Track t : a.serverVideos) {
            boolean saved = a.saved.containsKey(t.id);
            if (downloads) {
                if (!saved && !a.jobs.containsKey(t.id))
                    continue;
            } else if (!enabled.contains(t.libraryId) || shows == t.seriesId.isEmpty())
                continue;
            if (!downloads && !lib.offline()
                && (availability.equals("Downloaded") && !saved
                    || availability.equals("Not downloaded") && saved))
                continue;
            if (lib.offline() && !saved)
                continue;
            if (!a.detail.isEmpty() && !t.seriesId.equals(a.detail))
                continue;
            if (!(t.series + " " + t.title + " " + t.episodeName())
                    .toLowerCase(Locale.ROOT)
                    .contains(a.search.toLowerCase(Locale.ROOT)))
                continue;
            a.shown.add(t);
        }
        a.shown.sort(ORDER);
        if (shows && a.detail.isEmpty()) {
            Map<String, List<Track>> groups = new LinkedHashMap<>();
            for (Track t : a.shown) groups.computeIfAbsent(t.seriesId, k -> new ArrayList<>()).add(t);
            for (List<Track> group : groups.values()) {
                Track t = group.get(0);
                a.rows.add(
                    new MainActivity.Row(t.series, group.size() + " episodes", t.seriesId, group, true));
            }
        } else {
            for (Track t : a.shown) {
                String status = a.saved.containsKey(t.id) ? "Ready offline"
                    : a.jobs.containsKey(t.id)
                    ? (a.jobs.get(t.id).isEmpty() ? "Downloading / queued" : "Download failed")
                    : "Jellyfin";
                String progress = t.resumeMs > 0 ? "Resume " + MainActivity.time(t.resumeMs)
                    : t.watched                  ? "Watched"
                                                 : MainActivity.time(t.duration);
                String name = (downloads && !t.series.isEmpty() ? t.series + " · " : "") + t.episodeName();
                a.rows.add(new MainActivity.Row(
                    name, status + " · " + progress, t.id, Collections.singletonList(t), false));
            }
        }
        if (a.rows.isEmpty()) {
            String msg = downloads  ? "No travel downloads"
                : lib.offline()     ? "No matching downloads"
                : enabled.isEmpty() ? "Choose your Jellyfin video libraries"
                : loading           ? "Loading videos…"
                                    : "No matching titles";
            a.body.addView(a.label(msg, 17, a.palette.secondary, false));
        } else
            a.showRows(true);
    }
    void libraries() {
        if (lib.offline()) {
            a.toast("Turn off offline mode to choose libraries.");
            return;
        }
        if (lib.scope().isEmpty()) {
            a.login();
            return;
        }
        Jellyfin api = new Jellyfin(lib);
        a.net.execute(() -> {
            try {
                JSONArray views = api.views();
                List<String> ids = new ArrayList<>(), names = new ArrayList<>();
                for (int i = 0; i < views.length(); i++) {
                    JSONObject view = views.getJSONObject(i);
                    if (Jellyfin.videoLibrary(view.optString("CollectionType"))) {
                        ids.add(view.getString("Id"));
                        names.add(view.optString("Name", "Video library"));
                    }
                }
                a.runOnUiThread(() -> {
                    if (a.isDestroyed() || !api.scope.equals(lib.scope()))
                        return;
                    if (ids.isEmpty()) {
                        a.toast("This account has no visible movie or TV libraries.");
                        return;
                    }
                    boolean[] checked = new boolean[ids.size()];
                    Set<String> selected = lib.videoLibraries();
                    for (int i = 0; i < ids.size(); i++) checked[i] = selected.contains(ids.get(i));
                    new AlertDialog.Builder(a)
                        .setTitle("Video libraries")
                        .setMultiChoiceItems(
                            names.toArray(new String[0]), checked, (d, w, on) -> checked[w] = on)
                        .setPositiveButton("Save",
                            (d, w) -> {
                                Set<String> enabled = new HashSet<>();
                                for (int i = 0; i < ids.size(); i++)
                                    if (checked[i])
                                        enabled.add(ids.get(i));
                                lib.prefs.edit().putStringSet("videoLibraries:" + api.scope, enabled).apply();
                                a.detail = "";
                                sync();
                            })
                        .setNegativeButton("Cancel", null)
                        .show();
                });
            } catch (Exception e) {
                a.runOnUiThread(() -> a.toast(Downloads.message(e)));
            }
        });
    }
    private int revision;
    void sync() {
        if (lib.offline() || lib.scope().isEmpty())
            return;
        int request = ++revision;
        Jellyfin api = new Jellyfin(lib);
        Set<String> enabled = new HashSet<>(lib.videoLibraries());
        loading = true;
        a.screen();
        a.net.execute(() -> {
            try {
                List<Track> items = enabled.isEmpty() ? Collections.emptyList() : api.catalog(enabled);
                if (api.scope.equals(lib.scope()) && enabled.equals(lib.videoLibraries()))
                    lib.replace(api.scope, items, true);
            } catch (Exception e) {
                a.runOnUiThread(() -> a.toast(Downloads.message(e)));
            }
            a.runOnUiThread(() -> {
                if (!a.isDestroyed() && request == revision) {
                    loading = false;
                    a.refresh();
                }
            });
        });
    }
    void options(Track t) {
        List<String> actions = new ArrayList<>();
        actions.add("Play");
        if (a.saved.containsKey(t.id)) {
            actions.add("Preview offline copy");
            actions.add("Remove download");
        } else if (!lib.offline())
            actions.add(a.jobs.containsKey(t.id)
                    ? a.jobs.get(t.id).isEmpty() ? "Download queued" : "Retry download"
                    : "Download");
        new AlertDialog.Builder(a)
            .setTitle(t.episodeName())
            .setItems(actions.toArray(new String[0]),
                (d, w) -> {
                    switch (actions.get(w)) {
                        case "Play":
                            play(t, false);
                            break;
                        case "Preview offline copy":
                            play(t, true);
                            break;
                        case "Remove download":
                            a.remove(t);
                            break;
                        case "Download queued":
                            a.toast("This title is queued for download.");
                            break;
                        default:
                            if (a.jobs.containsKey(t.id))
                                a.toast(a.jobs.get(t.id));
                            download(Collections.singletonList(t));
                    }
                })
            .show();
    }
    void play(Track t, boolean preview) {
        if (!a.saved.containsKey(t.id) && (lib.offline() || !lib.videoLibraries().contains(t.libraryId))) {
            a.toast("This video is unavailable.");
            return;
        }
        if (a.music != null)
            a.music.player.pause();
        a.startActivity(new Intent(a, VideoActivity.class).putExtra("id", t.id).putExtra("preview", preview));
    }
    void nextThree() {
        List<Track> next = new ArrayList<>();
        for (Track t : a.shown)
            if (!t.watched) {
                next.add(t);
                if (next.size() == 3)
                    break;
            }
        if (next.isEmpty()) {
            a.toast("No unwatched episodes in this show.");
            return;
        }
        download(next);
    }
    void folder() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                          .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                          .putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                              DocumentsContract.buildDocumentUri(
                                  "com.android.externalstorage.documents", "primary:Movies"));
        a.startActivityForResult(pick, 13);
    }
    void download(List<Track> candidates) {
        List<Track> items = new ArrayList<>();
        for (Track t : candidates)
            if (!a.saved.containsKey(t.id) && (!a.jobs.containsKey(t.id) || !a.jobs.get(t.id).isEmpty()))
                items.add(t);
        if (items.isEmpty()) {
            a.toast("These titles are already downloaded or queued.");
            return;
        }
        Set<String> labels = new LinkedHashSet<>();
        for (Track t : items) {
            for (int i = 0; i < t.captions.length(); i++)
                labels.add(t.captions.optJSONObject(i).optString("label"));
        }
        Set<String> chosen = new HashSet<>();
        String[] choices = labels.toArray(new String[0]);
        LinearLayout panel = a.col();
        a.pad(panel, 16, 6);
        TextView extra = a.label("", 13, a.palette.secondary, false);
        panel.addView(extra);
        if (choices.length > 0)
            panel.addView(a.label("Include external subtitles", 14, a.palette.accent, true));
        List<CheckBox> boxes = new ArrayList<>();
        for (String choice : choices) {
            CheckBox box = new CheckBox(a);
            box.setText(choice);
            panel.addView(box);
            boxes.add(box);
        }
        Jellyfin api = new Jellyfin(lib);
        Map<String, DownloadPrompt.Size> sidecars = new HashMap<>();
        DownloadPrompt.show(a, items.size() == 1 ? items.get(0).episodeName() : items.size() + " episodes",
            panel,
            ()
                -> {
                DownloadPrompt.Size media = api.downloadSize(items);
                for (Track t : items)
                    for (int i = 0; i < t.captions.length(); i++) {
                        if (Thread.currentThread().isInterrupted())
                            throw new java.io.InterruptedIOException();
                        JSONObject c = t.captions.getJSONObject(i);
                        long bytes = -1;
                        try {
                            bytes = DownloadPrompt.head(api.connection(
                                VideoCaptions.path(t.serverId(), c.getString("source"), c.getInt("index"))));
                        } catch (java.io.IOException unavailable) {
                        }
                        sidecars.computeIfAbsent(c.getString("label"), key -> new DownloadPrompt.Size())
                            .add(bytes);
                    }
                return media;
            },
            (media, message)
                -> {
                extra.setText(media.unknown == 0 ? "Allow " + Formatter.formatFileSize(a, media.largest)
                            + " extra temporary space during transfer."
                                                 : "Extra temporary space is needed during transfer.");
                Runnable update = () -> {
                    DownloadPrompt.Size total = new DownloadPrompt.Size();
                    total.include(media);
                    chosen.clear();
                    for (CheckBox box : boxes)
                        if (box.isChecked()) {
                            String label = box.getText().toString();
                            chosen.add(label);
                            DownloadPrompt.Size sidecar = sidecars.get(label);
                            if (sidecar != null)
                                total.include(sidecar);
                            else
                                total.add(-1);
                        }
                    message.setText(total.message(a));
                };
                for (CheckBox box : boxes) box.setOnCheckedChangeListener((v, checked) -> update.run());
                update.run();
            },
            () -> {
                Map<String, JSONArray> selection = new HashMap<>();
                for (Track t : items) {
                    JSONArray caps = new JSONArray();
                    for (int i = 0; i < t.captions.length(); i++) {
                        JSONObject c = t.captions.optJSONObject(i);
                        if (chosen.contains(c.optString("label")))
                            caps.put(c);
                    }
                    selection.put(t.id, caps);
                }
                a.saveJellyfin(items, selection, true);
            });
    }
}
