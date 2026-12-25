package dev.mymedia;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.media3.common.*;
import java.util.*;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
    Palette palette;
    Library lib;
    TravelLibrary travel;
    BookScreen books;
    SettingsScreen preferences;
    MediaHub hub;
    String videoTab = "Phone", musicFilter = "All songs";
    List<Track> serverVideos = new ArrayList<>();
    Covers covers;
    MusicService music;
    final ExecutorService io = Executors.newSingleThreadExecutor();
    final ExecutorService fileReader = Executors.newSingleThreadExecutor();
    final ExecutorService net = Executors.newSingleThreadExecutor();
    final Handler handler = new Handler(Looper.getMainLooper());
    Runnable openPlayerTick;
    List<Track> audio = new ArrayList<>(), videos = new ArrayList<>(), remote = new ArrayList<>();
    Map<String, String> saved = new HashMap<>(), jobs = new HashMap<>();
    String page = "Music", source = "All", group = "Albums", detail = "", detailTitle = "", search = "",
           status = "";
    boolean syncing, loaded, bound, started;
    LinearLayout root, body, bottom, mini;
    TextView playLabel, playingTitle, playingSub;
    ListView list;
    List<Row> rows = new ArrayList<>();
    List<Track> shown = new ArrayList<>();
    RowAdapter adapter;
    final BroadcastReceiver changes = new BroadcastReceiver() {
        public void onReceive(Context c, Intent i) {
            if (PodcastJobs.PROGRESS.equals(i.getAction()))
                hub.refreshProgress();
            else
                refresh();
        }
    };
    final Player.Listener listener = new Player.Listener() {
        public void onEvents(Player p, Player.Events events) {
            mini();
        }
        public void onPlayerError(PlaybackException e) {
            if (music != null && music.recovery.handles(e)) return;
            toast("Playback failed · " + e.getErrorCodeName());
        }
    };
    final ServiceConnection binding = new ServiceConnection() {
        public void onServiceConnected(ComponentName n, IBinder b) {
            music = ((MusicService.Local) b).service();
            music.player.addListener(listener);
            openRequestedFile();
            if (page.equals("Podcasts") && hub.filter.equals("Downloads"))
                screen();
            if (openPlayerTick != null) {
                handler.removeCallbacks(openPlayerTick);
                openPlayerTick.run();
            }
            mini();
        }
        public void onServiceDisconnected(ComponentName n) {
            music = null;
            mini();
        }
    };
    private Bundle openingState;
    private boolean visible;
    public void onCreate(Bundle state) {
        super.onCreate(state);
        lib = Library.get(this);
        applyPalette(Palette.Choice.read(lib.prefs));
        covers = new Covers(lib);
        if (state != null && state.containsKey("openingState"))
            state = state.getBundle("openingState");
        if (!lib.prefs.getBoolean("podcastUrlsProtected", false) && getDatabasePath("library.db").exists()) {
            // Upgrading a large library performs several Keystore operations per episode.
            // Show a first frame before opening SQLite and defer services that also open it.
            openingState = state;
            TextView loading = label(getString(R.string.opening_library), 18, palette.text, true);
            loading.setBackgroundColor(palette.background);
            loading.setGravity(Gravity.CENTER);
            setContentView(loading);
            io.execute(() -> {
                try {
                    lib.getWritableDatabase();
                } catch (RuntimeException failed) {
                    runOnUiThread(() -> {
                        if (!isDestroyed()) loading.setText(R.string.library_unavailable);
                    });
                    return;
                }
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    initialize(openingState);
                    openingState = null;
                    if (visible) startLibrary();
                });
            });
            return;
        }
        initialize(state);
    }
    void applyPalette(Palette.Choice choice) {
        palette = new Palette(this, choice);
        getWindow().setStatusBarColor(palette.background);
        getWindow().setNavigationBarColor(palette.background);
    }
    private void initialize(Bundle state) {
        travel = new TravelLibrary(this);
        hub = new MediaHub(this);
        lib.prefs.edit().putBoolean("podcastUrlsProtected", true).apply();
        books = new BookScreen(this);
        preferences = new SettingsScreen(this);
        if (state != null) {
            preferences.section = state.getString("settingsSection", "");
            pendingFolder = state.getString("folderRequest", "");
            books.pending = state.getString("pendingBook", "");
            books.selected = state.getString("selectedBook", "");
            books.filter = state.getString("bookFilter", "Library");
            hub.filter = state.getString("podcastTab", "Inbox");
            hub.archived = state.getBoolean("archived");
            hub.archiveShow = state.getString("archiveShow", "");
            hub.show = state.getString("podcastShow", "");
            videoTab = state.getString("videoTab", "Phone");
            travel.availability = state.getString("videoAvailability", "All titles");
            musicFilter = state.getString("musicAvailability", "All songs");
            page = state.getString("page", "Music");
            source = state.getString("source", "All");
            group = state.getString("group", "Albums");
            detail = state.getString("detail", "");
            detailTitle = state.getString("detailTitle", "");
            search = state.getString("search", "");
        }
        getWindow().getDecorView().setOnApplyWindowInsetsListener((v, i) -> {
            android.graphics.Insets bars = i.getInsets(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        screen();
        if (state == null)
            receiveFile(getIntent());
        else {
            requestedFile = state.getParcelable("requestedFile");
            requestedMime = state.getString("requestedMime");
        }
        if (!Intent.ACTION_VIEW.equals(getIntent().getAction()) && !lib.prefs.getBoolean("introduced", false)
            && state == null)
            intro();
    }
    protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        if (hub == null) {
            b.putBundle("openingState", openingState);
            return;
        }
        b.putString("settingsSection", preferences.section);
        b.putString("folderRequest", pendingFolder);
        b.putString("pendingBook", books.pending);
        b.putString("selectedBook", books.selected);
        b.putString("bookFilter", books.filter);
        b.putString("podcastTab", hub.filter);
        b.putParcelable("requestedFile", requestedFile);
        b.putString("requestedMime", requestedMime);
        b.putBoolean("archived", hub.archived);
        b.putString("archiveShow", hub.archiveShow);
        b.putString("podcastShow", hub.show);
        b.putString("videoTab", videoTab);
        b.putString("videoAvailability", travel.availability);
        b.putString("musicAvailability", musicFilter);
        b.putString("page", page);
        b.putString("source", source);
        b.putString("group", group);
        b.putString("detail", detail);
        b.putString("detailTitle", detailTitle);
        b.putString("search", search);
    }
    protected void onStart() {
        super.onStart();
        visible = true;
        if (hub != null) startLibrary();
    }
    private void startLibrary() {
        started = true;
        PhoneFolders.releaseUnused(this);
        IntentFilter changesFilter = new IntentFilter("dev.mymedia.CHANGED");
        changesFilter.addAction(PodcastJobs.PROGRESS);
        androidx.core.content.ContextCompat.registerReceiver(
            this, changes, changesFilter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
        bound =
            bindService(new Intent(this, MusicService.class).setAction("local"), binding, BIND_AUTO_CREATE);
        refresh();
        BookJobs.schedule(lib);
        PodcastJobs.schedule(lib);
        Downloads.schedule(lib);
        WatchSync.schedule(lib);
    }
    protected void onStop() {
        visible = false;
        if (!started) {
            super.onStop();
            return;
        }
        started = false;
        observeVideo(null);
        unregisterReceiver(changes);
        if (openPlayerTick != null) handler.removeCallbacks(openPlayerTick);
        if (music != null)
            music.player.removeListener(listener);
        if (bound)
            unbindService(binding);
        bound = false;
        music = null;
        super.onStop();
    }
    protected void onDestroy() {
        io.shutdownNow();
        fileReader.shutdownNow();
        net.shutdownNow();
        covers.close();
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
    int dp(int n) {
        return Math.round(getResources().getDisplayMetrics().density * n);
    }
    LinearLayout col() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }
    LinearLayout line() {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    void pad(View v, int x, int y) {
        v.setPadding(dp(x), dp(y), dp(x), dp(y));
    }
    GradientDrawable shape(int color, int r) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(r));
        return d;
    }
    TextView label(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return t;
    }
    TextView action(String text, String desc, Runnable run, boolean accent) {
        TextView t = label(text, 14, accent ? palette.background : palette.text, true);
        pad(t, 12, 8);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(44));
        t.setBackground(shape(accent ? palette.accent : palette.card, 14));
        t.setContentDescription(desc);
        t.setOnClickListener(v -> run.run());
        return t;
    }
    void weight(LinearLayout parent, View child) {
        parent.addView(child, new LinearLayout.LayoutParams(0, -2, 1));
    }
    void stretch(LinearLayout parent, View child) {
        parent.addView(child, new LinearLayout.LayoutParams(-1, 0, 1));
    }
    void gap(LinearLayout parent, int n) {
        View v = new View(this);
        parent.addView(v, new LinearLayout.LayoutParams(dp(n), dp(n)));
    }
    void toast(String s) {
        if (!isDestroyed())
            Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
    void intro() {
        new AlertDialog.Builder(this)
            .setTitle("Where should MyMedia save music?")
            .setMessage("Choose Music or another folder on this phone. Songs you download will be ordinary "
                + "audio files you can also open in Auxio.")
            .setPositiveButton("Choose folder", (d, w) -> folder())
            .setNegativeButton("Later", (d, w) -> lib.prefs.edit().putBoolean("introduced", true).apply())
            .show();
    }
    void folder() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                          .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                          .putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                              DocumentsContract.buildDocumentUri(
                                  "com.android.externalstorage.documents", "primary:Music"));
        startActivityForResult(pick, 11);
    }
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req == BookScreen.FOLDER) {
            books.folderResult(result == RESULT_OK ? data : null);
            return;
        }
        boolean jellyfinFolder = req == 11 || req == 13;
        String request = jellyfinFolder ? pendingFolder : "";
        if (jellyfinFolder)
            pendingFolder = "";
        if (result != RESULT_OK || data == null || data.getData() == null) {
            finishFolderRequest(request, null);
            return;
        }
        Uri uri = data.getData();
        if (req >= MediaHub.OPML && req <= MediaHub.RESTORE) {
            hub.file(req, uri);
            return;
        }
        if (req == 14 || req == 15) {
            PhoneFolders.add(this, req == 15, uri);
            return;
        }
        if (req == 11 || req == 13) {
            try {
                final int grant =
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                if ((data.getFlags() & grant) != grant)
                    throw new SecurityException("A writable folder is required.");
                SharedPreferences.Editor folder = lib.prefs.edit().putString(req == 13 ? "videoTree" : "tree", uri.toString());
                if (req == 11) folder.putBoolean("introduced", true);
                PhoneFolders.persist(this, uri, grant, folder);
                PhoneFolders.releaseUnused(this);
                screen();
                finishFolderRequest(request, uri.toString());
                if (req == 11) toast("Download folder saved.");
            } catch (Exception e) {
                finishFolderRequest(request, null);
                toast("Folder access was unavailable. Choose a writable folder.");
            }
        } else if (req == 12) {
            openVideo(uri);
        }
    }
    boolean permitted(boolean video) {
        String p = Build.VERSION.SDK_INT >= 33
            ? (video ? Manifest.permission.READ_MEDIA_VIDEO : Manifest.permission.READ_MEDIA_AUDIO)
            : Manifest.permission.READ_EXTERNAL_STORAGE;
        return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
            || (video && Build.VERSION.SDK_INT >= 34
                && checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                    == PackageManager.PERMISSION_GRANTED);
    }
    void permissions(boolean video) {
        if (Build.VERSION.SDK_INT >= 34 && video)
            requestPermissions(new String[] {Manifest.permission.READ_MEDIA_VIDEO,
                                   Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED},
                4);
        else
            requestPermissions(
                new String[] {Build.VERSION.SDK_INT >= 33 ? (video ? Manifest.permission.READ_MEDIA_VIDEO
                                                                   : Manifest.permission.READ_MEDIA_AUDIO)
                                                          : Manifest.permission.READ_EXTERNAL_STORAGE},
                4);
    }
    public void onRequestPermissionsResult(int r, String[] ps, int[] gs) {
        super.onRequestPermissionsResult(r, ps, gs);
        refresh();
    }
    Uri requestedFile;
    String requestedMime;
    boolean openingFile;
    void receiveFile(Intent intent) {
        if (!Intent.ACTION_VIEW.equals(intent.getAction()))
            return;
        Uri uri = intent.getData();
        if (uri == null || !"content".equals(uri.getScheme())) {
            toast("Choose a media file from Files.");
            return;
        }
        requestedFile = uri;
        requestedMime = intent.getType();
        openRequestedFile();
    }
    @Override
    protected void onNewIntent(Intent incoming) {
        super.onNewIntent(incoming);
        setIntent(incoming);
        if (hub == null) openingState = null;
        else receiveFile(incoming);
    }
    void openRequestedFile() {
        if (requestedFile == null || music == null || openingFile)
            return;
        Uri uri = requestedFile;
        String type = requestedMime;
        openingFile = true;
        fileReader.execute(() -> {
            String name = PhoneFolders.name(this, uri);
            int kind = PhoneFolders.kind(type, name);
            Track track = kind == 1 ? PhoneFolders.metadata(this, uri, name, false) : null;
            runOnUiThread(() -> {
                openingFile = false;
                if (isDestroyed())
                    return;
                if (!uri.equals(requestedFile)) {
                    openRequestedFile();
                    return;
                }
                if (!started || music == null)
                    return;
                requestedFile = null;
                if (kind == 2)
                    openVideo(uri);
                else if (track != null) {
                    Intent hold =
                        new Intent(this, MusicService.class).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    hold.setClipData(ClipData.newRawUri("Media", uri));
                    startService(hold);
                    play(Collections.singletonList(track), 0);
                } else
                    toast("Unsupported media file.");
            });
        });
    }
    volatile int refreshVersion;
    void refresh() {
        if (isDestroyed())
            return;
        int version = ++refreshVersion;
        io.execute(() -> {
            if (version != refreshVersion)
                return;
            Map<String, String> copies = lib.available();
            Map<String, String> states = lib.jobStates();
            List<Track> r = lib.remoteTracks(false);
            List<Track> a = lib.device(false, copies.values()), v = lib.device(true, copies.values());
            runOnUiThread(() -> {
                if (isDestroyed() || version != refreshVersion)
                    return;
                saved = copies;
                jobs = states;
                remote = new ArrayList<>();
                serverVideos = new ArrayList<>();
                for (Track item : r) (item.video ? serverVideos : remote).add(item);
                audio = a;
                videos = v;
                loaded = true;
                hub.redraw();
            });
        });
    }
    void screen() {
        if (isDestroyed())
            return;
        int pos = list != null ? list.getFirstVisiblePosition() : 0;
        int top = list != null && list.getChildCount() > 0 ? list.getChildAt(0).getTop() : 0;
        root = col();
        root.setBackgroundColor(palette.background);
        setContentView(root);
        LinearLayout heading = line();
        pad(heading, 16, 6);
        root.addView(heading);
        ImageView logo = new ImageView(this);
        logo.setImageDrawable(palette.logo(this));
        heading.addView(logo, dp(32), dp(32));
        gap(heading, 8);
        boolean settingsDetail = page.equals("Settings") && !preferences.section.isEmpty();
        if (settingsDetail) {
            heading.removeAllViews();
            headerAction(heading, R.drawable.nav_back, "Back to Settings", () -> preferences.open(""));
        }
        String headingTitle = settingsDetail ? preferences.section : page;
        TextView pageName = label(headingTitle, 23, palette.text, true);
        weight(heading, pageName);
        if (!page.equals("Settings")) {
            TextView offline = action("Offline", "Toggle offline mode", this::offline, lib.offline());
            pad(offline, 8, 4);
            offline.setTextSize(13);
            offline.setMinHeight(dp(48));
            offline.setStateDescription(lib.offline() ? "On" : "Off");
            if (!lib.offline()) {
                offline.setBackground(selectableBackground());
                offline.setTextColor(palette.secondary);
            }
            heading.addView(offline);
            if (page.equals("Audiobooks")) {
                headerAction(heading, R.drawable.nav_more, "Audiobook actions", books::menu);
            } else if (page.equals("Podcasts")) {
                headerAction(heading, R.drawable.nav_add, "Add podcast", hub::subscribe);
                headerAction(heading, R.drawable.nav_more, "Podcast actions", hub::menu);
            } else {
                headerAction(heading, R.drawable.nav_search, "Search library", this::find);
                if (page.equals("Music"))
                    headerAction(heading, R.drawable.nav_more, "Library actions", this::actions);
                else if (videoTab.equals("Phone"))
                    headerAction(heading, R.drawable.nav_file, "Open video file", this::pickVideo);
            }
        }
        // Give the title the logo's space first on narrow windows or larger system text.
        int headerWidth = dp(getResources().getConfiguration().screenWidthDp) - heading.getPaddingLeft() - heading.getPaddingRight();
        int desired = (int) Math.ceil(pageName.getPaint().measureText(headingTitle));
        for (int i = 0; i < heading.getChildCount(); i++) {
            View child = heading.getChildAt(i);
            if (child == pageName) continue;
            int width = child.getLayoutParams().width;
            if (width < 0) {
                child.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
                width = child.getMeasuredWidth();
            }
            desired += width;
        }
        if (desired > headerWidth && !settingsDetail) {
            heading.removeViewAt(0);
            heading.removeViewAt(0);
            if (desired - dp(40) > headerWidth) {
                LinearLayout actions = line();
                actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                while (heading.getChildCount() > 1) {
                    View child = heading.getChildAt(1);
                    heading.removeViewAt(1);
                    actions.addView(child);
                }
                pad(actions, 16, 0);
                root.addView(actions);
            }
        }
        body = col();
        pad(body, 16, 0);
        stretch(root, body);
        list = null;
        if (page.equals("Settings"))
            preferences.render();
        else if (page.equals("Podcasts"))
            hub.podcasts();
        else if (page.equals("Audiobooks"))
            books.render();
        else
            libraryPage();
        mini = col();
        root.addView(mini);
        mini();
        bottom = line();
        bottom.setBackgroundColor(palette.panel);
        pad(bottom, 4, 3);
        root.addView(bottom);
        destination("Music", R.drawable.nav_music);
        destination("Videos", R.drawable.nav_videos);
        destination("Podcasts", R.drawable.nav_podcasts);
        destination("Audiobooks", R.drawable.nav_books);
        destination("Settings", R.drawable.nav_settings);
        if (list != null)
            list.setSelectionFromTop(pos, top);
    }
    android.graphics.drawable.Drawable selectableBackground() {
        android.util.TypedValue value = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true);
        return getDrawable(value.resourceId);
    }
    void headerAction(LinearLayout row, int icon, String name, Runnable run) {
        iconAction(row, icon, name, 48, run);
    }
    private void iconAction(LinearLayout row, int icon, String name, int sizeDp, Runnable run) {
        ImageButton button = new ImageButton(this);
        button.setImageResource(icon);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setColorFilter(palette.text);
        button.setBackground(selectableBackground());
        button.setContentDescription(name);
        button.setTooltipText(name);
        button.setOnClickListener(v -> run.run());
        row.addView(button, dp(sizeDp), dp(sizeDp));
    }
    void destination(String name, int icon) {
        boolean selected = name.equals(page);
        LinearLayout tab = col();
        tab.setGravity(Gravity.CENTER);
        pad(tab, 0, 4);
        tab.setMinimumHeight(dp(58));
        tab.setBackground(selectableBackground());
        tab.setSelected(selected);
        tab.setContentDescription(name);
        tab.setOnClickListener(v -> {
            if (name.equals(page)) {
                if (name.equals("Settings") && !preferences.section.isEmpty())
                    preferences.open("");
                return;
            }
            if (name.equals("Settings"))
                preferences.reset();
            if (page.equals("Audiobooks"))
                books.closed();
            page = name;
            if (name.equals("Videos") && videoTab.equals("Phone"))
                offerFolders(true);
            detail = "";
            search = "";
            list = null;
            screen();
        });
        ImageView mark = new ImageView(this);
        mark.setImageResource(icon);
        mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
        pad(mark, 0, 3);
        mark.setColorFilter(selected ? palette.accent : palette.secondary);
        if (selected) mark.setBackground(shape(palette.card, 16));
        tab.addView(mark, dp(52), dp(27));
        TextView text = label(name.equals("Audiobooks") ? "Books" : name, 12, selected ? palette.text : palette.secondary, selected);
        text.setGravity(Gravity.CENTER);
        tab.addView(text);
        weight(bottom, tab);
    }
    void sectionTabs(String[] names, String current, String prefix, java.util.function.Consumer<String> choose) {
        int available = dp(getResources().getConfiguration().screenWidthDp) - body.getPaddingLeft() - body.getPaddingRight();
        List<LinearLayout> tabs = new ArrayList<>();
        int[] widths = new int[names.length];
        int total = 0;
        for (int i = 0; i < names.length; i++) {
            String name = names[i];
            boolean active = name.equals(current);
            LinearLayout tab = col();
            tabs.add(tab);
            tab.setSelected(active);
            tab.setContentDescription(prefix + name);
            tab.setBackground(selectableBackground());
            tab.setOnClickListener(v -> choose.accept(name));
            TextView text = label(name, 14, active ? palette.accent : palette.secondary, active);
            text.setGravity(Gravity.CENTER);
            text.setMinHeight(dp(46));
            tab.addView(text, -1, -2);
            View rule = new View(this);
            rule.setBackgroundColor(active ? palette.accent : palette.card);
            tab.addView(rule, -1, dp(2));
            widths[i] = Math.max(dp(48), (int)Math.ceil(text.getPaint().measureText(name)) + dp(8));
            total += widths[i];
        }
        int perRow = total <= available ? names.length : (names.length + 1) / 2;
        LinearLayout row = null;
        for (int i = 0; i < names.length; i++) {
            if (i % perRow == 0) {
                row = line();
                body.addView(row);
            }
            row.addView(tabs.get(i), new LinearLayout.LayoutParams(widths[i], -2, 1));
        }
        gap(body, 8);
    }
    void offerFolders(boolean video) {
        String key = PhoneFolders.key(video);
        if (lib.prefs.contains(key) || lib.prefs.getBoolean(key + "Asked", false))
            return;
        lib.prefs.edit().putBoolean(key + "Asked", true).apply();
        new AlertDialog.Builder(this)
            .setTitle(video ? "Choose video folders" : "Choose music folders")
            .setMessage(
                "Choose which folders MyMedia should browse on this phone. You can add more folders later.")
            .setPositiveButton("Choose folder", (d, w) -> PhoneFolders.pick(this, video))
            .setNegativeButton("Later", null)
            .show();
    }
    void fitLibraryTools(LinearLayout tools) {
        int available = dp(getResources().getConfiguration().screenWidthDp) - body.getPaddingLeft()
            - body.getPaddingRight();
        tools.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        if (tools.getMeasuredWidth() > available) {
            tools.setOrientation(LinearLayout.VERTICAL);
            tools.setGravity(Gravity.START);
        }
    }
    void pickVideo() {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("video/*"), 12);
    }
    void libraryPage() {
        boolean vid = page.equals("Videos");
        if (vid) {
            travel.tabs();
        } else {
            sectionTabs(new String[] {"All", "On phone", "Jellyfin", "Downloads"}, source, "Show ", choice -> {
                source = choice;
                if (choice.equals("On phone"))
                    offerFolders(false);
                detail = "";
                list = null;
                screen();
            });
        }
        if (!detail.isEmpty()) {
            LinearLayout row = line();
            body.addView(row);
            headerAction(row, R.drawable.nav_back, "Back to library", () -> {
                detail = "";
                list = null;
                screen();
            });
            TextView title = label(detailTitle, 20, palette.text, true);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            weight(row, title);
        }
        if (vid && videoTab.equals("Phone") && detail.isEmpty())
            body.addView(
                action("Folders", "Choose video folders", () -> PhoneFolders.manage(this, true), false));
        if (vid && !videoTab.equals("Phone")) {
            travel.render();
            return;
        }
        if (!vid && detail.isEmpty()) {
            LinearLayout row = line();
            body.addView(row);
            row.addView(action(group + "  ▾", "Browse " + group, this::groups, false));
            if (source.equals("Jellyfin") && !lib.offline()) {
                gap(row, 8);
                String[] choices = {"All songs", "Downloaded", "Not downloaded"};
                row.addView(action(musicFilter + " ▾", "Filter by download status",
                    ()
                        -> new AlertDialog.Builder(this)
                            .setTitle("Download status")
                            .setItems(choices,
                                (d, w) -> {
                                    musicFilter = choices[w];
                                    screen();
                                })
                            .show(),
                    false));
            }
            if (source.equals("On phone")) {
                gap(row, 8);
                row.addView(
                    action("Folders", "Choose music folders", () -> PhoneFolders.manage(this, false), false));
            }
            fitLibraryTools(row);
            gap(body, 4);
        }
        if (!search.isEmpty())
            body.addView(action("“" + search + "”   ×", "Clear search", () -> {
                search = "";
                screen();
            }, false));
        buildRows();
        if (rows.isEmpty()) {
            LinearLayout empty = col();
            empty.setGravity(Gravity.CENTER);
            pad(empty, 12, 8);
            stretch(body, empty);
            String msg = !loaded                     ? "Reading library…"
                : !vid && source.equals("Downloads") ? "No Jellyfin music downloaded"
                : vid                                ? "No videos here"
                : !search.isEmpty()                  ? "No matches"
                : lib.offline()                      ? "No matching songs on this phone"
                                                     : "No music here yet";
            empty.addView(label(msg, 20, palette.text, true));
            if (loaded) {
                if (!permitted(vid) && !lib.prefs.contains(PhoneFolders.key(vid))
                    && !source.equals("Downloads"))
                    empty.addView(action(vid ? "Allow video access" : "Allow music access",
                        "Allow access to phone media", () -> permissions(vid), true));
                if (!vid && !lib.offline() && lib.scope().isEmpty())
                    empty.addView(action("Connect Jellyfin", "Connect Jellyfin", this::login, false));
                if (!vid && !lib.offline() && !lib.scope().isEmpty())
                    empty.addView(action(
                        syncing ? "Refreshing…" : "Refresh Jellyfin", "Refresh library", this::sync, false));
            }
        } else {
            showRows(vid);
        }
    }
    void showRows(boolean vid) {
        list = new ListView(this);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        adapter = new RowAdapter();
        list.setAdapter(adapter);
        stretch(body, list);
        list.setOnItemClickListener((parent, v, p, id) -> select(rows.get(p)));
        list.setOnItemLongClickListener((parent, v, p, id) -> {
            Row row = rows.get(p);
            if (vid && !row.group && row.tracks.get(0).remote())
                travel.options(row.tracks.get(0));
            else if (!vid && !row.group)
                trackActions(row.tracks.get(0));
            else if (!vid)
                groupActions(row);
            return true;
        });
    }
    static class Row {
        String title, sub, key;
        List<Track> tracks;
        boolean group;
        Row(String t, String s, String k, List<Track> list, boolean g) {
            title = t;
            sub = s;
            key = k;
            tracks = list;
            group = g;
        }
    }
    String groupKey(Track t) {
        if (t.video)
            return t.folder;
        if (group.equals("Artists"))
            return t.artist;
        return t.albumKey();
    }
    String groupName(Track t) {
        if (t.video)
            return t.folder.isEmpty() ? "Videos" : t.folder;
        if (group.equals("Artists"))
            return t.artist;
        return t.album;
    }
    void buildRows() {
        boolean vid = page.equals("Videos");
        List<Track> available = new ArrayList<>();
        if (vid)
            available.addAll(videos);
        else {
            if (!source.equals("Jellyfin") && !source.equals("Downloads"))
                available.addAll(audio);
            for (Track t : remote)
                if (!(lib.offline() || source.equals("On phone") || source.equals("Downloads"))
                    || saved.containsKey(t.id))
                    available.add(t);
        }
        String query = search.toLowerCase(Locale.ROOT);
        shown = new ArrayList<>();
        for (Track t : available) {
            if (!vid && source.equals("Jellyfin") && !lib.offline()
                && (musicFilter.equals("Downloaded") && !saved.containsKey(t.id)
                    || musicFilter.equals("Not downloaded") && saved.containsKey(t.id)))
                continue;
            if (!vid && group.equals("Favorites") && !t.favorite)
                continue;
            if (!detail.isEmpty() && !detail.equals(groupKey(t)))
                continue;
            if (!query.isEmpty()
                && !(t.title + " " + t.artist + " " + t.album + " " + t.folder)
                    .toLowerCase(Locale.ROOT)
                    .contains(query))
                continue;
            shown.add(t);
        }
        if (!detail.isEmpty() && !vid)
            shown.sort(Comparator.comparing((Track t) -> t.album, String.CASE_INSENSITIVE_ORDER)
                    .thenComparingInt(t -> t.disc)
                    .thenComparingInt(t -> t.number)
                    .thenComparing(t -> t.title, String.CASE_INSENSITIVE_ORDER));
        else
            shown.sort(Comparator.comparing(t -> t.title, String.CASE_INSENSITIVE_ORDER));
        rows = new ArrayList<>();
        if (detail.isEmpty() && (vid || group.equals("Albums") || group.equals("Artists"))) {
            Map<String, List<Track>> grouped = new LinkedHashMap<>();
            for (Track t : shown) grouped.computeIfAbsent(groupKey(t), k -> new ArrayList<>()).add(t);
            for (Map.Entry<String, List<Track>> e : grouped.entrySet()) {
                Track t = e.getValue().get(0);
                int count = e.getValue().size();
                String sub = (group.equals("Albums") && !vid ? t.albumArtist + "  ·  " : "") + count
                    + (vid ? (count == 1 ? " video" : " videos") : (count == 1 ? " song" : " songs"));
                rows.add(new Row(groupName(t), sub, e.getKey(), e.getValue(), true));
            }
            rows.sort(Comparator.comparing(r -> r.title, String.CASE_INSENSITIVE_ORDER));
        } else
            for (Track t : shown) {
                String location = t.remote()
                    ? (saved.containsKey(t.id) ? "Downloaded"
                              : jobs.containsKey(t.id)
                              ? (jobs.get(t.id).isEmpty() ? "Queued" : "Download failed")
                              : "Jellyfin")
                    : "Phone";
                rows.add(new Row(t.title, (vid ? time(t.duration) : t.artist) + "  ·  " + location, t.id,
                    Collections.singletonList(t), false));
            }
    }
    final class RowAdapter extends BaseAdapter {
        public int getCount() {
            return rows.size();
        }
        public Row getItem(int i) {
            return rows.get(i);
        }
        public long getItemId(int i) {
            return i;
        }
        public View getView(int i, View recycled, ViewGroup parent) {
            Row r = getItem(i);
            LinearLayout row;
            ImageView art;
            TextView title, sub, more;
            if (recycled == null) {
                row = line();
                pad(row, 0, 6);
                art = new ImageView(MainActivity.this);
                art.setScaleType(ImageView.ScaleType.CENTER_CROP);
                art.setBackground(shape(palette.card, 10));
                art.setClipToOutline(true);
                row.addView(art, dp(46), dp(46));
                gap(row, 10);
                LinearLayout words = col();
                weight(row, words);
                title = label("", 16, palette.text, true);
                sub = label("", 12, palette.secondary, false);
                for (TextView t : new TextView[] {title, sub}) {
                    t.setSingleLine(true);
                    t.setEllipsize(TextUtils.TruncateAt.END);
                    words.addView(t);
                }
                more = label("", 19, palette.accent, true);
                more.setGravity(Gravity.CENTER);
                row.addView(more, dp(44), dp(46));
                row.setTag(new Object[] {art, title, sub, more});
            } else
                row = (LinearLayout) recycled;
            Object[] views = (Object[]) row.getTag();
            art = (ImageView) views[0];
            title = (TextView) views[1];
            sub = (TextView) views[2];
            more = (TextView) views[3];
            title.setText(r.title);
            sub.setText(r.sub);
            covers.show(art, r.tracks.get(0));
            more.setText(r.group ? "›" : page.equals("Videos") && !r.tracks.get(0).remote() ? "▷" : "⋯");
            more.setContentDescription(r.group ? "Open " + r.title : "Options for " + r.title);
            more.setOnClickListener(v -> {
                if (page.equals("Videos") && !r.group && r.tracks.get(0).remote())
                    travel.options(r.tracks.get(0));
                else if (r.group || page.equals("Videos"))
                    select(r);
                else
                    trackActions(r.tracks.get(0));
            });
            return row;
        }
    }
    void select(Row r) {
        if (r.group) {
            detail = r.key;
            detailTitle = r.title;
            list = null;
            screen();
        } else if (page.equals("Videos") && r.tracks.get(0).remote())
            travel.play(r.tracks.get(0), false);
        else if (page.equals("Videos"))
            openVideo(Uri.parse(r.tracks.get(0).uri));
        else
            play(shown, shown.indexOf(r.tracks.get(0)));
    }
    void openVideo(Uri uri) {
        if (music != null)
            music.player.pause();
        startActivity(
            new Intent(this, VideoActivity.class).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
    }
    void play(List<Track> tracks, int index) {
        if (music == null || tracks.isEmpty()) {
            toast("No songs ready to play.");
            return;
        }
        startService(new Intent(this, MusicService.class));
        music.play(new ArrayList<>(tracks), Math.max(0, index));
        mini();
    }
    void groups() {
        String[] modes = {"Albums", "Artists", "Songs", "Favorites"};
        new AlertDialog.Builder(this)
            .setTitle("Browse music")
            .setItems(modes,
                (d, w) -> {
                    group = modes[w];
                    detail = "";
                    list = null;
                    screen();
                })
            .show();
    }
    void find() {
        EditText field = input("Artist, album, or title");
        field.setText(search);
        new AlertDialog.Builder(this)
            .setTitle("Search " + page.toLowerCase(Locale.ROOT))
            .setView(field)
            .setPositiveButton("Search",
                (d, w) -> {
                    search = field.getText().toString().trim();
                    detail = "";
                    list = null;
                    screen();
                })
            .setNegativeButton("Cancel", null)
            .show();
    }
    void groupActions(Row r) {
        new AlertDialog.Builder(this)
            .setTitle(r.title)
            .setItems(new String[] {"Open", "Shuffle play", "Download songs"},
                (d, w) -> {
                    if (w == 0)
                        select(r);
                    else if (w == 1)
                        shuffle(r.tracks);
                    else
                        download(r.tracks);
                })
            .show();
    }
    void shuffle(List<Track> tracks) {
        List<Track> mix = new ArrayList<>(tracks);
        Collections.shuffle(mix);
        play(mix, 0);
    }
    void actions() {
        List<String> opts = new ArrayList<>();
        opts.add("Shuffle play");
        if (!lib.offline()) {
            if (!detail.isEmpty() || group.equals("Favorites"))
                opts.add("Download these songs");
            opts.add("Download random mix");
            opts.add("Refresh Jellyfin");
        }
        opts.add("Playback queue");
        new AlertDialog.Builder(this)
            .setTitle(detail.isEmpty() ? "Library actions" : detailTitle)
            .setItems(opts.toArray(new String[0]),
                (d, w) -> {
                    switch (opts.get(w)) {
                        case "Shuffle play":
                            shuffle(shown);
                            break;
                        case "Download these songs":
                            download(shown);
                            break;
                        case "Download random mix":
                            mix();
                            break;
                        case "Refresh Jellyfin":
                            sync();
                            break;
                        default:
                            hub.queue(false);
                    }
                })
            .show();
    }
    void mix() {
        List<Track> candidates = new ArrayList<>();
        for (Track t : shown)
            if (t.remote() && !saved.containsKey(t.id) && !jobs.containsKey(t.id))
                candidates.add(t);
        if (candidates.isEmpty()) {
            toast("No new Jellyfin songs in this view.");
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle("Download a random mix")
            .setItems(new String[] {"10 songs", "20 songs", "30 songs"},
                (d, w) -> {
                    Collections.shuffle(candidates);
                    download(candidates.subList(0, Math.min(candidates.size(), (w + 1) * 10)));
                })
            .show();
    }
    void trackActions(Track t) {
        List<String> opts = new ArrayList<>();
        opts.add("Play now");
        opts.add("Play next");
        opts.add("Add to queue");
        if (t.remote() && saved.containsKey(t.id))
            opts.add("Remove download");
        else if (t.remote() && !lib.offline())
            opts.add(jobs.containsKey(t.id) ? "Download status" : "Download song");
        new AlertDialog.Builder(this)
            .setTitle(t.title)
            .setItems(opts.toArray(new String[0]),
                (d, w) -> {
                    switch (opts.get(w)) {
                        case "Play now":
                            play(shown, shown.indexOf(t));
                            break;
                        case "Play next":
                        case "Add to queue":
                            if (music != null) {
                                music.enqueue(t, opts.get(w).equals("Play next"));
                                toast("Added to playback queue");
                            }
                            break;
                        case "Remove download":
                            remove(t);
                            break;
                        case "Download song":
                            download(Collections.singletonList(t));
                            break;
                        default:
                            String error = jobs.get(t.id);
                            if (error.isEmpty())
                                toast("Queued for download.");
                            else
                                new AlertDialog.Builder(this)
                                    .setTitle("Download failed")
                                    .setMessage(error)
                                    .setPositiveButton(
                                        "Retry", (a, b) -> download(Collections.singletonList(t)))
                                    .setNegativeButton("Close", null)
                                    .show();
                    }
                })
            .show();
    }
    void download(List<Track> tracks) {
        if (lib.offline()) {
            toast("Turn off offline mode to download music.");
            return;
        }
        List<Track> selection = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Track t : tracks)
            if (t.remote() && seen.add(t.id) && !saved.containsKey(t.id) && !"".equals(jobs.get(t.id)))
                selection.add(t);
        if (selection.isEmpty()) {
            toast("No new Jellyfin songs to download.");
            return;
        }
        String title = selection.size() == 1 ? selection.get(0).title : selection.size() + " songs";
        Jellyfin api = new Jellyfin(lib);
        DownloadPrompt.show(this, title,
            () -> api.downloadSize(selection), () -> saveJellyfin(selection, Collections.emptyMap(), false));
    }
    private String pendingFolder = "";
    void saveJellyfin(List<Track> tracks, Map<String, org.json.JSONArray> subtitles, boolean video) {
        if (tracks.isEmpty() || !tracks.get(0).id.startsWith("jf:" + lib.scope() + ":"))
            return;
        String tree = lib.prefs.getString(video ? "videoTree" : "tree", "");
        if (!tree.isEmpty()) {
            io.execute(() -> Downloads.queue(lib, tracks, tree, subtitles));
            return;
        }
        // Only the short request ID enters the activity bundle, even for a large album selection.
        org.json.JSONObject pending = new org.json.JSONObject();
        try {
            for (Track t : tracks) pending.put(t.id, subtitles.getOrDefault(t.id, new org.json.JSONArray()));
        } catch (org.json.JSONException invalid) {
            toast("Could not prepare this download.");
            return;
        }
        pendingFolder = UUID.randomUUID().toString();
        getSharedPreferences("folderRequest", 0)
            .edit()
            .clear()
            .putString(pendingFolder, pending.toString())
            .commit();
        if (video)
            travel.folder();
        else
            folder();
    }
    private void finishFolderRequest(String request, String tree) {
        if (request.isEmpty())
            return;
        SharedPreferences pending = getSharedPreferences("folderRequest", 0);
        String data = pending.getString(request, "");
        pending.edit().remove(request).apply();
        if (tree == null || data.isEmpty())
            return;
        io.execute(() -> {
            List<Track> tracks = new ArrayList<>();
            Map<String, org.json.JSONArray> subs = new HashMap<>();
            try {
                org.json.JSONObject rows = new org.json.JSONObject(data);
                for (Iterator<String> keys = rows.keys(); keys.hasNext();) {
                    String id = keys.next();
                    if (!id.startsWith("jf:" + lib.scope() + ":"))
                        return;
                    tracks.add(lib.track(id));
                    subs.put(id, rows.getJSONArray(id));
                }
                Downloads.queue(lib, tracks, tree, subs);
            } catch (org.json.JSONException e) {
                runOnUiThread(() -> toast("The library changed. Select the download again."));
            }
        });
    }
    void remove(Track t) {
        new AlertDialog.Builder(this)
            .setTitle("Remove downloaded file?")
            .setMessage(t.title + " will be removed from the phone. Your Jellyfin copy stays available.")
            .setPositiveButton("Remove", (d, w) -> io.execute(() -> {
                try {
                    if (!DocumentsContract.deleteDocument(getContentResolver(), Uri.parse(lib.saved(t.id))))
                        throw new java.io.IOException("File could not be removed.");
                    org.json.JSONArray caps = VideoCaptions.saved(lib, t.id);
                    for (int i = 0; i < caps.length(); i++)
                        VideoCaptions.file(lib, t.id, caps.optJSONObject(i)).delete();
                    lib.getWritableDatabase().delete("copies", "id=?", new String[] {t.id});
                    PhoneFolders.releaseUnused(lib);
                    lib.changed();
                } catch (Exception e) {
                    runOnUiThread(() -> toast(Downloads.message(e)));
                }
            }))
            .setNegativeButton("Cancel", null)
            .show();
    }
    String folderLabel() {
        return folderLabel("tree");
    }
    String folderLabel(String key) {
        String tree = lib.prefs.getString(key, "");
        if (tree.isEmpty())
            return "Choose folder";
        String id = DocumentsContract.getTreeDocumentId(Uri.parse(tree));
        return id.startsWith("primary:") ? id.substring(8) : id;
    }
    void offline() {
        boolean on = !lib.offline();
        lib.prefs.edit().putBoolean("offline", on).commit();
        BookJobs.schedule(lib);
        PodcastJobs.schedule(lib);
        if (on) {
            Downloads.suspend(lib);
            if (music != null)
                music.enforceOffline(saved.keySet());
        } else {
            if (music != null && music.spoken)
                music.alignPodcasts(music.stored(true));
            Downloads.schedule(lib);
            WatchSync.schedule(lib);
        }
        detail = "";
        screen();
    }
    void disconnectJellyfin() {
        new AlertDialog.Builder(this)
            .setTitle("Disconnect Jellyfin?")
            .setMessage("Downloaded files stay in your chosen folder. Sign in to this account "
                + "again to restore its library links.")
            .setPositiveButton("Disconnect",
                (d, w) -> {
                    Downloads.suspend(lib);
                    if (music != null)
                        music.clearMusicQueue();
                    lib.prefs.edit()
                        .remove("scope")
                        .remove("secure.token")
                        .remove("server")
                        .remove("user")
                        .remove("jellyfinName")
                        .apply();
                    serverVideos.clear();
                    remote.clear();
                    saved.clear();
                    refresh();
                })
            .setNegativeButton("Cancel", null)
            .show();
    }
    void replayGainSetting(LinearLayout s) {
        String[] modes = {"Off", "Track", "Album"};
        int gain = PlaybackRenderers.gainMode(lib.prefs).ordinal();
        setting(s, "", "ReplayGain", modes[gain] + " · tagged music",
            ()
                -> new AlertDialog.Builder(this)
                    .setTitle("ReplayGain")
                    .setSingleChoiceItems(
                        new String[] {"Off", "Track · balance a mix", "Album · keep album dynamics"}, gain,
                        (dialog, choice) -> {
                            lib.prefs.edit()
                                .putString("replayGain", ReplayGain.Mode.values()[choice].name())
                                .apply();
                            dialog.dismiss();
                            screen();
                        })
                    .setNegativeButton("Cancel", null)
                    .show());
    }
    void setting(LinearLayout s, String section, String name, String value, Runnable click) {
        if (!section.isEmpty()) {
            gap(s, 6);
            s.addView(label(section, 13, palette.accent, true));
        }
        LinearLayout row = col();
        pad(row, 12, 9);
        row.setBackground(shape(palette.panel, 12));
        row.addView(label(name, 16, palette.text, true));
        row.addView(label(value, 13, palette.secondary, false));
        row.setOnClickListener(v -> click.run());
        s.addView(row);
        gap(s, 5);
    }
    EditText input(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        return e;
    }
    void login() {
        if (lib.offline()) {
            toast("Turn off offline mode to connect.");
            return;
        }
        LinearLayout form = col();
        pad(form, 20, 4);
        EditText url = input("https://jellyfin.example.org"), user = input("Username"),
                 pw = input("Password");
        url.setInputType(17);
        url.setText(lib.prefs.getString("server", ""));
        pw.setInputType(129);
        form.addView(url);
        form.addView(user);
        form.addView(pw);
        AlertDialog dialog = new AlertDialog.Builder(this)
                                 .setTitle("Connect to Jellyfin")
                                 .setView(form)
                                 .setPositiveButton("Connect", null)
                                 .setNegativeButton("Cancel", null)
                                 .create();
        dialog.show();
        dialog.getButton(-1).setOnClickListener(v -> {
            String address = url.getText().toString(), name = user.getText().toString(),
                   password = pw.getText().toString();
            dialog.getButton(-1).setEnabled(false);
            dialog.getButton(-1).setText("Connecting…");
            net.execute(() -> {
                try {
                    Jellyfin api = Jellyfin.login(lib, address, name, password);
                    runOnUiThread(() -> {
                        if (isDestroyed() || !dialog.isShowing())
                            return;
                        if (!api.scope.equals(lib.scope()) && music != null)
                            music.clearMusicQueue();
                        api.remember();
                        dialog.dismiss();
                        refresh();
                        sync();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        if (dialog.isShowing()) {
                            dialog.getButton(-1).setEnabled(true);
                            dialog.getButton(-1).setText("Connect");
                            url.setError(Downloads.message(e));
                        }
                    });
                }
            });
        });
    }
    void sync() {
        if (syncing)
            return;
        if (lib.offline()) {
            toast("Offline mode is on.");
            return;
        }
        if (lib.scope().isEmpty()) {
            login();
            return;
        }
        syncing = true;
        status = "";
        screen();
        Jellyfin api = new Jellyfin(lib);
        net.execute(() -> {
            String msg;
            try {
                List<Track> tracks = api.catalog(null);
                if (!lib.offline() && api.scope.equals(lib.scope()))
                    lib.replace(api.scope, tracks, false);
                msg = tracks.size() + " Jellyfin songs";
            } catch (Exception e) {
                msg = Downloads.message(e);
            }
            String result = msg;
            runOnUiThread(() -> {
                if (isDestroyed())
                    return;
                syncing = false;
                status = result;
                toast(result);
                refresh();
            });
        });
    }
    static String time(long ms) {
        long sec = Math.max(0, ms) / 1000;
        if (sec >= 3600)
            return String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60);
        return String.format(Locale.ROOT, "%d:%02d", sec / 60, sec % 60);
    }
    VideoService observedVideo;
    final Player.Listener videoUpdates = new Player.Listener() {
        public void onEvents(Player p, Player.Events e) {
            if (started)
                mini();
        }
    };
    void observeVideo(VideoService v) {
        if (observedVideo == v)
            return;
        if (observedVideo != null)
            observedVideo.player.removeListener(videoUpdates);
        observedVideo = v;
        if (v != null)
            v.player.addListener(videoUpdates);
    }
    void mini() {
        if (mini == null)
            return;
        mini.removeAllViews();
        VideoService video = VideoService.active();
        observeVideo(started ? video : null);
        if (video != null && started) {
            LinearLayout row = line();
            pad(row, 8, 2);
            row.setBackgroundColor(palette.card);
            TextView title =
                label(Objects.toString(video.player.getMediaMetadata().title, "Video"), 15, palette.text, true);
            title.setMaxLines(1);
            title.setEllipsize(TextUtils.TruncateAt.END);
            weight(row, title);
            row.setOnClickListener(v -> startActivity(video.reopen()));
            boolean pause = video.player.getPlayWhenReady() && video.player.getPlaybackState() != Player.STATE_ENDED;
            iconAction(row, pause ? R.drawable.transport_pause : R.drawable.transport_play,
                pause ? "Pause video" : "Play video", 56, () -> {
                if (pause)
                    video.player.pause();
                else {
                    if (video.player.getPlaybackState() == Player.STATE_ENDED)
                        video.player.seekTo(0);
                    video.player.play();
                }
            });
            gap(row, 4);
            iconAction(row, R.drawable.transport_close, "Close video", 56, () -> {
                video.closeCurrent();
                mini();
            });
            mini.addView(row);
            mini.addView(new PlaybackScrubber(this, palette, video.player), -1, -2);
            return;
        }
        if (music == null || music.current() == null)
            return;
        Track t = music.current();
        LinearLayout row = line();
        pad(row, 8, 2);
        row.setBackgroundColor(palette.card);
        LinearLayout words = col();
        TextView name = label(music.reading ? t.album : t.title, 15, palette.text, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(name);
        TextView artist = label(t.artist, 12, palette.secondary, false);
        artist.setSingleLine(true);
        words.addView(artist);
        weight(row, words);
        row.setOnClickListener(v -> {
            if (music != null && music.reading)
                books.player();
            else
                playerDialog();
        });
        boolean pause = music.player.getPlayWhenReady() && music.player.getPlaybackState() != Player.STATE_ENDED;
        iconAction(row, pause ? R.drawable.transport_pause : R.drawable.transport_play,
            pause ? "Pause" : "Play", 56, () -> music.toggle());
        gap(row, 4);
        iconAction(row, R.drawable.transport_next,
            music.reading      ? "Next audiobook part"
                : music.spoken ? "Next episode"
                               : "Next song",
            56, () -> music.player.seekToNextMediaItem());
        mini.addView(row);
        mini.addView(new PlaybackScrubber(this, palette, music.player, music.reading ? music : null), -1, -2);
    }
    void queueDialog() {
        if (music != null && music.spoken) {
            hub.queue(true);
            return;
        }
        if (music == null || music.queue.isEmpty()) {
            toast("Your queue is empty.");
            return;
        }
        String[] items = new String[music.queue.size()];
        for (int i = 0; i < items.length; i++)
            items[i] = music.queue.get(i).title + "  ·  " + music.queue.get(i).artist;
        new AlertDialog.Builder(this)
            .setTitle("Playback queue")
            .setSingleChoiceItems(items, music.player.getCurrentMediaItemIndex(),
                (d, w) -> {
                    music.player.seekTo(w, 0);
                    music.player.prepare();
                    music.player.play();
                    d.dismiss();
                })
            .setNegativeButton("Close", null)
            .show();
    }
    void playerDialog() {
        if (music == null || music.current() == null)
            return;
        LinearLayout panel = col();
        pad(panel, 20, 12);
        TextView title = label("", 23, palette.text, true), artist = label("", 15, palette.secondary, false);
        panel.setBackgroundColor(palette.panel);
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
        panel.addView(cover, -1, Math.min(dp(180), getResources().getDisplayMetrics().heightPixels / 4));
        gap(panel, 12);
        panel.addView(title);
        panel.addView(artist);
        gap(panel, 12);
        panel.addView(new PlaybackScrubber(this, palette, music.player));
        LinearLayout buttons = line();
        panel.addView(buttons);
        weight(buttons, action("|‹", music.spoken ? "Previous episode" : "Previous song", () -> music.player.seekToPrevious(), false));
        gap(buttons, 5);
        TextView toggle = action("Play", "Play or pause", () -> music.toggle(), true);
        weight(buttons, toggle);
        gap(buttons, 5);
        weight(buttons,
            action("›|",
                music.reading      ? "Next audiobook part"
                    : music.spoken ? "Next episode"
                                   : "Next song",
                () -> music.player.seekToNextMediaItem(), false));
        AlertDialog.Builder playerWindow = new AlertDialog.Builder(this).setView(panel)
                                 .setPositiveButton("Queue", (d, w) -> queueDialog())
                                 .setNegativeButton("Close", null);
        if (music.spoken) playerWindow.setNeutralButton("Show notes", null);
        AlertDialog dialog = playerWindow.show();
        if (music.spoken) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            if (music != null && music.spoken && music.current() != null)
                EpisodeNotes.show(this, music.current().id);
        });
        Runnable tick = new Runnable() {
            String displayedId = "";
            public void run() {
                if (!dialog.isShowing() || music == null || music.current() == null)
                    return;
                if (!dialog.getWindow().getDecorView().hasWindowFocus()) return;
                Track t = music.current();
                if (!displayedId.equals(t.id)) {
                    displayedId = t.id;
                    covers.show(cover, t);
                    title.setText(t.title);
                    artist.setText(t.album.isEmpty() ? t.artist : t.artist + "  ·  " + t.album);
                }
                toggle.setText(music.player.getPlayWhenReady() ? "Pause" : "Play");
                handler.postDelayed(this, 400);
            }
        };
        View decor = dialog.getWindow().getDecorView();
        android.view.ViewTreeObserver.OnWindowFocusChangeListener focus = focused -> {
            handler.removeCallbacks(tick);
            if (focused) tick.run();
        };
        decor.getViewTreeObserver().addOnWindowFocusChangeListener(focus);
        openPlayerTick = tick;
        tick.run();
        dialog.setOnDismissListener(d -> {
            handler.removeCallbacks(tick);
            if (decor.getViewTreeObserver().isAlive())
                decor.getViewTreeObserver().removeOnWindowFocusChangeListener(focus);
            if (openPlayerTick == tick) openPlayerTick = null;
        });
    }
    @Override
    public void onBackPressed() {
        if (page.equals("Settings") && !preferences.section.isEmpty()) {
            preferences.open("");
            return;
        }
        if (page.equals("Audiobooks") && books.back())
            return;
        if (page.equals("Podcasts") && hub.back()) return;
        if (!detail.isEmpty() || !search.isEmpty()) {
            detail = "";
            search = "";
            list = null;
            screen();
        } else if (!page.equals("Music")) {
            page = "Music";
            screen();
        } else
            super.onBackPressed();
    }
}
