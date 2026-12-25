package dev.mymedia;

import android.app.AlertDialog;
import android.widget.*;
import org.json.JSONObject;

final class SettingsScreen {
    private final MainActivity a;
    private final Library lib;
    String section = "";
    private ScrollView scroll;
    private int homePosition;
    private String lookupScope = "";

    SettingsScreen(MainActivity a) {
        this.a = a;
        lib = a.lib;
    }
    void reset() {
        section = "";
        scroll = null;
        homePosition = 0;
        lookupScope = "";
    }
    void open(String next) {
        if (section.isEmpty() && scroll != null)
            homePosition = scroll.getScrollY();
        section = next;
        scroll = null;
        a.screen();
    }
    void render() {
        int y = scroll != null ? scroll.getScrollY() : section.isEmpty() ? homePosition : 0;
        scroll = new ScrollView(a);
        a.stretch(a.body, scroll);
        LinearLayout s = a.col();
        scroll.addView(s);
        switch (section) {
            case "On this phone" -> {
                local(s, false);
                local(s, true);
            }
            case "Jellyfin libraries" -> {
                a.setting(s, "Music", "Save music to", a.folderLabel(), a::folder);
                if (!lib.scope().isEmpty())
                    a.setting(s, "", "Refresh music library",
                        a.syncing                ? "Refreshing…"
                            : a.status.isEmpty() ? "Check for songs and albums"
                                                 : a.status,
                        a::sync);
                a.setting(
                    s, "Movies and shows", "Save videos to", a.folderLabel("videoTree"), a.travel::folder);
                if (!lib.scope().isEmpty()) {
                    a.setting(s, "", "Video libraries", lib.videoLibraries().size() + " selected",
                        a.travel::libraries);
                    String pending =
                        lib.value("SELECT COUNT(*) FROM watch WHERE scope=? AND dirty=1", lib.scope());
                    if (!"0".equals(pending))
                        s.addView(
                            a.label(pending + " watch updates waiting to sync", 13, a.palette.notice, false));
                }
                int failed = 0;
                for (String error : a.jobs.values())
                    if (!error.isEmpty())
                        failed++;
                s.addView(a.label(a.saved.size() + " downloaded · " + (a.jobs.size() - failed) + " queued · "
                        + failed + " failed",
                    13, failed > 0 ? a.palette.notice : a.palette.secondary, false));
            }
            case "Podcasts" -> {
                a.setting(s, "Subscriptions", "Shows", "Manage subscriptions and automatic downloads",
                    () -> shows(false));
                a.setting(
                    s, "", "Archived shows", "Browse or restore archived subscriptions", () -> shows(true));
                a.setting(s, "Import", "Import OPML", "Add subscriptions from a feed list",
                    () -> a.hub.pick(MediaHub.OPML));
                a.setting(s, "", "Import database", "Restore compatible podcast history",
                    () -> a.hub.pick(MediaHub.DATABASE));
            }
            case "Audiobooks" -> {
                a.setting(
                    s, "Downloads", "Save audiobooks to", a.folderLabel("bookTree"), a.books::chooseFolder);
                ShelfApi shelf = new ShelfApi(lib);
                if (!shelf.scope.isEmpty())
                    a.setting(s, "Library", "Refresh and sync", "Update books and reading progress",
                        a.books::refresh);
            }
            case "Playback and travel" -> {
                a.setting(s, "Playback", "Offline mode",
                    lib.offline() ? "On · only media on this phone" : "Off · downloads play first", a::offline);
                a.replayGainSetting(s);
                a.setting(s, "Travel", "Ready for travel", "Check offline copies and pending downloads",
                    a.hub::travel);
            }
            case "History and backup" -> {
                a.setting(s, "History", "Playback statistics", "Listening time, history and streaks",
                    () -> a.hub.stats(""));
                a.setting(s, "Backup", "Back up MyMedia", "Export encrypted settings and history",
                    () -> a.hub.pick(MediaHub.BACKUP));
                a.setting(
                    s, "", "Restore MyMedia", "Import an encrypted backup", () -> a.hub.pick(MediaHub.RESTORE));
            }
            default -> home(s);
        }
        ScrollView current = scroll;
        if (y > 0)
            current.post(() -> current.scrollTo(0, y));
    }
    private void local(LinearLayout s, boolean video) {
        String media = video ? "Video" : "Music";
        a.setting(s, media, media + " folders", "Choose folders to browse on this phone",
            () -> PhoneFolders.manage(a, video));
        a.setting(s, "", media + " access", a.permitted(video) ? "Granted" : "Manage media access",
            () -> a.permissions(video));
    }
    private void shows(boolean archived) {
        a.hub.archived = archived;
        a.hub.show = "";
        a.hub.archiveShow = "";
        a.hub.filter = "Shows";
        a.page = "Podcasts";
        a.list = null;
        a.screen();
    }
    static String identity(boolean connected, String username, String base) {
        if (!connected)
            return "Not connected";
        return (username.isEmpty() ? "Connected" : username) + " · " + base;
    }
    private void home(LinearLayout s) {
        Jellyfin jf = new Jellyfin(lib);
        boolean signedIn = !lib.scope().isEmpty() && !jf.token.isEmpty();
        String name = lib.prefs.getString("jellyfinName", "");
        String jelly = identity(signedIn, name, jf.base);
        a.setting(s, "Accounts and servers", "Jellyfin", jelly, () -> {
            if (!signedIn) {
                a.login();
                return;
            }
            new AlertDialog.Builder(a)
                .setTitle("Jellyfin")
                .setMessage(jelly)
                .setPositiveButton("Switch account", (d, w) -> a.login())
                .setNeutralButton("Disconnect", (d, w) -> a.disconnectJellyfin())
                .setNegativeButton("Close", null)
                .show();
        });
        ShelfApi shelf = new ShelfApi(lib);
        String book = identity(!shelf.scope.isEmpty(), shelf.account.getString("user", ""), shelf.base);
        a.setting(s, "", "Audiobookshelf", book, () -> {
            if (shelf.scope.isEmpty()) {
                a.books.login();
                return;
            }
            new AlertDialog.Builder(a)
                .setTitle("Audiobookshelf")
                .setMessage(book)
                .setPositiveButton("Close", null)
                .setNeutralButton("Sign out", (d, w) -> a.books.signOut())
                .show();
        });
        GPodder g = new GPodder(lib);
        String cloud = identity(!g.base.isEmpty(), g.user, g.base);
        if (!g.base.isEmpty() && g.account.contains("error"))
            cloud += "\n" + g.account.getString("error", "");
        a.setting(s, "", "Nextcloud GPodderSync", cloud, a.hub::cloud);
        group(s, "Media libraries", "On this phone", "Local music and video folders");
        group(s, "", "Jellyfin libraries", "Music, movies and shows");
        group(s, "", "Podcasts", "Subscriptions, archived shows and imports");
        group(s, "", "Audiobooks", "Download folder and library sync");
        a.setting(s, "App", a.getString(R.string.theme_title), a.getString(a.palette.choice.label),
            this::chooseTheme);
        group(s, "", "Playback and travel", "Offline mode, ReplayGain and travel readiness");
        group(s, "", "History and backup", "Listening statistics, backup and restore");
        if (signedIn && name.isEmpty() && !lib.offline() && !lookupScope.equals(jf.scope))
            recoverName(jf);
    }
    private void chooseTheme() {
        Palette.Choice[] choices = Palette.Choice.values();
        String[] labels = new String[choices.length];
        for (int i = 0; i < choices.length; i++)
            labels[i] = a.getString(choices[i].label);
        new AlertDialog.Builder(a)
            .setTitle(R.string.theme_title)
            .setSingleChoiceItems(labels, a.palette.choice.ordinal(), (dialog, index) -> {
                dialog.dismiss();
                Palette.Choice choice = choices[index];
                if (choice == a.palette.choice) return;
                choice.save(lib.prefs);
                a.applyPalette(choice);
                a.screen();
            })
            .setNegativeButton(R.string.theme_cancel, null)
            .show();
    }
    private void group(LinearLayout s, String heading, String name, String summary) {
        a.setting(s, heading, name, summary, () -> open(name));
    }
    // Older versions kept Jellyfin's user ID, which is not the user's display name.
    private void recoverName(Jellyfin jf) {
        lookupScope = jf.scope;
        a.net.execute(() -> {
            try {
                JSONObject user = jf.json("/Users/Me", null);
                String name = user.optString("Name", "").trim();
                if (name.isEmpty() || !jf.user.equals(user.optString("Id")))
                    return;
                a.runOnUiThread(() -> {
                    if (!jf.scope.equals(lib.scope()))
                        return;
                    lib.prefs.edit().putString("jellyfinName", name).apply();
                    if (!a.isDestroyed() && a.page.equals("Settings") && section.isEmpty())
                        a.screen();
                });
            } catch (Exception unavailable) { /* Keep the address visible while offline. */
            }
        });
    }
}
