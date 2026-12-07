package dev.mymedia;

import android.app.job.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;
import java.io.*;
import java.net.HttpURLConnection;
import java.util.*;
import java.util.concurrent.*;

public final class BookJobs extends JobService {
    private static final int DOWNLOAD = 4811, PROGRESS = 4812;
    private final ExecutorService downloads = Executors.newSingleThreadExecutor(),
                                  progress = Executors.newSingleThreadExecutor();
    private final Map<Integer, JobParameters> active = new HashMap<>();
    private final Map<Integer, Future<?>> running = new HashMap<>();
    static void schedule(Library lib) {
        String scope = new ShelfApi(lib).scope;
        JobScheduler jobs = lib.context.getSystemService(JobScheduler.class);
        if (scope.isEmpty() || lib.offline()) {
            jobs.cancel(DOWNLOAD);
            jobs.cancel(PROGRESS);
            return;
        }
        for (int id : new int[] {DOWNLOAD, PROGRESS}) {
            String query = id == DOWNLOAD
                ? "SELECT j.id FROM book_jobs j JOIN books b ON j.id=b.id WHERE b.scope=? AND error='' LIMIT 1"
                : "SELECT p.id FROM book_progress p JOIN books b ON p.id=b.id WHERE b.scope=? AND dirty=1 "
                    + "LIMIT 1";
            if (jobs.getPendingJob(id) == null && !lib.value(query, scope).isEmpty())
                jobs.schedule(new JobInfo.Builder(id, new ComponentName(lib.context, BookJobs.class))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPersisted(true)
                        .build());
        }
    }
    @Override
    public boolean onStartJob(JobParameters params) {
        int job = params.getJobId();
        active.put(job, params);
        running.put(job, (job == DOWNLOAD ? downloads : progress).submit(() -> {
            BookLibrary books = new BookLibrary(Library.get(this));
            boolean retry = false, changed = false;
            String query = job == DOWNLOAD
                ? "SELECT j.id,j.generation FROM book_jobs j JOIN books b ON j.id=b.id WHERE scope=? AND "
                    + "error=''"
                : "SELECT p.id FROM book_progress p JOIN books b ON p.id=b.id WHERE scope=? AND dirty=1";
            try (Cursor c = books.db.rawQuery(query, new String[] {books.api.scope})) {
                while (c.moveToNext()) {
                    books.api.active();
                    String id = c.getString(0);
                    String generation = job == DOWNLOAD ? c.getString(1) : "";
                    try {
                        if (job == PROGRESS)
                            books.syncOne(id);
                        else {
                            download(books, id, generation);
                            books.lib.changed();
                        }
                        changed = true;
                    } catch (Exception e) {
                        if (job == PROGRESS || books.lib.offline() || Thread.currentThread().isInterrupted())
                            throw e;
                        books.db.execSQL("UPDATE book_jobs SET error=? WHERE id=? AND generation=?",
                            new Object[] {message(e), id, generation});
                        changed = true;
                    }
                }
            } catch (Exception e) {
                retry = true;
            }
            if (Thread.currentThread().isInterrupted())
                return;
            boolean again = retry, update = changed;
            getMainExecutor().execute(() -> {
                if (active.get(job) != params)
                    return;
                active.remove(job);
                running.remove(job);
                jobFinished(params, again);
                if (update)
                    books.lib.changed();
                if (!again)
                    new android.os.Handler(getMainLooper()).postDelayed(() -> schedule(books.lib), 500);
            });
        }));
        return true;
    }
    @Override
    public boolean onStopJob(JobParameters p) {
        if (active.get(p.getJobId()) != p)
            return false;
        active.remove(p.getJobId());
        Future<?> f = running.remove(p.getJobId());
        if (f != null)
            f.cancel(true);
        return true;
    }
    @Override
    public void onDestroy() {
        downloads.shutdownNow();
        progress.shutdownNow();
        super.onDestroy();
    }
    static String message(Exception e) {
        String m = e.getMessage();
        return m != null
                && (m.startsWith("Audiobookshelf returned HTTP") || m.startsWith("Sign in to")
                    || m.startsWith("Choose a writable") || m.startsWith("Enter the server")
                    || m.startsWith("Turn off offline"))
            ? m
            : "Check the server, connection, download permission and available storage.";
    }
    static synchronized void queue(BookLibrary b, String id, String tree) {
        b.db.execSQL("INSERT INTO book_jobs(id,tree,generation) VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET "
                + "error='',tree=excluded.tree,generation=excluded.generation",
            new Object[] {id, tree, UUID.randomUUID().toString()});
        schedule(b.lib);
    }
    private static void download(BookLibrary b, String id, String generation) throws Exception {
        BookLibrary.Book book = b.book(id);
        if (book == null)
            return;
        if (book.parts().equals("[]"))
            book = b.expand(id);
        String tree = b.lib.value("SELECT tree FROM book_jobs WHERE id=?", id);
        if (tree.isEmpty())
            return;
        for (Track part : b.tracks(book)) {
            guard(b, id, generation);
            if (b.lib.readable(b.copy(part.id)))
                continue;
            fetchPart(b, book, part, tree, generation);
        }
        b.db.delete("book_jobs", "id=? AND generation=?", new String[] {id, generation});
    }
    private static void guard(BookLibrary b, String book, String generation) throws IOException {
        b.api.active();
        if (b.lib.value("SELECT id FROM book_jobs WHERE id=? AND generation=?", book, generation).isEmpty())
            throw new InterruptedIOException("Download cancelled");
    }
    private static Uri destination(BookLibrary b, BookLibrary.Book book, Track part, String tree)
        throws IOException {
        Uri folder = Uri.parse(tree);
        Uri parent =
            DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder));
        String safe = book.title().replaceAll("[\\p{Cntrl}/\\\\:*?\"<>|]", "_");
        safe = safe.substring(0, Math.min(safe.length(), 100));
        String ext = part.ext.matches("[a-zA-Z0-9]{1,8}") ? part.ext : "audio";
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase(Locale.ROOT));
        Uri dest = DocumentsContract.createDocument(b.lib.context.getContentResolver(), parent,
            mime == null ? "audio/" + ext : mime,
            String.format(Locale.ROOT, "%s - %02d.%s", safe, part.number, ext));
        if (dest == null)
            throw new IOException("Choose a writable audiobook folder.");
        b.db.execSQL("INSERT INTO book_files(id,book,uri,ready) VALUES(?,?,?,0)",
            new Object[] {part.id, book.id(), dest.toString()});
        return dest;
    }
    private static long size(ContentResolver resolver, Uri uri) {
        try (android.os.ParcelFileDescriptor fd = resolver.openFileDescriptor(uri, "r")) {
            return fd == null ? -1 : fd.getStatSize();
        } catch (IOException e) {
            return -1;
        }
    }
    private static void fetchPart(
        BookLibrary b, BookLibrary.Book book, Track part, String tree, String generation) throws Exception {
        ContentResolver resolver = b.lib.context.getContentResolver();
        Uri dest;
        String validator;
        long offset;
        synchronized (BookJobs.class) {
            guard(b, book.id(), generation);
            String partial = b.lib.value("SELECT uri FROM book_files WHERE id=? AND ready=0", part.id);
            validator = b.lib.value("SELECT validator FROM book_files WHERE id=?", part.id);
            Uri prior = partial.isEmpty() ? null : Uri.parse(partial);
            offset = prior != null && !validator.isEmpty()
                    && tree.equals(DocumentsContract
                            .buildTreeDocumentUri(
                                prior.getAuthority(), DocumentsContract.getTreeDocumentId(prior))
                            .toString())
                ? size(resolver, prior)
                : 0;
            if (offset > 0 && (part.bytes == 0 || offset < part.bytes))
                dest = prior;
            else {
                deleteFile(b, part.id);
                dest = destination(b, book, part, tree);
                offset = 0;
            }
        }
        HttpURLConnection c = b.api.file(
            part.id, true, offset > 0 ? "bytes=" + offset + "-" : null, offset > 0 ? validator : null);
        try {
            if (c.getResponseCode() == 416) {
                c.disconnect();
                c = b.api.file(part.id, true, null);
            }
            boolean append = c.getResponseCode() == 206 && offset > 0;
            if (append
                && !String.valueOf(c.getHeaderField("Content-Range")).startsWith("bytes " + offset + "-"))
                throw new IOException("Unexpected download range.");
            String next = c.getHeaderField("ETag");
            if (next == null || next.startsWith("W/"))
                next = c.getHeaderField("Last-Modified");
            long bytesBefore = append ? offset : 0, count = 0;
            guard(b, book.id(), generation);
            try (InputStream in = c.getInputStream();
                OutputStream out = resolver.openOutputStream(dest, append ? "wa" : "wt")) {
                if (out == null)
                    throw new IOException("Choose a writable audiobook folder.");
                b.db.execSQL("UPDATE book_files SET validator=? WHERE id=? AND uri=?",
                    new Object[] {next == null ? "" : next, part.id, dest.toString()});
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) {
                    b.api.active();
                    if (count / 1048576 != (count + n) / 1048576)
                        guard(b, book.id(), generation);
                    out.write(buf, 0, n);
                    count += n;
                }
            }
            long total = bytesBefore + count, stored = size(resolver, dest);
            if (total == 0 || c.getContentLengthLong() >= 0 && count != c.getContentLengthLong()
                || part.bytes > 0 && total != part.bytes || stored >= 0 && stored != total)
                throw new EOFException();
            synchronized (BookJobs.class) {
                guard(b, book.id(), generation);
                b.db.execSQL("UPDATE book_files SET ready=1,validator='' WHERE id=? AND uri=?",
                    new Object[] {part.id, dest.toString()});
            }
        } finally {
            c.disconnect();
        }
    }
    private static void deleteFile(BookLibrary b, String part) throws IOException {
        String path = b.lib.value("SELECT uri FROM book_files WHERE id=?", part);
        if (path.isEmpty())
            return;
        try {
            if (!DocumentsContract.deleteDocument(b.lib.context.getContentResolver(), Uri.parse(path)))
                throw new IOException("Could not remove the local file.");
        } catch (FileNotFoundException alreadyRemoved) {
        }
        b.db.delete("book_files", "id=? AND uri=?", new String[] {part, path});
    }
    static synchronized void remove(BookLibrary b, String book) throws IOException {
        b.db.delete("book_jobs", "id=?", new String[] {book});
        try (Cursor c = b.db.rawQuery("SELECT id FROM book_files WHERE book=?", new String[] {book})) {
            List<String> ids = new ArrayList<>();
            while (c.moveToNext()) ids.add(c.getString(0));
            for (String id : ids) deleteFile(b, id);
        } finally {
            b.lib.changed();
        }
    }
}
