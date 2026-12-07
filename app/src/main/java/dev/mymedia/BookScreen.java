package dev.mymedia;

import android.app.AlertDialog;
import android.content.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;

final class BookScreen {
    static final int FOLDER = 62;
    final MainActivity a;
    String filter = "Library", selected = "", pending = "", search = "", status = "";
    private boolean busy, opened;
    BookScreen(MainActivity a) {
        this.a = a;
    }
    BookLibrary library() {
        return new BookLibrary(a.lib);
    }
    void render() {
        BookLibrary b = library();
        if (b.api.scope.isEmpty()) {
            LinearLayout empty = a.col();
            empty.setGravity(Gravity.CENTER);
            a.pad(empty, 16, 14);
            a.stretch(a.body, empty);
            ImageView icon = new ImageView(a);
            icon.setImageResource(R.drawable.nav_books);
            icon.setColorFilter(MainActivity.MINT);
            empty.addView(icon, a.dp(54), a.dp(54));
            a.gap(empty, 10);
            empty.addView(a.label("Your audiobook library", 21, MainActivity.INK, true));
            TextView explain =
                a.label("Connect Audiobookshelf to stream books, save copies and sync your place.", 15,
                    MainActivity.MUTED, false);
            explain.setGravity(Gravity.CENTER);
            empty.addView(explain);
            a.gap(empty, 14);
            empty.addView(a.action("Connect Audiobookshelf", "Connect Audiobookshelf", this::login, true));
            if (!status.isEmpty())
                empty.addView(a.label(status, 14, MainActivity.AMBER, false));
            return;
        }
        if (!opened) {
            opened = true;
            if (!a.lib.offline() && !busy)
                a.handler.post(this::refresh);
        }
        if (!status.isEmpty())
            a.body.addView(a.label(status, 13, MainActivity.MUTED, false));
        BookLibrary.Book book = selected.isEmpty() ? null : b.book(selected);
        if (book != null) {
            detail(b, book);
            return;
        }
        selected = "";
        a.sectionTabs(
            new String[] {"Library", "In progress", "Downloads"}, filter, "Audiobook filter ", choice -> {
                filter = choice;
                a.screen();
            });
        Set<String> copies = new HashSet<>();
        Map<String, String> jobs = new HashMap<>();
        try (android.database.Cursor c = b.db.rawQuery("SELECT DISTINCT book FROM book_files", null)) {
            while (c.moveToNext()) copies.add(c.getString(0));
        }
        try (android.database.Cursor c = b.db.rawQuery("SELECT id,error FROM book_jobs", null)) {
            while (c.moveToNext()) jobs.put(c.getString(0), c.getString(1));
        }
        List<BookLibrary.Book> rows = new ArrayList<>();
        for (BookLibrary.Book row : b.list()) {
            if ((a.lib.offline() || filter.equals("Downloads")) && !copies.contains(row.id())
                && !jobs.containsKey(row.id()))
                continue;
            if (filter.equals("In progress") && (row.finished() || row.position() == 0))
                continue;
            if (!(row.title() + " " + row.author())
                    .toLowerCase(Locale.ROOT)
                    .contains(search.toLowerCase(Locale.ROOT)))
                continue;
            rows.add(row);
        }
        if (rows.isEmpty()) {
            a.gap(a.body, 14);
            a.body.addView(a.label(filter.equals("In progress")     ? "Books you start appear here."
                    : filter.equals("Downloads") || a.lib.offline() ? "No downloaded audiobooks."
                    : search.isEmpty()                              ? "No audiobooks in this library."
                                                                    : "No matching audiobooks.",
                16, MainActivity.MUTED, false));
            return;
        }
        ListView list = new ListView(a);
        a.stretch(a.body, list);
        list.setAdapter(new BaseAdapter() {
            public int getCount() {
                return rows.size();
            }
            public Object getItem(int i) {
                return rows.get(i);
            }
            public long getItemId(int i) {
                return i;
            }
            public View getView(int i, View old, ViewGroup parent) {
                BookLibrary.Book book = rows.get(i);
                LinearLayout row = a.line();
                a.pad(row, 4, 8);
                cover(row, book, 48);
                a.gap(row, 12);
                LinearLayout words = a.col();
                a.weight(row, words);
                words.addView(a.label(book.title(), 17, MainActivity.INK, true));
                words.addView(a.label(book.author(), 14, MainActivity.MUTED, false));
                String download = "";
                if (jobs.containsKey(book.id()))
                    download = jobs.get(book.id()).isEmpty() ? " · Download pending" : " · Download failed";
                else if (copies.contains(book.id()))
                    download = b.ready(book) ? " · On phone" : " · Incomplete download";
                words.addView(a.label(summary(book) + download, 13, MainActivity.MINT, false));
                return row;
            }
        });
        list.setOnItemClickListener((p, v, i, l) -> {
            selected = rows.get(i).id();
            a.screen();
        });
    }
    private void cover(LinearLayout row, BookLibrary.Book b, int size) {
        ImageView image = new ImageView(a);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackground(a.shape(MainActivity.CARD, 8));
        row.addView(image, a.dp(size), a.dp(size));
        Track track = new Track();
        track.id = b.id();
        track.image = b.id();
        a.covers.show(image, track);
    }
    private String summary(BookLibrary.Book b) {
        String total = MainActivity.time(b.duration());
        return b.finished()    ? "Finished · " + total
            : b.position() > 0 ? MainActivity.time(b.position()) + " of " + total
                               : total;
    }
    private void detail(BookLibrary b, BookLibrary.Book book) {
        LinearLayout top = a.line();
        a.body.addView(top);
        a.headerAction(top, R.drawable.nav_back, "Back to audiobooks", () -> {
            selected = "";
            a.screen();
        });
        top.addView(a.label("Book details", 17, MainActivity.MUTED, false));
        ScrollView scroll = new ScrollView(a);
        a.stretch(a.body, scroll);
        LinearLayout panel = a.col();
        a.pad(panel, 4, 8);
        scroll.addView(panel);
        LinearLayout hero = a.line();
        panel.addView(hero);
        cover(hero, book, 76);
        a.gap(hero, 14);
        LinearLayout words = a.col();
        a.weight(hero, words);
        words.addView(a.label(book.title(), 22, MainActivity.INK, true));
        words.addView(a.label(book.author(), 15, MainActivity.MUTED, false));
        words.addView(a.label(summary(book), 14, MainActivity.MINT, false));
        a.gap(panel, 12);
        boolean ready = b.ready(book);
        boolean hasFiles = !a.lib.value("SELECT id FROM book_files WHERE book=? LIMIT 1", book.id()).isEmpty();
        boolean queued = !a.lib.value("SELECT id FROM book_jobs WHERE id=?", book.id()).isEmpty();
        String error = a.lib.value("SELECT error FROM book_jobs WHERE id=?", book.id());
        if (ready || !a.lib.offline()) {
            boolean active = a.music != null && a.music.reading && a.music.current() != null
                && book.id().equals(a.music.current().albumId) && a.music.player.isPlaying();
            String play = active      ? "Now playing"
                : book.finished()     ? "Play again"
                : book.position() > 0 ? "Resume"
                                      : "Listen";
            panel.addView(a.action(play, play, () -> {
                if (active)
                    player();
                else
                    play(book.id(), -1);
            }, true));
        }
        if (!ready && (!queued || !error.isEmpty()) && !a.lib.offline())
            panel.addView(a.action(error.isEmpty() ? "Download book" : "Retry download", "Download audiobook",
                () -> download(book.id()), false));
        if (queued)
            panel.addView(a.label(
                error.isEmpty() ? "Download queued or in progress" : error, 14, MainActivity.MUTED, false));
        if (hasFiles || queued)
            panel.addView(a.action(ready ? "Remove download" : "Cancel and remove local files",
                "Remove audiobook download", () -> remove(book), false));
        panel.addView(a.action(
            book.finished() ? "Mark unplayed" : "Mark finished", "Change audiobook played status", () -> {
                leavePlayback(book.id());
                b.record(book.id(), book.finished() ? 0 : book.duration(), !book.finished());
                a.screen();
            }, false));
    }
    boolean back() {
        if (selected.isEmpty())
            return false;
        selected = "";
        a.screen();
        return true;
    }
    void closed() {
        opened = false;
    }
    void menu() {
        BookLibrary b = library();
        ArrayList<String> names = new ArrayList<>();
        if (!b.api.scope.isEmpty())
            names.addAll(
                Arrays.asList("Refresh and sync", "Find a book", "Choose download folder", "Sign out"));
        else
            names.add("Connect Audiobookshelf");
        new AlertDialog.Builder(a)
            .setTitle("Audiobookshelf")
            .setItems(names.toArray(new String[0]),
                (d, i) -> {
                    switch (names.get(i)) {
                        case "Refresh and sync" -> refresh();
                        case "Choose download folder" -> {
                            pending = "";
                            folder();
                        }
                        case "Find a book" -> {
                            EditText q = a.input("Title or author");
                            q.setText(search);
                            new AlertDialog.Builder(a)
                                .setTitle("Find a book")
                                .setView(q)
                                .setPositiveButton("Find",
                                    (x, w) -> {
                                        search = q.getText().toString().trim();
                                        selected = "";
                                        a.screen();
                                    })
                                .setNeutralButton("Clear",
                                    (x, w) -> {
                                        search = "";
                                        selected = "";
                                        a.screen();
                                    })
                                .show();
                        }
                        case "Sign out" -> signOut();
                        default -> login();
                    }
                })
            .show();
    }
    void signOut() {
        BookLibrary b = library();
        new AlertDialog.Builder(a)
            .setTitle("Sign out of Audiobookshelf?")
            .setMessage("Local copies and bookmarks stay on this phone for this account.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Sign out",
                (x, w) -> {
                    if (a.music != null && a.music.reading)
                        a.music.switchQueue(false);
                    synchronized (ShelfApi.class) {
                        b.api.account.edit().clear().commit();
                    }
                    BookJobs.schedule(a.lib);
                    selected = pending = search = status = "";
                    opened = false;
                    a.screen();
                })
            .show();
    }
    void login() {
        if (busy)
            return;
        LinearLayout form = a.col();
        a.pad(form, 18, 6);
        EditText server = a.input("HTTPS server address"), user = a.input("Username"),
                 pass = a.input("Password");
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        form.addView(server);
        form.addView(user);
        form.addView(pass);
        new AlertDialog.Builder(a)
            .setTitle("Connect Audiobookshelf")
            .setView(form)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Connect",
                (d, w) -> {
                    String url = server.getText().toString(), name = user.getText().toString().trim(),
                           pw = pass.getText().toString();
                    run("Connecting…",
                        ()
                            -> {
                            ShelfApi.login(a.lib, url, name, pw);
                            library().catalog();
                        },
                        () -> {
                            opened = true;
                            BookJobs.schedule(a.lib);
                        });
                })
            .show();
    }
    interface Work {
        void run() throws Exception;
    }
    void run(String label, Work work, Runnable success) {
        if (busy) {
            a.toast(status);
            return;
        }
        busy = true;
        status = label;
        a.screen();
        a.net.execute(() -> {
            String error = "";
            try {
                work.run();
            } catch (Exception e) {
                error = BookJobs.message(e);
            }
            String failure = error;
            a.runOnUiThread(() -> {
                if (a.isDestroyed())
                    return;
                busy = false;
                status = failure;
                if (failure.isEmpty())
                    success.run();
                else
                    a.toast(failure);
                a.screen();
            });
        });
    }
    void refresh() {
        if (busy || a.isDestroyed() || library().api.scope.isEmpty())
            return;
        if (a.lib.offline()) {
            a.toast("Offline mode is on.");
            return;
        }
        run("Syncing audiobooks…", () -> library().catalog(), () -> {
            a.lib.changed();
            BookJobs.schedule(a.lib);
        });
    }
    private void play(String id, long requested) {
        BookLibrary b = library();
        BookLibrary.Book book = b.book(id);
        if (book == null || a.music == null)
            return;
        if (b.ready(book)) {
            start(book, requested);
            return;
        }
        if (a.lib.offline()) {
            a.toast("Download this book for offline listening.");
            return;
        }
        run("Opening audiobook…",
            ()
                -> {
                b.expand(id);
                b.syncOne(id);
            },
            () -> {
                if (id.equals(selected))
                    start(b.book(id), requested);
            });
    }
    private void start(BookLibrary.Book book, long requested) {
        if (a.music == null || book == null)
            return;
        long pos = requested >= 0 ? requested : book.finished() ? 0 : book.position();
        try {
            a.startService(new Intent(a, MusicService.class));
            a.music.playBook(book, pos, true);
        } catch (JSONException e) {
            a.toast("Refresh the audiobook and try again.");
        }
    }
    void player() {
        MusicService m = a.music;
        if (m == null || !m.reading || m.current() == null)
            return;
        BookLibrary b = library();
        String id = m.current().albumId;
        BookLibrary.Book book = b.book(id);
        if (book == null)
            return;
        LinearLayout panel = a.col();
        a.pad(panel, 18, 12);
        panel.addView(a.label(book.author(), 16, MainActivity.MUTED, false));
        panel.addView(new PlaybackScrubber(a, m.player, m));
        LinearLayout controls = a.line();
        panel.addView(controls);
        a.weight(controls,
            a.action(
                "−15 s", "Back 15 seconds", () -> m.seekBook(Math.max(0, m.bookPosition() - 15000)), false));
        a.weight(controls, a.action("Play / pause", "Play or pause audiobook", m::toggle, true));
        a.weight(controls,
            a.action("+30 s", "Forward 30 seconds",
                () -> m.seekBook(Math.min(m.bookDuration(), m.bookPosition() + 30000)), false));
        new AlertDialog.Builder(a)
            .setTitle(book.title())
            .setView(panel)
            .setNegativeButton("Close", null)
            .setPositiveButton("Chapters", (d, w) -> chapters(b, book, m))
            .show();
    }
    private void chapters(BookLibrary b, BookLibrary.Book book, MusicService m) {
        List<Long> points = new ArrayList<>();
        List<String> names = new ArrayList<>();
        try {
            JSONArray chapters = new JSONArray(a.lib.value("SELECT chapters FROM books WHERE id=?", book.id()));
            for (int i = 0; i < chapters.length(); i++) {
                JSONObject c = chapters.getJSONObject(i);
                points.add(BookLibrary.ms(c, "start"));
                names.add(c.optString("title", "Chapter " + (i + 1)));
            }
            if (names.isEmpty()) {
                long at = 0;
                for (Track t : b.tracks(book)) {
                    points.add(at);
                    names.add(t.title);
                    at += t.duration;
                }
            }
        } catch (JSONException e) {
            return;
        }
        new AlertDialog.Builder(a)
            .setTitle("Chapters and parts")
            .setItems(names.toArray(new String[0]),
                (d, i) -> {
                    if (m.reading && m.current() != null && book.id().equals(m.current().albumId))
                        m.seekBook(points.get(i));
                })
            .show();
    }
    private void download(String id) {
        BookLibrary b = library();
        BookLibrary.Book book = b.book(id);
        if (book == null)
            return;
        DownloadPrompt.show(a, book.title(), () -> {
            BookLibrary.Book details = book.parts().equals("[]") ? b.expand(id) : book;
            DownloadPrompt.Size size = new DownloadPrompt.Size();
            for (Track part : b.tracks(details)) {
                if (Thread.currentThread().isInterrupted())
                    throw new java.io.InterruptedIOException();
                if (a.lib.readable(b.copy(part.id)))
                    continue;
                long bytes = part.bytes;
                if (bytes <= 0)
                    try {
                        bytes = b.api.fileSize(part.id);
                    } catch (java.io.IOException unavailable) {
                        bytes = -1;
                    }
                size.add(bytes);
            }
            return size;
        }, () -> saveBook(id));
    }
    private void saveBook(String id) {
        if (library().book(id) == null)
            return;
        String tree = a.lib.prefs.getString("bookTree", "");
        if (tree.isEmpty()) {
            pending = id;
            folder();
            return;
        }
        BookJobs.queue(library(), id, tree);
        a.screen();
    }
    void chooseFolder() {
        pending = "";
        folder();
    }
    private void folder() {
        a.startActivityForResult(
            new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),
            FOLDER);
    }
    void folderResult(Intent data) {
        String id = pending;
        pending = "";
        if (data == null || data.getData() == null)
            return;
        int grant = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try {
            if ((data.getFlags() & grant) != grant)
                throw new SecurityException();
            a.getContentResolver().takePersistableUriPermission(data.getData(), grant);
            a.lib.prefs.edit().putString("bookTree", data.getData().toString()).apply();
            if (!id.isEmpty() && library().book(id) != null)
                saveBook(id);
            else
                a.toast("Audiobook download folder saved.");
        } catch (SecurityException e) {
            a.toast("Choose a writable audiobook folder.");
        }
        a.screen();
    }
    private void leavePlayback(String id) {
        if (a.music != null && a.music.reading && a.music.current() != null
            && id.equals(a.music.current().albumId))
            a.music.switchQueue(false);
    }
    private void remove(BookLibrary.Book book) {
        new AlertDialog.Builder(a)
            .setTitle("Remove the phone copy?")
            .setMessage(book.title() + " will keep its bookmark and remain on the server.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Remove",
                (d, w) -> {
                    leavePlayback(book.id());
                    BookLibrary b = library();
                    run("Removing local audio…", () -> BookJobs.remove(b, book.id()), () -> {});
                })
            .show();
    }
}
