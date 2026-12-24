package dev.mymedia;

import static org.junit.Assert.*;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;

public class PortableLibraryTest {
    final Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
    final String namespace = "test-" + UUID.randomUUID();
    final File testDir = new File(ctx.getCacheDir(), namespace);
    final Context isolated = new android.content.ContextWrapper(ctx) {
        @Override
        public File getDatabasePath(String name) {
            testDir.mkdirs();
            return new File(testDir, name);
        }
        @Override
        public File getFilesDir() {
            testDir.mkdirs();
            return testDir;
        }
        @Override
        public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
            return ctx.getSharedPreferences(namespace + name, mode);
        }
    };
    final Library lib = new Library(isolated);
    final Podcasts pod = new Podcasts(lib);

    @Test public void migratesLegacyCredentialsOnReopen() throws Exception {
        String url = "https://example.invalid/private";
        String feed = Podcasts.hash(url), audio = url + "/audio?token=private", id = Podcasts.episodeId(feed, "", audio);
        // Build the pre-Keystore podcast tables, including the URL-keyed sync baseline.
        lib.close();
        File file = isolated.getDatabasePath("library.db");
        SQLiteDatabase.deleteDatabase(file);
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(file, null)) {
            lib.onUpgrade(db, 2, 10);
            db.execSQL("INSERT INTO feeds(id,url,title,login,password) VALUES(?,?,'Demo','old-user','old-pass')",
                new Object[] {feed, url});
            db.execSQL("INSERT INTO episodes(id,feed,title,url,guid,website) VALUES(?,?,'One',?,?,?)",
                new Object[] {id, feed, audio, audio, audio});
            db.execSQL("INSERT INTO gp_sub VALUES(?,1)", new Object[] {url});
            db.setVersion(10);
        }
        lib.prefs.edit().putString("token", "old-jellyfin").commit();
        isolated.getSharedPreferences("audiobookshelf", 0).edit()
            .putString("access", "old-access").putString("refresh", "old-refresh").commit();
        isolated.getSharedPreferences("nextcloudPodcasts", 0).edit().putString("password", "old-cloud").commit();
        lib.close();
        for (int attempt = 0; attempt < 2; attempt++) {
            try (Library upgraded = new Library(isolated)) {
                assertEquals(feed, upgraded.value("SELECT feed FROM gp_sub WHERE active=1"));
                assertEquals(Podcasts.hash(audio), upgraded.value("SELECT urlHash FROM episodes WHERE id=?", id));
                String rss = upgraded.value("SELECT url FROM feeds WHERE id=?", feed);
                assertFalse(rss.contains(url));
                assertEquals(url, Secrets.open(feed + ":url", rss));
                for (String column : new String[] {"url", "guid", "website"}) {
                    String raw = upgraded.value("SELECT " + column + " FROM episodes WHERE id=?", id);
                    assertFalse(raw.contains("private"));
                    assertEquals(audio, Secrets.open(id + ":" + column, raw));
                }
                String stored = upgraded.value("SELECT password FROM feeds WHERE id=?", feed);
                assertNotEquals("old-pass", stored);
                assertEquals("old-pass", Secrets.open(feed + ":password", stored));
                assertEquals("old-user", Secrets.open(feed + ":login", upgraded.value("SELECT login FROM feeds WHERE id=?", feed)));
                for (String[] entry : new String[][]{{"library","token","old-jellyfin"},
                    {"audiobookshelf","access","old-access"},{"audiobookshelf","refresh","old-refresh"},
                    {"nextcloudPodcasts","password","old-cloud"}}) {
                    var prefs = isolated.getSharedPreferences(entry[0], 0);
                    assertFalse(prefs.contains(entry[1]));
                    String cipher = prefs.getString("secure." + entry[1], "");
                    assertNotEquals(entry[2], cipher);
                    assertEquals(entry[2], Secrets.open(entry[1], cipher));
                }
            }
        }
    }

    @org.junit.After
    public void cleanup() throws Exception {
        lib.close();
        ctx.deleteSharedPreferences(namespace + "library");
        ctx.deleteSharedPreferences(namespace + "audiobookshelf");
        ctx.deleteSharedPreferences(namespace + "VideoActivity");
        ctx.deleteSharedPreferences(namespace + "nextcloudPodcasts");
        try (java.util.stream.Stream<java.nio.file.Path> paths = java.nio.file.Files.walk(testDir.toPath())) {
            for (java.nio.file.Path path :
                paths.sorted(Comparator.reverseOrder()).toArray(java.nio.file.Path[] ::new))
                java.nio.file.Files.delete(path);
        }
    }
    @Test
    public void audiobookRequestsRequireTheOriginalServerAndAccount() throws Exception {
        var prefs = isolated.getSharedPreferences("audiobookshelf", 0);
        prefs.edit().putString("server", "https://one.invalid").putString("scope", "reader").commit();
        ShelfApi api = new ShelfApi(lib);
        api.active();
        prefs.edit().putString("server", "https://two.invalid").commit();
        assertThrows(IOException.class, api::active);
        prefs.edit().putString("server", api.base).putString("scope", "other").commit();
        assertThrows(IOException.class, api::active);
    }

    @Test
    public void feedEditsKeepPasswordsOnlyForTheSameLogin() throws Exception {
        String id = pod.subscribe("https://example.invalid/private", "listener", "first", false);
        String query = "SELECT password FROM feeds WHERE id=?";
        String saved = lib.value(query, id);
        pod.editAccess(id, "listener", "", false, true);
        assertEquals(saved, lib.value(query, id));
        assertEquals("1", lib.value("SELECT automatic FROM feeds WHERE id=?", id));
        pod.editAccess(id, "listener", "replacement", false, false);
        assertEquals("replacement", Secrets.open(id + ":password", lib.value(query, id)));
        pod.editAccess(id, "other", "", false, false);
        assertEquals("", lib.value(query, id));
        pod.editAccess(id, "other", "new", false, false);
        pod.editAccess(id, "other", "", true, false);
        assertEquals("", lib.value(query, id));
    }

    @Test
    public void choosingADownloadClearsOnlyThatInboxEntry() throws Exception {
        String url = "https://example.invalid/choices";
        String feed = pod.subscribe(url, "", "", false);
        String xml = "<rss><channel><item><guid>one</guid><enclosure url='/one.mp3'/></item>"
            + "<item><guid>two</guid><enclosure url='/two.mp3'/></item></channel></rss>";
        Podcasts.Feed data = Podcasts.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), new URL(url));
        pod.merge(feed, url, data);
        String id = Podcasts.episodeId(feed, "one", ""), other = Podcasts.episodeId(feed, "two", "");
        pod.db.execSQL("UPDATE episodes SET position=12000 WHERE id=?", new Object[] {id});
        lib.prefs.edit().putBoolean("offline", true).commit();
        assertEquals(Podcasts.DownloadChoice.CONFIRM, pod.chooseDownload(id, false));
        assertEquals("1", lib.value("SELECT inbox FROM episodes WHERE id=? AND wanted=0", id));
        assertEquals(Podcasts.DownloadChoice.QUEUED, pod.chooseDownload(id, true));
        pod.merge(feed, url, data);
        assertEquals("0", lib.value("SELECT inbox FROM episodes WHERE id=? AND wanted=2 AND played=0 AND position=12000", id));
        assertEquals("1", lib.value("SELECT inbox FROM episodes WHERE id=? AND wanted=0", other));

        // A pending request from an earlier version can still have an inbox entry.
        String request = lib.value("SELECT downloadRequest FROM episodes WHERE id=?", id);
        assertFalse(request.isEmpty());
        pod.db.execSQL("UPDATE episodes SET inbox=1 WHERE id=?", new Object[] {id});
        assertEquals(Podcasts.DownloadChoice.ALREADY_QUEUED, pod.chooseDownload(id, false));
        assertEquals(request, lib.value("SELECT downloadRequest FROM episodes WHERE id=? AND inbox=0 AND wanted=2", id));

        // An automatic transfer can finish while the size confirmation is open.
        assertEquals(Podcasts.DownloadChoice.CONFIRM, pod.chooseDownload(other, false));
        File copy = pod.file(other);
        copy.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(copy)) { out.write(1); }
        assertEquals(Podcasts.DownloadChoice.ON_PHONE, pod.chooseDownload(other, true));
        assertEquals("0", lib.value("SELECT inbox FROM episodes WHERE id=? AND wanted=0 AND played=0", other));
        assertTrue(pod.ready(other));
    }
    @Test
    public void clearPendingOnlyResetsDownloadRequests() throws Exception {
        String feed = pod.subscribe("https://example.invalid/pending", "", "", true);
        String done = Podcasts.episodeId(feed, "done", ""), pending = Podcasts.episodeId(feed, "pending", ""),
               failed = Podcasts.episodeId(feed, "failed", ""), automatic = Podcasts.episodeId(feed, "new", "");
        for (String id : new String[] {done, pending, failed, automatic}) {
            pod.db.execSQL(
                "INSERT INTO "
                + "episodes(id,feed,title,url,published,inbox,position,played,wanted,error,downloadRequest)"
                    + " VALUES(?,?,?,?,1,1,91000,0,?,?,?)",
                new Object[] {id, feed, "Episode", "https://example.invalid/audio",
                    id.equals(done)            ? 0
                        : id.equals(automatic) ? 1
                                               : 2,
                    id.equals(failed) ? "Server returned HTTP 404." : "", "request"});
        }
        File copy = pod.file(done);
        copy.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(copy)) {
            out.write(1);
        }
        assertEquals(3, pod.clearPendingDownloads());
        assertTrue(pod.ready(done));
        assertEquals("4",
            lib.value("SELECT count(*) FROM episodes WHERE feed=? AND wanted=0 AND error='' AND inbox=1 AND "
                      + "position=91000",
                feed));
        assertEquals("", lib.value("SELECT downloadRequest FROM episodes WHERE id=?", pending));
        assertEquals("1", lib.value("SELECT automatic FROM feeds WHERE id=?", feed));
        assertEquals(0, pod.clearPendingDownloads());
    }
    @Test
    public void tenSecondSeeksClampAndRangeSizesUseTheWholeFile() {
        assertEquals(0, PlaybackScrubber.skipTarget(4200, 30000, false));
        assertEquals(12000, PlaybackScrubber.skipTarget(22000, 30000, false));
        assertEquals(22000, PlaybackScrubber.skipTarget(12000, 30000, true));
        assertEquals(30000, PlaybackScrubber.skipTarget(29600, 30000, true));
        assertEquals(12500, PlaybackScrubber.skipTarget(2500, -1, true));
        assertEquals(20000000000L, Podcasts.rangeTotal("bytes 0-0/20000000000"));
        assertEquals(-1, Podcasts.rangeTotal("bytes 0-0/*"));
        assertEquals(-1, Podcasts.rangeTotal(null));
    }
    @Test
    public void enclosureSizesFollowTheSelectedUrlAndRemainAvailableOffline() throws Exception {
        String base = "https://example.invalid/show";
        String feed = pod.subscribe(base, "", "", false);
        for (String tag : new String[] {"rss", "atom"}) {
            boolean atom = tag.equals("atom");
            String xml = atom ? "<feed><entry><title>Part</title><id>atom</id><link rel='enclosure' "
                    + "href='/atom' length='34567'/></entry></feed>"
                              : "<rss><channel><item><title>Part</title><guid>rss</guid><enclosure url='/rss' "
                    + "length='34567'/></item></channel></rss>";
            Podcasts.Feed data =
                Podcasts.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), new URL(base));
            assertEquals(34567, data.entries.get(0).bytes);
            pod.merge(feed, base, data);
            String id = Podcasts.episodeId(feed, tag, data.entries.get(0).url);
            assertEquals(34567, pod.downloadSize(id));
            lib.prefs.edit().putBoolean("offline", true).commit();
            data.entries.get(0).bytes = 0;
            pod.merge(feed, base, data);
            assertEquals(34567, pod.downloadSize(id));
            data.entries.get(0).url = base + "/replacement";
            pod.merge(feed, base, data);
            assertEquals(0, pod.downloadSize(id));
        }
    }
    @Test
    public void estimatesDistinguishKnownTotalsLowerBoundsAndMissingSizes() {
        DownloadPrompt.Size batch = new DownloadPrompt.Size();
        batch.add(2000000000L);
        batch.add(2000000000L);
        assertEquals(4000000000L, batch.bytes);
        assertTrue(batch.message(ctx).startsWith("This download will use"));
        DownloadPrompt.Size subtitle = new DownloadPrompt.Size();
        subtitle.add(-1);
        assertTrue(subtitle.message(ctx).contains("unavailable"));
        batch.include(subtitle);
        assertTrue(batch.message(ctx).startsWith("At least"));
        assertTrue(batch.message(ctx).endsWith("1 file."));
        assertEquals("Not connected", SettingsScreen.identity(false, "previous", "https://example.invalid"));
    }
    @Test
    public void audiobookBackupRestoresAccountBookmarksAndKeepsNewerProgress() throws Exception {
        var account = isolated.getSharedPreferences("audiobookshelf", 0);
        account.edit().putString("scope", "reader").commit();
        BookLibrary books = new BookLibrary(lib);
        String id = ShelfApi.key("reader", "sample"), other = ShelfApi.key("another", "sample");
        books.db.execSQL("INSERT INTO books(id,scope,title,author,length,visible) VALUES(?,?,?,?,?,1)",
            new Object[] {id, "reader", "Sample book", "Author", 200000});
        books.db.execSQL("INSERT INTO book_progress VALUES(?,?,?,?,1)", new Object[] {id, 118000, 0, 200});
        File backup = new File(testDir, "book.backup");
        char[] pass = "fixture-only passphrase".toCharArray();
        PortableBackup.write(lib, Uri.fromFile(backup), pass);
        books.db.delete("books", null, null);
        books.db.delete("book_progress", null, null);
        PortableBackup.restore(lib, Uri.fromFile(backup), pass);
        assertEquals(118000, books.book(id).position());
        assertFalse(books.book(id).finished());
        assertFalse(books.ready(books.book(id)));
        books.db.execSQL(
            "UPDATE book_progress SET finished=1,pos=200000,stamp=201 WHERE id=?", new Object[] {id});
        PortableBackup.restore(lib, Uri.fromFile(backup), pass);
        BookJobs.remove(books, id);
        assertTrue(books.book(id).finished());
        assertEquals(200000, books.book(id).position());
        account.edit().putString("scope", "another").commit();
        assertNull(new BookLibrary(lib).book(id));
        assertNull(new BookLibrary(lib).book(other));
        assertTrue(new BookLibrary(lib).list().isEmpty());
    }
    @Test
    public void inboxAndFilesSurviveRefresh() throws Exception {
        String url = "https://example.invalid/fixture/" + UUID.randomUUID(),
               feed = pod.subscribe(url, "", "", true);
        StringBuilder xml = new StringBuilder("<rss><channel><title>Fixture</title>");
        for (int i = 1; i <= 5; i++)
            xml.append("<item><title>Episode ")
                .append(i)
                .append("</title><guid>")
                .append(i)
                .append("</guid><pubDate>Mon, 0")
                .append(i)
                .append(" May 2023 12:00:00 GMT</pubDate><enclosure url='/e")
                .append(i)
                .append(".mp3'/></item>");
        xml.append("</channel></rss>");
        Podcasts.Feed data = Podcasts.parse(
            new ByteArrayInputStream(xml.toString().getBytes(StandardCharsets.UTF_8)), new URL(url));
        pod.merge(feed, url, data);
        assertEquals("3", lib.value("SELECT COUNT(*) FROM episodes WHERE inbox=1 AND feed=?", feed));
        String id = Podcasts.episodeId(feed, "5", "");
        assertEquals("1", lib.value("SELECT wanted FROM episodes WHERE id=?", id));
        File file = pod.file(id);
        file.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(1);
        }
        assertTrue(pod.ready(id));
        pod.remove(id, true);
        pod.merge(feed, url, data);
        assertFalse(pod.ready(id));
        assertEquals("1", lib.value("SELECT played FROM episodes WHERE id=?", id));
        assertEquals("0", lib.value("SELECT wanted FROM episodes WHERE id=?", id));
        Podcasts.Entry next = new Podcasts.Entry();
        next.guid = "6";
        next.url = url + "/six.mp3";
        next.title = "Six";
        data.entries.add(0, next);
        pod.merge(feed, url, data);
        assertEquals(
            "1", lib.value("SELECT inbox FROM episodes WHERE id=?", Podcasts.episodeId(feed, "6", "")));
    }
    @Test
    public void episodeRuntimeSurvivesRefreshAndOlderDownloadsWorkOffline() throws Exception {
        String url = "https://example.invalid/durations", feed = pod.subscribe(url, "", "", false);
        String xml = "<rss xmlns:itunes='http://www.itunes.com/dtds/podcast-1.0.dtd'><channel><item>"
            + "<guid>long</guid><itunes:duration>1:07:09</itunes:duration><enclosure url='/a.mp3'/>"
            + "</item></channel></rss>";
        Podcasts.Feed data = Podcasts.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), new URL(url));
        String id = Podcasts.episodeId(feed, "long", "");
        pod.merge(feed, url, data);
        assertEquals(4029, pod.durationSeconds(id));
        assertEquals("1:07:09 · Show", MediaHub.episodeSubtitle("Show", pod.durationSeconds(id)));
        data.entries.get(0).durationSeconds = 0;
        pod.merge(feed, url, data);
        assertEquals(4029, pod.durationSeconds(id));
        assertEquals(159, Podcasts.parseDuration("2:39"));
        assertEquals(1800, Podcasts.parseDuration("1800"));
        assertEquals(0, Podcasts.parseDuration("1:60"));
        assertEquals(0, Podcasts.parseDuration("unknown"));
        assertEquals(0, Podcasts.parseDuration("9999999999999999999"));
        pod.db.execSQL("UPDATE episodes SET total=0,position=1200 WHERE id=?", new Object[]{id});
        File audio = pod.file(id);
        audio.getParentFile().mkdirs();
        try (InputStream in = InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("tone.flac")) {
            java.nio.file.Files.copy(in, audio.toPath());
        }
        pod.fillDownloadDurations();
        assertEquals(2, pod.durationSeconds(id));
        assertEquals(1200, pod.episode(id).resumeMs);
    }
    @Test
    public void clearingInboxAndUnsubscribingPreserveEpisodeState() throws Exception {
        String firstUrl = "https://example.invalid/one", secondUrl = "https://example.invalid/two";
        String first = pod.subscribe(firstUrl, "", "", true);
        String second = pod.subscribe(secondUrl, "", "", true);
        Podcasts.Feed data = new Podcasts.Feed();
        for (String name : new String[]{"start", "finish"}) {
            Podcasts.Entry entry = new Podcasts.Entry();
            entry.guid = name;
            entry.title = name;
            entry.url = firstUrl + "/" + name;
            data.entries.add(entry);
        }
        pod.merge(first, firstUrl, data);
        pod.merge(second, secondUrl, data);
        String id = Podcasts.episodeId(first, "start", "");
        File copy = pod.file(id);
        copy.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(copy)) { out.write(1); }
        pod.db.execSQL("UPDATE episodes SET position=4000,wanted=2 WHERE id=?", new Object[]{id});
        pod.clearInbox();
        pod.merge(first, firstUrl, data);
        assertEquals("0", lib.value("SELECT SUM(inbox) FROM episodes WHERE id<>?", ""));
        assertEquals("2", lib.value("SELECT wanted FROM episodes WHERE id=?", id));
        String pending = Podcasts.episodeId(first, "finish", "");
        assertEquals("1", lib.value("SELECT wanted FROM episodes WHERE id=?", pending));
        pod.unsubscribe(first);
        Podcasts.Entry fresh = new Podcasts.Entry();
        fresh.guid = "third";
        fresh.url = firstUrl + "/third.mp3";
        data.entries.add(0, fresh);
        pod.merge(first, firstUrl, data); // A refresh already in flight when unfollowed.
        pod.merge(second, secondUrl, data);
        assertEquals("", lib.value("SELECT id FROM episodes WHERE id=?", Podcasts.episodeId(first, "third", "")));
        assertEquals("1", lib.value("SELECT inbox FROM episodes WHERE id=?", Podcasts.episodeId(second, "third", "")));
        assertEquals("0", lib.value("SELECT wanted FROM episodes WHERE id=?", pending));
        assertEquals("2", lib.value("SELECT wanted FROM episodes WHERE id=?", id));
        assertTrue(pod.ready(id));
        assertEquals(4000L, pod.episode(id).resumeMs);
        File backup = new File(testDir, "archived.mmbackup");
        char[] pass = "fixture passphrase".toCharArray();
        PortableBackup.write(lib, Uri.fromFile(backup), pass);
        pod.db.delete("feeds", "id=?", new String[]{first});
        PortableBackup.restore(lib, Uri.fromFile(backup), pass);
        assertEquals("0", lib.value("SELECT subscribed FROM feeds WHERE id=?", first));
        assertEquals(first, pod.subscribe(firstUrl, "", "", false));
        pod.merge(first, firstUrl, data);
        assertEquals("1", lib.value("SELECT inbox FROM episodes WHERE id=?", Podcasts.episodeId(first, "third", "")));
        assertEquals("0", lib.value("SELECT inbox FROM episodes WHERE id=?", id));
    }
    @Test
    public void archivedShowsKeepNotesAcrossImportsAndBackup() throws Exception {
        String url = "https://example.invalid/shows/feed.xml";
        String feed = pod.subscribe(url, "", "", true);
        String xml = "<rss xmlns:content='http://purl.org/rss/1.0/modules/content/'><channel>"
            + "<item><guid>1</guid><link>episode</link><description>Short teaser</description>"
            + "<content:encoded><![CDATA[<p>Full notes with <a href='map'>the map</a>.</p>]]></content:encoded>"
            + "<enclosure url='episode.mp3'/></item></channel></rss>";
        Podcasts.Feed data = Podcasts.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), new URL(url));
        pod.merge(feed, url, data);
        String id = Podcasts.episodeId(feed, "1", ""), notes = data.entries.get(0).notes;
        assertTrue(notes.contains("the map"));
        assertEquals("https://example.invalid/shows/episode", Secrets.open(id + ":website", lib.value("SELECT website FROM episodes WHERE id=?", id)));
        pod.db.execSQL("UPDATE episodes SET position=15000 WHERE id=?", new Object[]{id});
        pod.archive(feed);
        assertEquals("0", lib.value("SELECT wanted FROM episodes WHERE id=?", id));
        data.entries.get(0).guid = "2";
        pod.merge(feed, url, data);
        assertEquals("1", lib.value("SELECT COUNT(*) FROM episodes WHERE feed=?", feed));
        File opml = new File(testDir, "shows.opml");
        try (FileWriter out = new FileWriter(opml)) { out.write("<opml><body><outline xmlUrl='" + url + "'/></body></opml>"); }
        HistoryImport.opml(pod, Uri.fromFile(opml));
        assertEquals("2", lib.value("SELECT subscribed FROM feeds WHERE id=?", feed));
        File copy = new File(testDir, "memory.mmbackup");
        char[] pass = "example archive".toCharArray();
        PortableBackup.write(lib, Uri.fromFile(copy), pass);
        pod.restoreShow(feed);
        pod.db.delete("episodes", "id=?", new String[]{id});
        PortableBackup.restore(lib, Uri.fromFile(copy), pass);
        assertEquals("2", lib.value("SELECT subscribed FROM feeds WHERE id=?", feed));
        assertEquals(notes, lib.value("SELECT notes FROM episodes WHERE id=?", id));
        assertEquals(15000, pod.episode(id).resumeMs);
        pod.restoreShow(feed);
        pod.merge(feed, url, data);
        assertEquals("1", lib.value("SELECT wanted FROM episodes WHERE id=?", Podcasts.episodeId(feed, "2", "")));
        assertEquals("0", lib.value("SELECT inbox FROM episodes WHERE id=?", id));
    }

    @Test
    public void atomXhtmlNotesAndLinksRemainReadable() throws Exception {
        String url = "https://example.invalid/feed";
        String xml = "<feed xmlns='http://www.w3.org/2005/Atom'><entry><title>One</title>"
            + "<content type='xhtml'><div xmlns='http://www.w3.org/1999/xhtml'><p>R&amp;D "
            + "<a href='/ref'>reference</a></p></div></content><summary>Teaser</summary>"
            + "<link rel='enclosure' href='/episode.mp3'/><link rel='alternate' href='/ep/1'/></entry></feed>";
        Podcasts.Entry ep = Podcasts.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), new URL(url)).entries.get(0);
        assertEquals("https://example.invalid/ep/1", ep.website);
        android.text.SpannableStringBuilder body = EpisodeNotes.format(null, ep.notes, ep.website);
        assertEquals("R&D reference", body.toString().trim());
        assertEquals(1, body.getSpans(0, body.length(), android.text.style.ClickableSpan.class).length);
        body = EpisodeNotes.format(null, "<a href='intent:other'>Ignore</a> https://example.org", ep.website);
        assertEquals(1, body.getSpans(0, body.length(), android.text.style.ClickableSpan.class).length);
        assertEquals("https://example.invalid/ref", EpisodeNotes.webUrl(ep.website, "/ref"));
    }

    @Test
    public void nextcloudProgressMatchesGuidAndHonorsNewerLocalChanges() throws Exception {
        String url = "https://example.invalid/audio";
        String feed = pod.subscribe(url, "", "", false);
        String id = Podcasts.episodeId(feed, "p1", "");
        Podcasts.Feed data = new Podcasts.Feed();
        Podcasts.Entry entry = new Podcasts.Entry();
        entry.url = url + "/new-location";
        entry.guid = "p1";
        data.entries.add(entry);
        pod.merge(feed, url, data);
        org.json.JSONObject action = new org.json.JSONObject()
                                         .put("action", "PLAY")
                                         .put("podcast", url)
                                         .put("guid", "p1")
                                         .put("episode", url + "/old-location")
                                         .put("total", 120)
                                         .put("position", 18)
                                         .put("timestamp", "2024-01-03T12:00:00+00:00");
        org.json.JSONArray actions = new org.json.JSONArray().put(action);
        GPodder sync = new GPodder(lib);
        sync.receive(actions);
        assertEquals(18000, pod.episode(id).resumeMs);
        action.remove("guid");
        action.put("episode", entry.url).put("timestamp", "2024-01-03T12:01:00+00:00").put("position", 19);
        sync.receive(actions);
        assertEquals(19000, pod.episode(id).resumeMs);
        assertEquals("0", lib.value("SELECT syncDirty FROM episodes WHERE id=?", id));
        pod.db.execSQL("UPDATE episodes SET position=90000 WHERE id=?", new Object[] {id});
        sync.receive(actions);
        assertEquals(90000, pod.episode(id).resumeMs);
        assertEquals("1", lib.value("SELECT syncDirty FROM episodes WHERE id=?", id));
        action.put("timestamp", java.time.Instant.now().plusSeconds(10).toString()).put("position", 120);
        sync.receive(actions);
        assertEquals("1", lib.value("SELECT played FROM episodes WHERE id=?", id));
        assertEquals("0", lib.value("SELECT inbox FROM episodes WHERE id=?", id));
    }

    @Test
    public void onlyFollowedCredentialFreePlaysLeaveTheDevice() throws Exception {
        String base = "https://example.invalid/", bad = "https://user:secret@example.invalid/";
        GPodder.configure(lib, base, "first", "");
        for (String name : new String[] {"followed", "archived", "unfollowed", "badFeed", "badAudio"}) {
            String url = base + name, feed = pod.subscribe(url, "", "", false);
            Podcasts.Feed data = new Podcasts.Feed();
            Podcasts.Entry entry = new Podcasts.Entry();
            entry.url = url + "/episode?token=demo";
            data.entries.add(entry);
            pod.merge(feed, url, data);
            String id = Podcasts.episodeId(feed, "", entry.url);
            assertFalse(lib.value("SELECT url FROM episodes WHERE id=?", id).contains("token=demo"));
            if (name.equals("archived")) pod.archive(feed);
            if (name.equals("unfollowed")) pod.unsubscribe(feed);
            if (name.equals("badFeed"))
                pod.db.execSQL("UPDATE feeds SET url=? WHERE id=?", new Object[] {Secrets.seal(feed + ":url", bad), feed});
            if (name.equals("badAudio"))
                pod.db.execSQL("UPDATE episodes SET url=? WHERE id=?", new Object[] {Secrets.seal(id + ":url", bad), id});
        }
        pod.db.execSQL("UPDATE episodes SET position=9000");
        for (String account : new String[] {"first", "second"}) {
            GPodder.configure(lib, base, account, "");
            org.json.JSONArray pending = new GPodder(lib).pending(new ArrayList<>());
            assertEquals(1, pending.length());
            assertEquals(base + "followed", pending.getJSONObject(0).getString("podcast"));
            assertEquals(base + "followed/episode?token=demo", pending.getJSONObject(0).getString("episode"));
        }
        File destination = new File(testDir, "existing.mmbackup");
        byte[] original = {1, 2, 3};
        java.nio.file.Files.write(destination.toPath(), original);
        for (String table : new String[] {"feeds", "episodes"}) {
            try {
                PortableBackup.write(lib, Uri.fromFile(destination), "demo backup".toCharArray());
                fail("Exported an unsafe URL from " + table);
            } catch (PortableBackup.InvalidPodcastUrl expected) {
                assertArrayEquals(original, java.nio.file.Files.readAllBytes(destination.toPath()));
            }
            // Remove the bad feed so the second attempt reaches the bad enclosure.
            if (table.equals("feeds"))
                pod.db.delete("feeds", "id=?", new String[] {Podcasts.hash(base + "badFeed")});
        }
    }

    @Test
    public void unsafeLegacyBackupStillRollsBack() throws Exception {
        File file = new File(testDir, "legacy.mmbackup");
        Uri backup = Uri.fromFile(file);
        char[] pass = "demo backup".toCharArray();
        String good = "https://example.invalid/feed", bad = "https://user:secret@example.invalid/feed";
        org.json.JSONArray feeds = new org.json.JSONArray();
        for (String url : new String[] {good, bad})
            feeds.put(new org.json.JSONArray(Arrays.asList(Podcasts.hash(url), url, "Show", 0, 0, "", "", 1)));
        org.json.JSONObject data = new org.json.JSONObject().put("feeds", feeds);
        byte[] salt = new byte[16], nonce = new byte[12];
        java.security.SecureRandom random = new java.security.SecureRandom();
        random.nextBytes(salt);
        random.nextBytes(nonce);
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(PortableBackup.MAGIC);
            out.write(salt);
            out.write(nonce);
            try (OutputStream payload = new java.util.zip.GZIPOutputStream(new javax.crypto.CipherOutputStream(
                     out, PortableBackup.cipher(pass, salt, nonce, javax.crypto.Cipher.ENCRYPT_MODE)))) {
                payload.write(data.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
        try {
            PortableBackup.restore(lib, backup, pass);
            fail("Restored credentials in a URL");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("embedded credentials"));
        }
        assertEquals("0", lib.value("SELECT COUNT(*) FROM feeds"));
    }

    @Test
    public void deviceIdIsStableOnlyForTheSameServerBase() {
        lib.prefs.edit().putString("device", "legacy").commit();
        String id = Jellyfin.deviceId(lib, "https://EXAMPLE.invalid:443/base/");
        assertNotEquals("legacy", id);
        assertEquals(id, Jellyfin.deviceId(lib, "https://example.invalid/x/../base"));
        for (String base : new String[] {"https://other.invalid/base", "https://example.invalid:444/base",
                "https://example.invalid/Base"})
            assertNotEquals(id, Jellyfin.deviceId(lib, base));
    }

    @Test
    public void accessFollowsFoldersQueuesTransfersAndCopies() throws Exception {
        String tree = "content://example.invalid/tree/root", child = tree + "/document/song";
        int read = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION;
        int both = read | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        for (String key : new String[] {"tree", "videoTree", "bookTree"}) {
            lib.prefs.edit().putString(key, tree).commit();
            assertEquals(both, PhoneFolders.requiredAccess(lib, tree));
            lib.prefs.edit().remove(key).commit();
        }
        for (String key : new String[] {"browseMusic", "browseVideos"}) {
            lib.prefs.edit().putStringSet(key, Collections.singleton(tree)).commit();
            assertEquals(read, PhoneFolders.requiredAccess(lib, tree));
            lib.prefs.edit().remove(key).commit();
        }
        Track track = new Track();
        track.uri = child;
        for (String key : new String[] {"queue", "pod.queue"}) {
            lib.prefs.edit().putString(key, new org.json.JSONArray().put(track.json()).toString()).commit();
            assertEquals(read, PhoneFolders.requiredAccess(lib, tree));
            assertEquals(read, PhoneFolders.requiredAccess(lib, child));
            lib.prefs.edit().remove(key).commit();
        }
        for (String table : new String[] {"jobs", "book_jobs", "copies", "book_files"}) {
            boolean job = table.endsWith("jobs");
            pod.db.execSQL("INSERT INTO " + table + "(id," + (job ? "tree" : "uri") + ") VALUES('one',?)",
                new Object[] {job ? tree : child});
            assertEquals(both, PhoneFolders.requiredAccess(lib, tree));
            if (table.equals("jobs")) {
                pod.db.execSQL("UPDATE jobs SET tree='other',partial=?", new Object[] {child});
                assertEquals(both, PhoneFolders.requiredAccess(lib, tree));
            }
            pod.db.delete(table, null, null);
            assertEquals(0, PhoneFolders.requiredAccess(lib, tree));
        }
    }

    @Test
    public void filesCanResolveBothAudioAndVideo() {
        for (String type : new String[] {"audio/flac", "video/mp4", "audio/ogg", "video/x-matroska"}) {
            android.content.Intent view =
                new android.content.Intent(android.content.Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse("content://example.invalid/document/media"), type)
                    .setPackage(ctx.getPackageName());
            assertNotNull(type, view.resolveActivity(ctx.getPackageManager()));
        }
        android.content.Intent binary =
            new android.content.Intent(android.content.Intent.ACTION_VIEW).setPackage(ctx.getPackageName());
        binary.setDataAndType(
            Uri.parse("content://example.invalid/document/album/disc.mkv"), "application/octet-stream");
        assertNotNull(binary.resolveActivity(ctx.getPackageManager()));
        binary.setDataAndType(
            Uri.parse("content://example.invalid/document/manual.pdf"), "application/octet-stream");
        assertNull(binary.resolveActivity(ctx.getPackageManager()));
    }

    @Test
    public void movingPhonesKeepsServerQueueAndSkipsUnmatchedFileIds() throws Exception {
        Track local = new Track();
        local.id = "content://media/external/audio/media/999";
        local.title = UUID.randomUUID().toString();
        Track remote = new Track();
        remote.id = "jf:fixture:abc";
        remote.title = "Saved stream";
        org.json.JSONArray list = new org.json.JSONArray().put(local.json()).put(remote.json());
        org.json.JSONObject settings =
            new org.json.JSONObject().put("queue", list.toString()).put("current", 1).put("position", 42000);
        PortableBackup.relinkLocalQueue(lib, settings);
        org.json.JSONArray linked = new org.json.JSONArray(settings.getString("queue"));
        assertEquals(1, linked.length());
        assertEquals(remote.id, linked.getJSONObject(0).getString("id"));
        assertEquals(0, settings.getInt("current"));
        assertEquals(42000, settings.getLong("position"));
    }
    @Test
    public void splitAcrossCalendarBoundaries() {
        long end = java.time.Instant.parse("2027-01-01T00:00:02Z").toEpochMilli();
        for (String kind : new String[] {"Music", "Movies", "TV shows", "Podcasts", "Local video"}) {
            Listening.record(lib, kind, kind, "Test item", 5000, end, java.time.ZoneOffset.UTC);
            assertEquals(
                "3000", lib.value("SELECT ms FROM listening WHERE day='2026-12-31' AND kind=?", kind));
            assertEquals(
                "2000", lib.value("SELECT ms FROM listening WHERE day='2027-01-01' AND kind=?", kind));
        }
        assertTrue(Listening.report(lib, "2026-12").contains("15s total"));
        assertTrue(Listening.report(lib, "2027").contains("10s total"));
        assertTrue(Listening.report(lib, "").contains("Longest streak   2 days"));
    }
    @Test
    public void migrateFiveHundredHoursAndRestoreTwice() throws Exception {
        File antenna = File.createTempFile("antennapod", ".db", ctx.getCacheDir()),
             backup = File.createTempFile("portable", ".mmbackup", ctx.getCacheDir());
        String feedUrl = "https://example.invalid/" + UUID.randomUUID(), feed = Podcasts.hash(feedUrl),
               id = Podcasts.episodeId(feed, "ep", "");
        try {
            try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(antenna, null)) {
                db.execSQL("CREATE TABLE Feeds(id,title,download_url,username,password)");
                db.execSQL("CREATE TABLE FeedItems(id,feed,item_identifier,title,pubDate,read,description,link)");
                db.execSQL("CREATE TABLE "
                    + "FeedMedia(feeditem,download_url,position,played_duration,last_played_time)");
                db.execSQL("INSERT INTO Feeds VALUES(1,'Private demo',?,'member','synthetic')",
                    new Object[] {feedUrl});
                db.execSQL("INSERT INTO Feeds VALUES(2,'Bad','https://member:pass@example.invalid/feed','','')");
                db.execSQL("INSERT INTO FeedItems VALUES(2,1,'bad','Invalid',0,0,'','')");
                db.execSQL("INSERT INTO FeedMedia VALUES(2,'https://member:pass@example.invalid/audio',0,0,0)");
                db.execSQL("INSERT INTO FeedItems VALUES(1,1,'ep','Episode',0,0,'Saved notes','https://example.invalid/ep')");
                db.execSQL("INSERT INTO FeedMedia "
                    + "VALUES(1,'https://example.invalid/episode',123456,1800000000,1782864000000)");
            }
            HistoryImport.antenna(pod, Uri.fromFile(antenna));
            HistoryImport.antenna(pod, Uri.fromFile(antenna));
            assertEquals("1800000000", lib.value("SELECT ms FROM imported_time WHERE item=?", id));
            assertEquals("1", lib.value("SELECT COUNT(*) FROM feeds"));
            assertEquals("1", lib.value("SELECT COUNT(*) FROM episodes"));
            assertEquals("Saved notes", lib.value("SELECT notes FROM episodes WHERE id=?", id));
            assertEquals("https://example.invalid/ep", Secrets.open(id + ":website", lib.value("SELECT website FROM episodes WHERE id=?", id)));
            assertEquals("2026-07", lib.value("SELECT month FROM imported_time WHERE item=?", id));
            assertEquals(123456, pod.episode(id).resumeMs);
            pod.db.execSQL("INSERT INTO listening VALUES('2026-11-29','Music',?,'Recorded song',60000)",
                new Object[] {id});
            char[] pass = "demo-backup-phrase".toCharArray();
            PortableBackup.write(lib, Uri.fromFile(backup), pass);
            for (String table : new String[] {"feeds", "episodes", "imported_time", "listening"}) {
                String key = table.equals("feeds") ? feed : id;
                pod.db.delete(table,
                    (table.equals("imported_time") || table.equals("listening") ? "item" : "id") + "=?",
                    new String[] {key});
            }
            try {
                PortableBackup.restore(lib, Uri.fromFile(backup), "wrong".toCharArray());
                fail("Accepted wrong passphrase");
            } catch (java.security.GeneralSecurityException expected) {
            }
            assertEquals("", lib.value("SELECT url FROM feeds WHERE id=?", feed));
            for (int i = 0; i < 2; i++)
                PortableBackup.restore(lib, Uri.fromFile(backup), pass);
            assertEquals("1800000000", lib.value("SELECT ms FROM imported_time WHERE item=?", id));
            assertEquals(feedUrl, Secrets.open(feed + ":url", lib.value("SELECT url FROM feeds WHERE id=?", feed)));
            assertEquals("https://example.invalid/episode", Secrets.open(id + ":url",
                lib.value("SELECT url FROM episodes WHERE id=?", id)));
            assertEquals(Podcasts.hash("https://example.invalid/episode"),
                lib.value("SELECT urlHash FROM episodes WHERE id=?", id));
            assertEquals("60000", lib.value("SELECT ms FROM listening WHERE item=?", id));
            String stored = lib.value("SELECT password FROM feeds WHERE id=?", feed);
            assertNotEquals("synthetic", stored);
            assertEquals("synthetic", Secrets.open(feed + ":password", stored));
            assertEquals(123456, pod.episode(id).resumeMs);
        } finally {
            SQLiteDatabase.deleteDatabase(antenna);
            backup.delete();
        }
    }
}
