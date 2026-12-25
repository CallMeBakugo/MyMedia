package dev.mymedia;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

final class MediaHub {
    final MainActivity a;
    final Library lib;
    final Podcasts pod;
    String filter = "Inbox", show = "", archiveShow = "";
    boolean archived;
    static final int OPML = 51, DATABASE = 52, BACKUP = 53, RESTORE = 54;
    MediaHub(MainActivity a) {
        this.a = a;
        lib = a.lib;
        pod = new Podcasts(lib);
    }
    static String episodeSubtitle(String show, long seconds) {
        String duration = seconds > 0 ? MainActivity.time(seconds * 1000) : "Duration unknown";
        return duration + " · " + show;
    }
    void button(LinearLayout row, String title, Runnable run) {
        row.addView(a.action(title, title, run, false));
    }
    LinearLayout refreshPanel;
    TextView refreshText;
    ProgressBar progress;
    void refreshProgress() {
        if (refreshPanel == null)
            return;
        PodcastJobs.Progress p = PodcastJobs.progress;
        refreshPanel.setVisibility(p == null ? View.GONE : View.VISIBLE);
        if (p != null) {
            refreshText.setText("Refreshing podcasts · " + p.done() + " of " + p.total());
            progress.setMax(Math.max(1, p.total()));
            progress.setProgress(p.done());
        }
    }
    android.os.Parcelable inboxScroll;
    PodcastInbox inboxList;
    void redraw() {
        if (inboxList == null || !inboxList.deferRedraw())
            a.screen();
    }
    boolean checkedDownloadDurations;
    void podcasts() {
        if (!checkedDownloadDurations) {
            checkedDownloadDurations = true;
            a.io.execute(pod::fillDownloadDurations);
        }
        refreshPanel = a.col();
        refreshText = a.label("", 14, a.palette.accent, false);
        progress = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        refreshPanel.addView(refreshText);
        refreshPanel.addView(progress);
        a.body.addView(refreshPanel);
        refreshProgress();
        if (!show.isEmpty() && !"1".equals(lib.value("SELECT subscribed FROM feeds WHERE id=?", show)))
            show = "";
        if (archived && !archiveShow.isEmpty()
            && !String.valueOf(Podcasts.ARCHIVED).equals(lib.value("SELECT subscribed FROM feeds WHERE id=?", archiveShow)))
            archiveShow = "";
        String selected = archived ? archiveShow : show;
        if (!archived) a.sectionTabs(new String[]{"Inbox", "Shows", "Downloads"}, filter, "", name -> {
            filter = name;
            show = "";
            a.screen();
        });
        if (archived || !selected.isEmpty()) {
            String feed = selected;
            LinearLayout row = a.line();
            a.body.addView(row);
            a.headerAction(row, R.drawable.nav_back, archived ? (feed.isEmpty() ? "Back to podcasts" : "Back to archived shows")
                : "Back to shows", this::back);
            TextView title = a.label(feed.isEmpty() ? "Archived" : lib.value("SELECT title FROM feeds WHERE id=?", feed), 20, a.palette.text, true);
            title.setMaxLines(2);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            a.weight(row, title);
            if (!feed.isEmpty()) {
                LinearLayout controls = a.line();
                a.body.addView(controls);
                if (archived) button(controls, "Restore to Shows", () -> {
                    pod.restoreShow(feed);
                    archiveShow = "";
                    PodcastJobs.schedule(lib);
                    a.screen();
                    a.toast("Restored to Shows.");
                });
                else {
                    button(controls, "Show settings", () -> options(feed));
                    a.gap(controls, 8);
                    button(controls, "Unsubscribe", () -> unsubscribe(feed));
                }
            }
        }
        if (!archived && selected.isEmpty() && filter.equals("Downloads")) {
            List<String> pending = new ArrayList<>(), labels = new ArrayList<>();
            try (Cursor c = pod.db.rawQuery(
                     "SELECT id,title,error FROM episodes WHERE wanted>0 OR error<>'' ORDER BY published DESC",
                     null)) {
                while (c.moveToNext()) {
                    pending.add(c.getString(0));
                    labels.add(c.getString(1)
                        + (c.getString(2).isEmpty() ? " · Queued" : "\nFailed · " + c.getString(2)));
                }
            }
            if (!pending.isEmpty())
                a.body.addView(a.action("Pending downloads · " + pending.size(), "Pending downloads",
                    ()
                        -> new AlertDialog.Builder(a)
                            .setTitle("Pending downloads")
                            .setItems(labels.toArray(new String[0]), (d, i) -> episode(pending.get(i)))
                            .setNegativeButton("Close", null)
                            .setNeutralButton("Clear pending",
                                (d, w)
                                    -> new AlertDialog.Builder(a)
                                        .setTitle("Clear pending downloads?")
                                        .setMessage("Cancel queued and in-progress podcast downloads and clear "
                                                    + "failed requests. Completed episodes stay on your phone.")
                                        .setNegativeButton("Cancel", null)
                                        .setPositiveButton("Clear pending",
                                            (confirm, choice) -> {
                                                int cleared = pod.clearPendingDownloads();
                                                PodcastJobs.schedule(lib);
                                                lib.changed();
                                                redraw();
                                                a.toast(
                                                    quantity(cleared, "request cleared", "requests cleared"));
                                            })
                                        .show())
                            .show(),
                    false));
            if (a.music != null)
                new PodcastQueue(a).embed(a.body);
            return;
        }
        boolean feeds = (archived || filter.equals("Shows")) && selected.isEmpty();
        List<String> ids = new ArrayList<>(), titles = new ArrayList<>(), details = new ArrayList<>();
        Set<String> copies = feeds ? Collections.emptySet() : pod.copies();
        if (feeds) {
            try (Cursor c = pod.db.rawQuery(
                     archived ? "SELECT id,title,(SELECT COUNT(*) FROM episodes WHERE feed=feeds.id) FROM feeds "
                         + "WHERE subscribed=2 ORDER BY title COLLATE NOCASE"
                         : "SELECT id,title,automatic,checked,error FROM feeds WHERE subscribed=1 ORDER BY title COLLATE NOCASE",
                     null)) {
                while (c.moveToNext()) {
                    ids.add(c.getString(0));
                    titles.add(c.getString(1));
                    if (archived) {
                        details.add(quantity(c.getInt(2), "episode", "episodes"));
                        continue;
                    }
                    long stamp = c.getLong(3);
                    details.add((c.getInt(2) > 0 ? "Automatic downloads" : "Inbox only") + " · "
                        + (!c.getString(4).isEmpty() ? c.getString(4)
                                : stamp <= 1         ? "Awaiting refresh"
                                                     : "Checked "
                                    + java.text.DateFormat.getDateTimeInstance().format(new Date(stamp))));
                }
            }
        } else {
            String clause = !selected.isEmpty() ? "WHERE feed=?" : filter.equals("Inbox") ? "WHERE inbox=1 AND f.subscribed=1" : "";
            try (
                Cursor c = pod.db.rawQuery("SELECT e.id,e.title,f.title,e.played,e.position,e.wanted,e.error,"
                                           + Podcasts.DISPLAY_DURATION + " "
                                           + "FROM episodes e JOIN feeds f ON f.id=e.feed "
                        + clause + " ORDER BY published DESC,e.rowid ASC",
                    selected.isEmpty() ? null : new String[] {selected})) {
                while (c.moveToNext()) {
                    String id = c.getString(0);
                    boolean downloaded = copies.contains(id);
                    if (!archived && filter.equals("Downloads") && !downloaded && c.getInt(5) == 0
                        && c.getString(6).isEmpty())
                        continue;
                    ids.add(id);
                    titles.add(c.getString(1));
                    String state = !c.getString(6).isEmpty() ? "Download failed"
                        : downloaded                         ? "On phone"
                        : c.getInt(5) > 0                    ? "Queued"
                                                             : "";
                    details.add(episodeSubtitle(c.getString(2), c.getLong(7)) + " · "
                        + (c.getInt(3) > 0         ? "Played"
                                : c.getLong(4) > 0 ? "Resume " + MainActivity.time(c.getLong(4))
                                                   : "Unplayed")
                        + (state.isEmpty() ? "" : " · " + state));
                }
            }
        }
        if (ids.isEmpty()) {
            a.gap(a.body, 16);
            a.body.addView(a.label(feeds && archived ? "No archived shows yet."
                    : feeds ? "Add a feed or import your subscriptions."
                    : filter.equals("Inbox") ? "Your inbox is clear."
                                             : "No episodes here yet.",
                16, a.palette.secondary, false));
        } else if (!archived && selected.isEmpty() && filter.equals("Inbox")) {
            a.stretch(a.body, new PodcastInbox(this, ids, titles, details));
        } else {
            ListView list = new ListView(a);
            a.stretch(a.body, list);
            list.setAdapter(new BaseAdapter() {
                public int getCount() {
                    return ids.size();
                }
                public Object getItem(int i) {
                    return ids.get(i);
                }
                public long getItemId(int i) {
                    return i;
                }
                public View getView(int i, View old, ViewGroup parent) {
                    LinearLayout row = a.col();
                    a.pad(row, 4, 10);
                    row.addView(a.label(titles.get(i), 16, a.palette.text, true));
                    row.addView(a.label(details.get(i), 13, a.palette.secondary, false));
                    return row;
                }
            });
            list.setOnItemClickListener((p, v, i, l) -> {
                if (feeds) {
                    if (archived) archiveShow = ids.get(i);
                    else show = ids.get(i);
                    a.screen();
                } else
                    episode(ids.get(i));
            });
        }
    }
    boolean back() {
        if (archived && !archiveShow.isEmpty()) archiveShow = "";
        else if (archived) archived = false;
        else if (!show.isEmpty()) show = "";
        else return false;
        a.screen();
        return true;
    }
    void menu() {
        List<String> entries = new ArrayList<>(Arrays.asList("Podcast queue", "Archived", "Refresh now"));
        if (!new GPodder(lib).base.isEmpty())
            entries.add("Sync with Nextcloud");
        entries.addAll(Arrays.asList("Clear inbox", "Ready for travel", "Import OPML", "Import database"));
        String[] choices = entries.toArray(new String[0]);
        new AlertDialog.Builder(a)
            .setTitle("Podcast actions")
            .setItems(choices, (dialog, index) -> {
                switch (choices[index]) {
                    case "Refresh now" -> refresh();
                    case "Sync with Nextcloud" -> cloudSync();
                    case "Podcast queue" -> queue(true);
                    case "Archived" -> {
                        archived = true;
                        archiveShow = "";
                        a.screen();
                    }
                    case "Clear inbox" -> clearInbox();
                    case "Import OPML" -> pick(OPML);
                    case "Import database" -> pick(DATABASE);
                    case "Ready for travel" -> travel();
                }
            }).show();
    }
    void clearInbox() {
        new AlertDialog.Builder(a)
            .setTitle("Clear the entire inbox?")
            .setMessage("Dismiss all inbox episodes across your shows. You can still find them under Shows.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clear inbox", (d, w) -> {
                pod.clearInbox();
                a.screen();
                a.toast("Inbox cleared.");
            }).show();
    }
    void unsubscribe(String feed) {
        String title = lib.value("SELECT title FROM feeds WHERE id=?", feed);
        new AlertDialog.Builder(a)
            .setTitle("Unsubscribe from " + title + "?")
            .setMessage("Stop updates and dismiss this show’s inbox episodes. Your downloads, queue and listening history stay available.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Unsubscribe", (d, w) -> {
                pod.unsubscribe(feed);
                show = "";
                filter = "Shows";
                PodcastJobs.schedule(lib);
                a.screen();
                a.toast("Unsubscribed.");
            }).show();
    }
    void refresh() {
        if (lib.offline()) {
            a.toast("Offline mode is on.");
            return;
        }
        if (PodcastJobs.progress != null) {
            refreshProgress();
            return;
        }
        task(()
                 -> PodcastJobs.refreshAll(pod) == 0
                ? "Subscriptions refreshed."
                : "Some subscriptions need attention. Open Shows for details.");
    }
    interface Task {
        String run() throws Exception;
    }
    void task(Task task) {
        a.net.execute(() -> {
            String result;
            try {
                result = task.run();
            } catch (java.security.GeneralSecurityException ex) {
                result = "Incorrect backup passphrase or damaged backup.";
            } catch (Exception ex) {
                result = "Could not complete this request. Check the file, access details and connection.";
            }
            String text = result;
            a.runOnUiThread(() -> {
                if (!a.isDestroyed()) {
                    a.toast(text);
                    a.refresh();
                }
            });
        });
    }
    boolean cloudBusy;
    void cloud() {
        GPodder g = new GPodder(lib);
        if (g.base.isEmpty()) {
            cloudAccount(g);
            return;
        }
        new AlertDialog.Builder(a)
            .setTitle("Nextcloud GPodderSync")
            .setMessage(g.user + " · " + g.base + "\n"
                + g.account.getString("error",
                    g.account.getLong("last", 0) > 0
                        ? "Last synced "
                            + java.text.DateFormat.getDateTimeInstance().format(
                                new Date(g.account.getLong("last", 0)))
                        : "Subscriptions and playback progress sync hourly while online."))
            .setPositiveButton("Sync now", (d, w) -> cloudSync())
            .setNeutralButton("Account", (d, w) -> cloudAccount(g))
            .setNegativeButton("Close", null)
            .show();
    }
    void cloudSync() {
        if (lib.offline()) {
            a.toast("Offline mode is on.");
            return;
        }
        if (cloudBusy) {
            a.toast("Podcast sync is running.");
            return;
        }
        cloudBusy = true;
        a.toast("Syncing podcasts with Nextcloud…");
        task(() -> {
            try {
                return GPodder.sync(lib);
            } catch (java.io.IOException e) {
                return e.getMessage();
            } finally {
                a.runOnUiThread(() -> cloudBusy = false);
            }
        });
    }
    void cloudAccount(GPodder g) {
        LinearLayout form = a.col();
        a.pad(form, 20, 4);
        EditText url = a.input("Nextcloud HTTPS address"), user = a.input("Username"),
                 pass = password("Nextcloud app password");
        url.setText(g.base);
        user.setText(g.user);
        form.addView(url);
        form.addView(user);
        form.addView(pass);
        AlertDialog.Builder setup =
            new AlertDialog.Builder(a)
                .setTitle("Nextcloud GPodderSync")
                .setMessage(
                    "Enable GPodderSync in Nextcloud and create an app password in Security. Connecting syncs "
                    + "subscription URLs, including private feeds, and episode progress to this account.")
                .setView(form)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Connect", null);
        if (!g.base.isEmpty())
            setup.setNeutralButton("Disconnect", (d, w) -> changeCloud("", "", ""));
        AlertDialog dialog = setup.create();
        dialog.setOnShowListener(d -> dialog.getButton(-1).setOnClickListener(v -> {
            try {
                String base = GPodder.server(url.getText().toString()), name = user.getText().toString().trim();
                String secret = pass.getText().toString();
                if (name.isEmpty() || secret.isEmpty()) {
                    pass.setError("Enter your username and app password.");
                    return;
                }
                dialog.dismiss();
                changeCloud(base, name, secret);
            } catch (IOException e) {
                url.setError("Enter your Nextcloud HTTPS address, including its base path.");
            }
        }));
        dialog.show();
    }
    void changeCloud(String base, String user, String pass) {
        a.net.execute(() -> {
            GPodder.configure(lib, base, user, pass);
            PodcastJobs.schedule(lib);
            a.runOnUiThread(() -> {
                if (!a.isDestroyed()) {
                    a.screen();
                    if (!base.isEmpty())
                        cloudSync();
                }
            });
        });
    }
    void subscribe() {
        credentials("");
    }
    void credentials(String existing) {
        if (lib.offline()) {
            a.toast("Turn off offline mode to connect a feed.");
            return;
        }
        LinearLayout form = a.col();
        a.pad(form, 18, 8);
        EditText url = a.input("HTTPS feed or private Patreon RSS link"),
                 login = a.input("Feed username (optional)"), pass = password("Feed password (optional)");
        CheckBox clear = new CheckBox(a);
        if (!existing.isEmpty()) {
            url.setText(Secrets.open(existing + ":url", lib.value("SELECT url FROM feeds WHERE id=?", existing)));
            url.setEnabled(false);
            login.setText(Secrets.open(existing + ":login", lib.value("SELECT login FROM feeds WHERE id=?", existing)));
        }
        form.addView(url);
        form.addView(login);
        form.addView(pass);
        if (!existing.isEmpty() && "1".equals(lib.value("SELECT password<>'' FROM feeds WHERE id=?", existing))) {
            pass.setHint(R.string.keep_feed_password);
            clear.setText(R.string.clear_feed_password);
            clear.setOnCheckedChangeListener((button, checked) -> pass.setEnabled(!checked));
            form.addView(clear);
        }
        CheckBox auto = new CheckBox(a);
        auto.setText("Auto-download new episodes on unmetered networks");
        auto.setChecked("1".equals(lib.value("SELECT automatic FROM feeds WHERE id=?", existing)));
        form.addView(auto);
        new AlertDialog.Builder(a)
            .setTitle(existing.isEmpty() ? "Add podcast" : "Feed access")
            .setMessage("For Patreon, copy the link under Listen in other podcast apps. Only enter a "
                        + "password for feeds that require one.")
            .setView(form)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save",
                (d, w) -> {
                    String address = url.getText().toString().trim(), user = login.getText().toString(),
                           pw = pass.getText().toString();
                    boolean automatic = auto.isChecked(), removePassword = clear.isChecked();
                    task(() -> {
                        String id = existing;
                        if (id.isEmpty())
                            id = pod.subscribe(address, user, pw, automatic);
                        else
                            pod.editAccess(id, user, pw, removePassword, automatic);
                        try {
                            pod.refresh(id);
                        } catch (Exception e) {
                            pod.db.execSQL("UPDATE feeds SET error=? WHERE id=?",
                                new Object[] {PodcastJobs.failure(e), id});
                            throw e;
                        } finally {
                            PodcastJobs.schedule(lib);
                        }
                        return "Subscription updated.";
                    });
                })
            .show();
    }
    EditText password(String hint) {
        EditText input = a.input(hint);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        return input;
    }
    void options(String feed) {
        boolean automatic = "1".equals(lib.value("SELECT automatic FROM feeds WHERE id=?", feed));
        new AlertDialog.Builder(a)
            .setTitle("Subscription")
            .setItems(new String[] {automatic ? "Switch to inbox only" : "Auto-download new episodes",
                          "Feed access", "Archive show"},
                (d, w) -> {
                    if (w == 2) {
                        new AlertDialog.Builder(a).setTitle("Archive this show?")
                            .setMessage("Move this show to Archived and stop checking for new episodes. You can still browse its episodes and restore it anytime.")
                            .setNegativeButton("Cancel", null).setPositiveButton("Archive", (dialog, which) -> {
                                pod.archive(feed);
                                show = "";
                                PodcastJobs.schedule(lib);
                                a.screen();
                                a.toast("Show archived.");
                            }).show();
                        return;
                    }
                    if (w == 1) {
                        credentials(feed);
                        return;
                    }
                    pod.db.execSQL(
                        "UPDATE feeds SET automatic=? WHERE id=?", new Object[] {automatic ? 0 : 1, feed});
                    if (automatic)
                        pod.db.execSQL(
                            "UPDATE episodes SET wanted=0 WHERE wanted=1 AND feed=?", new Object[] {feed});
                    PodcastJobs.schedule(lib);
                    a.screen();
                })
            .show();
    }
    void queue(boolean spoken) {
        if (a.music == null)
            return;
        if (spoken) {
            new PodcastQueue(a).show();
            return;
        }
        List<Track> q = a.music.spoken || a.music.reading ? a.music.stored(false) : a.music.queue;
        if (q.isEmpty()) {
            a.toast("Music queue is empty.");
            return;
        }
        String[] titles = q.stream().map(t -> t.title).toArray(String[] ::new);
        new AlertDialog.Builder(a)
            .setTitle("Music queue")
            .setItems(titles,
                (d, i) -> {
                    if (a.music == null)
                        return;
                    a.startService(new Intent(a, MusicService.class));
                    a.music.switchQueue(false);
                    if (i != a.music.player.getCurrentMediaItemIndex())
                        a.music.player.seekTo(i, 0);
                    a.music.player.prepare();
                    a.music.player.play();
                })
            .setNegativeButton("Close", null)
            .show();
    }
    void inboxAction(String id, boolean download) {
        if (download) {
            downloadEpisode(id, false);
            return;
        }
        pod.db.execSQL("UPDATE episodes SET inbox=0,wanted=CASE WHEN wanted=1 THEN 0 ELSE wanted END WHERE id=?",
            new Object[] {id});
        a.toast("Dismissed from inbox.");
        PodcastJobs.schedule(lib);
        redraw();
    }
    private void downloadEpisode(String id, boolean confirmed) {
        switch (pod.chooseDownload(id, confirmed)) {
            case CONFIRM -> {
                DownloadPrompt.show(a, pod.episode(id).title, () -> {
                    DownloadPrompt.Size size = new DownloadPrompt.Size();
                    size.add(pod.downloadSize(id));
                    return size;
                }, () -> downloadEpisode(id, true));
                return;
            }
            case ON_PHONE -> a.toast("Already downloaded.");
            case ALREADY_QUEUED -> a.toast("Already queued for download.");
            case QUEUED -> a.toast(lib.offline() ? "Queued for when offline mode is off." : "Queued for download.");
        }
        PodcastJobs.schedule(lib);
        redraw();
    }
    void episode(String id) {
        Track t = pod.episode(id);
        boolean ready = pod.ready(id),
                played = "1".equals(lib.value("SELECT played FROM episodes WHERE id=?", id));
        ArrayList<String> choices = new ArrayList<>();
        if (ready || !lib.offline()) {
            choices.add("Play now");
            choices.add("Add to podcast queue");
        }
        choices.add("Show notes");
        String pending = lib.value("SELECT wanted FROM episodes WHERE id=?", id);
        if (ready)
            choices.add("Remove download");
        else {
            if (pending.equals("0") || !lib.value("SELECT error FROM episodes WHERE id=?", id).isEmpty())
                choices.add("Download episode");
            if (!pending.equals("0"))
                choices.add("Cancel download");
        }
        choices.add(played ? "Mark unplayed" : "Mark played");
        choices.add("Dismiss from inbox");
        new AlertDialog.Builder(a)
            .setTitle(t.title)
            .setItems(choices.toArray(new String[0]),
                (d, i) -> {
                    switch (choices.get(i)) {
                        case "Show notes":
                            EpisodeNotes.show(a, id);
                            return;
                        case "Play now":
                            if (a.music != null) {
                                a.startService(new Intent(a, MusicService.class));
                                a.music.playEpisode(t);
                            }
                            break;
                        case "Add to podcast queue":
                            if (a.music != null) {
                                a.music.enqueue(t, false);
                                a.toast("Added to podcast queue.");
                            }
                            break;
                        case "Cancel download":
                        case "Remove download":
                            pod.remove(id, false);
                            break;
                        case "Download episode":
                            inboxAction(id, true);
                            return;
                        case "Mark played":
                            pod.db.execSQL("UPDATE episodes SET "
                                           + "played=1,position=0,inbox=0,wanted=0,error='' WHERE id=?",
                                new Object[] {id});
                            break;
                        case "Mark unplayed":
                            pod.db.execSQL(
                                "UPDATE episodes SET played=0,position=0 WHERE id=?", new Object[] {id});
                            break;
                        case "Dismiss from inbox":
                            inboxAction(id, false);
                            return;
                    }
                    PodcastJobs.schedule(lib);
                    a.screen();
                })
            .show();
    }
    static String quantity(int n, String one, String many) {
        return n + " " + (n == 1 ? one : many);
    }
    void travel() {
        a.io.execute(() -> {
            Map<String, String> ready = lib.available();
            Map<String, String> allCopies = new HashMap<>();
            int songs = 0, movies = 0, tv = 0, podcasts = 0, local = 0, missing = 0;
            try (Cursor c = pod.db.rawQuery("SELECT id,uri FROM copies", null)) {
                while (c.moveToNext())
                    allCopies.put(c.getString(0), c.getString(1));
            }
            for (Track t : lib.remoteTracks(false)) {
                if (!ready.containsKey(t.id)) {
                    if (allCopies.containsKey(t.id))
                        missing++;
                    continue;
                }
                if (!t.video)
                    songs++;
                else if (t.seriesId.isEmpty())
                    movies++;
                else
                    tv++;
            }
            for (Track t : lib.device(false, allCopies.values()))
                if (lib.readable(t.uri))
                    songs++;
            for (Track t : lib.device(true, allCopies.values()))
                if (lib.readable(t.uri))
                    local++;
            Set<String> episodesOnPhone = pod.copies();
            int pending = 0, failed = 0;
            for (String error : lib.jobStates().values())
                if (error.isEmpty())
                    pending++;
                else
                    failed++;
            try (Cursor c = pod.db.rawQuery("SELECT id,wanted,error FROM episodes", null)) {
                while (c.moveToNext()) {
                    if (episodesOnPhone.contains(c.getString(0)))
                        podcasts++;
                    if (!c.getString(2).isEmpty())
                        failed++;
                    else if (c.getInt(1) > 0)
                        pending++;
                }
            }
            BookLibrary books = new BookLibrary(lib);
            int audiobooks = 0;
            for (BookLibrary.Book book : books.list()) {
                if (books.ready(book))
                    audiobooks++;
                else if (!lib.value("SELECT id FROM book_files WHERE book=? LIMIT 1", book.id()).isEmpty()
                    && lib.value("SELECT id FROM book_jobs WHERE id=?", book.id()).isEmpty())
                    missing++;
            }
            try (Cursor c = books.db.rawQuery(
                     "SELECT error FROM book_jobs j JOIN books b ON j.id=b.id WHERE b.scope=?",
                     new String[] {books.api.scope})) {
                while (c.moveToNext()) {
                    if (c.getString(0).isEmpty())
                        pending++;
                    else
                        failed++;
                }
            }
            String result = quantity(songs, "song", "songs") + "\n"
                + quantity(podcasts, "podcast episode", "podcast episodes") + "\n"
                + quantity(audiobooks, "audiobook", "audiobooks") + "\n" + quantity(movies, "movie", "movies")
                + "\n" + quantity(tv, "TV episode", "TV episodes") + "\n"
                + quantity(local, "local video", "local videos") + "\n\n" + pending
                + " queued or downloading · " + failed + " failed · " + missing
                + " missing copies or subtitles"
                + (a.permitted(false) ? "" : "\nAllow music access in Settings to include local songs.")
                + (a.permitted(true) ? "" : "\nAllow video access in Settings to include local videos.");
            a.runOnUiThread(() -> {
                if (!a.isDestroyed())
                    new AlertDialog.Builder(a)
                        .setTitle("Ready for travel")
                        .setMessage(result)
                        .setPositiveButton("Done", null)
                        .show();
            });
        });
    }
    void stats(String period) {
        if (a.music != null)
            a.music.listening.update();
        new AlertDialog.Builder(a)
            .setTitle(period.isEmpty() ? "All playback" : period)
            .setMessage(Listening.report(lib, period))
            .setPositiveButton("Done", null)
            .setNeutralButton("Period", (d, w) -> periods())
            .setNegativeButton("History", (d, w) -> history(period))
            .show();
    }
    void periods() {
        List<String> periods = new ArrayList<>();
        periods.add("All time");
        try (Cursor c = pod.db.rawQuery("SELECT DISTINCT substr(day,1,4) AS p FROM " + Listening.TOTALS
                     + " WHERE day<>'' UNION SELECT DISTINCT substr(day,1,7) AS p FROM " + Listening.TOTALS
                     + " WHERE day<>'' ORDER BY p DESC",
                 null)) {
            while (c.moveToNext())
                periods.add(c.getString(0));
        }
        new AlertDialog.Builder(a)
            .setTitle("Year or month")
            .setItems(periods.toArray(new String[0]), (d, i) -> stats(i == 0 ? "" : periods.get(i)))
            .show();
    }
    void history(String period) {
        List<String> rows = new ArrayList<>();
        try (
            Cursor c = pod.db.rawQuery(
                "SELECT day,title,ms,kind FROM listening WHERE day LIKE ? UNION ALL SELECT "
                + "month,title,ms,'Podcasts' FROM imported_time WHERE month LIKE ? ORDER BY 1 DESC LIMIT 300",
                new String[] {period + "%", period + "%"})) {
            while (c.moveToNext())
                rows.add(c.getString(0) + "  ·  " + c.getString(1) + "\n" + c.getString(3) + "  ·  "
                    + Listening.duration(c.getLong(2)));
        }
        new AlertDialog.Builder(a)
            .setTitle("Playback history · latest 300")
            .setItems(rows.toArray(new String[0]), null)
            .setPositiveButton("Done", null)
            .show();
    }
    void pick(int request) {
        Intent intent =
            new Intent(request == BACKUP ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(request == BACKUP ? "application/octet-stream" : "*/*");
        if (request == BACKUP)
            intent.putExtra(Intent.EXTRA_TITLE, "MyMedia-" + java.time.LocalDate.now() + ".mmbackup");
        a.startActivityForResult(intent, request);
    }
    void file(int req, Uri uri) {
        if (req == DATABASE) {
            task(() -> {
                String r;
                try {
                    r = HistoryImport.antenna(pod, uri);
                } catch (android.database.sqlite.SQLiteException incompatible) {
                    return "Could not import this file. Choose a compatible podcast SQLite database export.";
                }
                PodcastJobs.schedule(lib);
                return r;
            });
            return;
        }
        if (req == OPML) {
            task(() -> {
                int count = HistoryImport.opml(pod, uri);
                if (!lib.offline())
                    PodcastJobs.refreshAll(pod);
                return count + " subscriptions imported.";
            });
            return;
        }
        LinearLayout form = a.col();
        a.pad(form, 18, 4);
        EditText pass = password("Backup passphrase"), confirm = password("Repeat passphrase");
        form.addView(pass);
        boolean writing = req == BACKUP;
        if (writing)
            form.addView(confirm);
        AlertDialog dialog =
            new AlertDialog.Builder(a)
                .setTitle(writing ? "Encrypt backup" : "Restore MyMedia backup")
                .setMessage(writing ? "Includes private feed access, settings, queues, history and streaks. "
                                      + "Keep your passphrase with the backup. Media files are separate."
                                    : "Enter the backup passphrase. Library records and listening totals are "
                                      + "merged. Saved settings and queues are restored. Sign in to Jellyfin "
                                      + "and select download folders on a new phone.")
                .setView(form)
                .setNegativeButton("Cancel", null)
                .setPositiveButton(writing ? "Save" : "Restore", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(-1).setOnClickListener(v -> {
            String value = pass.getText().toString();
            if (value.isEmpty()
                || writing && (value.length() < 8 || !value.contentEquals(confirm.getText()))) {
                pass.setError("Use a matching passphrase of at least eight characters.");
                return;
            }
            char[] secret = value.toCharArray();
            dialog.dismiss();
            if (a.music != null) {
                a.music.listening.update();
                if (!writing)
                    a.music.player.pause();
            }
            task(() -> {
                try {
                    if (writing)
                        PortableBackup.write(lib, uri, secret);
                    else {
                        PortableBackup.restore(lib, uri, secret);
                        a.runOnUiThread(() -> {
                            if (a.music != null)
                                a.music.reloadRestored();
                        });
                        PodcastJobs.schedule(lib);
                    }
                    return writing ? "Encrypted backup saved." : "Backup restored.";
                } catch (PortableBackup.InvalidPodcastUrl invalid) {
                    return "Backup stopped. A saved podcast or episode needs an HTTPS URL without embedded credentials.";
                } finally {
                    Arrays.fill(secret, '\0');
                }
            });
        }));
        dialog.show();
    }
}
