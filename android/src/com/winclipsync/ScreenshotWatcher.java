package com.winclipsync;

import android.app.KeyguardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.FileObserver;
import android.os.Environment;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.Closeable;
import java.io.IOException;
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

final class ScreenshotWatcher implements Closeable {
    interface Listener {
        void watching();
        long captured(long createdElapsed);
        boolean current(long token);
        void ready(long token, Wire.Item image);
        void failure(String message);
    }

    private static final String AUTHORITY = "com.android.externalstorage.documents";
    private static final int MAX_ENTRIES = 8192;
    private static final long WAIT_MS = 5000;
    private static final String[] COLUMNS = { Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE, Document.COLUMN_FLAGS };

    private final ContentResolver resolver;
    private final KeyguardManager keyguard;
    private final Uri tree;
    private final String prefix;
    private final FileObserver observer;
    private final Listener listener;
    private final ScheduledExecutorService deadlines;
    private final long startedWall = System.currentTimeMillis() - 1000;
    private final Set<String> seen = new HashSet<>();
    private final HandlerThread thread = new HandlerThread("winclipsync-screenshots");
    private final Handler worker;
    private final Runnable refresh = this::scan;
    private volatile boolean closed;
    private volatile CancellationSignal operation;
    private volatile ParcelFileDescriptor reading;
    private volatile Capture pending;

    private static final class Capture {
        final String id;
        final int kind;
        final long created;
        final long token;
        volatile long availableAt;

        Capture(String id, int kind, long created, long token) {
            this.id = id;
            this.kind = kind;
            this.created = created;
            this.token = token;
        }
    }

    static boolean validTree(Uri tree) {
        if (tree == null || !"content".equals(tree.getScheme()) || !AUTHORITY.equals(tree.getAuthority())) return false;
        try {
            String id = DocumentsContract.getTreeDocumentId(tree);
            if (!id.startsWith("primary:") || id.length() > 1024
                    || !DocumentsContract.buildTreeDocumentUri(AUTHORITY, id).equals(tree)) return false;
            String[] segments = id.substring("primary:".length()).split("/", -1);
            for (String part : segments) if (!validSegment(part)) return false;
            return "Screenshots".equalsIgnoreCase(segments[segments.length - 1]);
        } catch (IllegalArgumentException invalid) { return false; }
    }

    private static boolean validSegment(String part) {
        return !part.isEmpty() && !part.equals(".") && !part.equals("..") && part.indexOf('\\') < 0
                && part.indexOf(':') < 0 && part.indexOf('\0') < 0;
    }

    ScreenshotWatcher(Context context, Uri tree, Listener listener, ScheduledExecutorService deadlines) {
        if (!validTree(tree) || context.getPackageManager().resolveContentProvider(AUTHORITY, PackageManager.MATCH_SYSTEM_ONLY) == null)
            throw new IllegalArgumentException("Local Screenshots folder required");
        this.tree = tree;
        String id = DocumentsContract.getTreeDocumentId(tree);
        prefix = id + "/";
        resolver = context.getContentResolver();
        keyguard = context.getSystemService(KeyguardManager.class);
        this.listener = listener;
        this.deadlines = deadlines;
        File root = Environment.getExternalStorageDirectory();
        File folder = new File(root, id.substring("primary:".length()));
        try {
            if (!folder.getCanonicalFile().equals(new File(root.getCanonicalFile(), id.substring("primary:".length())))
                    || !folder.isDirectory() || !folder.canRead()) throw new IOException("Folder watch unavailable");
        } catch (IOException unavailable) { throw new IllegalArgumentException("Folder watch unavailable", unavailable); }
        thread.start();
        worker = new Handler(thread.getLooper());
        observer = new FileObserver(folder, FileObserver.CREATE | FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO) {
            @Override public void onEvent(int event, String name) { changed(event, name); }
        };
        try { observer.startWatching(); }
        catch (RuntimeException failure) { thread.quitSafely(); throw failure; }
        listener.watching();
    }

    private void changed(int event, String name) {
        if (closed || name == null || !validSegment(name) || name.indexOf('/') >= 0 || name.length() > 1024) return;
        // MediaStore creates a hidden pending file before renaming the completed screenshot.
        String image = name.replaceFirst("^\\.pending-[0-9]+-", "");
        String lower = image.toLowerCase(Locale.ROOT);
        int kind = lower.endsWith(".png") ? 2 : lower.endsWith(".jpg") || lower.endsWith(".jpeg") ? 3 : 0;
        if (!lower.startsWith("screenshot") || kind == 0 || !validSegment(image)) return;
        if ((event & (FileObserver.CREATE | FileObserver.MOVED_TO)) != 0 && seen.add(image)) {
            if (seen.size() > MAX_ENTRIES) { listener.failure("Too many screenshots; pause and resume WinClipSync"); close(); return; }
            long created = SystemClock.elapsedRealtime();
            long token = unlocked() ? listener.captured(created) : -1;
            pending = token < 0 ? null : new Capture(prefix + image, kind, created, token);
        }
        Capture capture = pending;
        if (capture == null || !capture.id.equals(prefix + image) || !name.equals(image)
                || (event & (FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO)) == 0 || !current(capture)) return;
        // Only the owner may read a pending screenshot, and OxygenOS publishes it about five seconds after capture.
        capture.availableAt = SystemClock.elapsedRealtime();
        worker.removeCallbacks(refresh);
        worker.post(refresh);
    }

    private void scan() {
        if (closed) return;
        Capture capture = pending;
        if (capture == null || !current(capture)) return;
        try (Cursor file = query(capture)) {
            if (file == null || file.getCount() != 1 || !file.moveToFirst()
                    || !capture.id.equals(file.getString(0))) throw new IOException("Screenshot unavailable");
            String name = capture.id.substring(prefix.length()).toLowerCase(Locale.ROOT);
            if (kind(name, file.getString(1)) != capture.kind) { if (pending == capture) pending = null; return; }
            long modified = file.getLong(2), size = file.getLong(3);
            if (modified != 0 && modified < startedWall) { if (pending == capture) pending = null; return; }
            boolean partial = (file.getInt(4) & Document.FLAG_PARTIAL) != 0;
            if (size > Wire.MAX_IMAGE) {
                if (pending == capture) pending = null;
                listener.failure("Screenshot is too large to sync");
                return;
            }
            if (!partial && size > 0 && timeLeft(capture) > 0) {
                byte[] bytes = read(capture, (int) size);
                if (bytes != null && completeImage(bytes, capture.kind)) {
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
                    String mime = capture.kind == 2 ? "image/png" : "image/jpeg";
                    if (!mime.equals(bounds.outMimeType) || bounds.outWidth <= 0 || bounds.outHeight <= 0
                            || bounds.outWidth > 16384 || bounds.outHeight > 16384
                            || (long) bounds.outWidth * bounds.outHeight > 32000000) {
                        if (current(capture)) listener.failure("Screenshot image is unsupported");
                    } else if (current(capture) && timeLeft(capture) > 0) {
                        listener.ready(capture.token, new Wire.Item(capture.kind, bytes, capture.created));
                    }
                    if (pending == capture) pending = null;
                    return;
                }
            }
            if (!current(capture)) { if (pending == capture) pending = null; return; }
            long remaining = timeLeft(capture);
            if (remaining > 0) {
                if (!worker.hasCallbacks(refresh)) worker.postDelayed(refresh, Math.min(350, remaining));
            } else {
                if (pending == capture) pending = null;
                listener.failure("Screenshot did not finish saving in time");
            }
        } catch (Exception failure) {
            if (!closed) listener.failure("Screenshot folder unavailable. Turn screenshot sync off and on to select it again.");
            close();
        }
    }

    private Cursor query(Capture capture) {
        CancellationSignal signal = new CancellationSignal();
        operation = signal;
        ScheduledFuture<?> timeout = deadlines.schedule(signal::cancel, WAIT_MS, TimeUnit.MILLISECONDS);
        try { return closed ? null : resolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, capture.id), COLUMNS, null, null, null, signal); }
        finally { timeout.cancel(false); operation = null; }
    }

    private byte[] read(Capture capture, int size) throws Exception {
        CancellationSignal signal = new CancellationSignal();
        operation = signal;
        ScheduledFuture<?> timeout = deadlines.schedule(() -> {
            ParcelFileDescriptor file = reading;
            if (operation == signal) { closeQuietly(file); signal.cancel(); }
        },
                Math.max(0, timeLeft(capture)), TimeUnit.MILLISECONDS);
        try {
            if (!current(capture)) return null;
            Uri image = DocumentsContract.buildDocumentUriUsingTree(tree, capture.id);
            try (ParcelFileDescriptor file = resolver.openFileDescriptor(image, "r", signal)) {
                reading = file;
                if (file == null || file.getStatSize() != size || !current(capture) || signal.isCanceled()) return null;
                try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(file)) {
                    byte[] bytes = new byte[size];
                    int offset = 0;
                    while (offset < size && !closed && !signal.isCanceled() && timeLeft(capture) > 0) {
                        int count = input.read(bytes, offset, Math.min(65536, size - offset));
                        if (count <= 0) return null;
                        offset += count;
                    }
                    return offset == size && file.getStatSize() == size ? bytes : null;
                }
            }
        } catch (IOException | android.os.OperationCanceledException incomplete) {
            return null;
        } finally { timeout.cancel(false); reading = null; operation = null; }
    }

    private boolean unlocked() { return !closed && !keyguard.isDeviceLocked(); }
    private boolean current(Capture capture) { return unlocked() && pending == capture && listener.current(capture.token); }
    private static long timeLeft(Capture capture) {
        // Copy ordering still runs from creation; the read deadline starts when Android publishes the file.
        return Math.min(capture.availableAt + WAIT_MS, capture.created + Wire.MAX_AGE_MS) - SystemClock.elapsedRealtime();
    }

    private static int kind(String name, String mime) {
        if (name.endsWith(".png") && "image/png".equals(mime)) return 2;
        return (name.endsWith(".jpg") || name.endsWith(".jpeg")) && "image/jpeg".equals(mime) ? 3 : 0;
    }

    static boolean completeImage(byte[] bytes, int kind) {
        int end = bytes.length;
        if (kind == 3) return end >= 4 && bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8
                && bytes[end - 2] == (byte) 0xff && bytes[end - 1] == (byte) 0xd9;
        if (kind != 2 || end < 20) return false;
        ByteBuffer data = ByteBuffer.wrap(bytes);
        return data.getLong(0) == 0x89504e470d0a1a0aL && data.getInt(end - 12) == 0
                && data.getLong(end - 8) == 0x49454e44ae426082L;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        observer.stopWatching();
        CancellationSignal signal = operation;
        ParcelFileDescriptor file = reading;
        if (signal != null || file != null) {
            try { deadlines.execute(() -> { closeQuietly(file); if (signal != null) signal.cancel(); }); }
            catch (RejectedExecutionException stopped) { }
        }
        worker.removeCallbacksAndMessages(null);
        pending = null;
        thread.quitSafely();
    }

    private static void closeQuietly(Closeable resource) {
        if (resource != null) try { resource.close(); } catch (IOException | RuntimeException ignored) { }
    }
}
