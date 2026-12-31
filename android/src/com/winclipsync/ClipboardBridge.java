package com.winclipsync;

import android.content.AttributionSource;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Looper;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.os.Process;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

public final class ClipboardBridge {
    static final String REMOTE = "com.winclipsync.remote";

    private static boolean isRemote(ClipDescription description) {
        PersistableBundle extras = description == null ? null : description.getExtras();
        return extras != null && extras.getBoolean(REMOTE, false);
    }

    private static final class Copy {
        final ClipData clip;
        final long version;
        Copy(ClipData clip, long version) { this.clip = clip; this.version = version; }
    }

    public static void main(String[] arguments) throws Exception {
        if (Process.myUid() != 2000 || arguments.length != 1) throw new SecurityException("ADB shell required");
        int expectedUid = Integer.parseInt(arguments[0]);
        if (expectedUid < 10000) throw new SecurityException("Invalid app identity");
        Looper.prepareMainLooper();
        Class<?> threadClass = Class.forName("android.app.ActivityThread");
        Object thread = threadClass.getMethod("systemMain").invoke(null);
        Context base = (Context) threadClass.getMethod("getSystemContext").invoke(thread);
        Context shell = base.createPackageContext("com.android.shell", Context.CONTEXT_IGNORE_SECURITY);
        Context context = new ContextWrapper(shell) {
            @Override public String getPackageName() { return "com.android.shell"; }
            @Override public String getOpPackageName() { return "com.android.shell"; }
            @Override public Context getApplicationContext() { return this; }
            @Override public AttributionSource getAttributionSource() {
                return new AttributionSource.Builder(2000).setPackageName("com.android.shell").build();
            }
        };
        ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        Field field = ClipboardManager.class.getDeclaredField("mContext");
        field.setAccessible(true);
        field.set(clipboard, context);
        if (shell.getPackageManager().getApplicationInfo("com.winclipsync", 0).uid != expectedUid) throw new SecurityException("Wrong app identity");
        Object activityManager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        Class<?> managerType = Class.forName("android.app.IActivityManager");
        Object holder = managerType.getMethod("getContentProviderExternal", String.class, int.class, IBinder.class, String.class)
                .invoke(activityManager, "com.winclipsync.bridge", 0, new Binder(), "WinClipSync clipboard bridge");
        if (holder == null) throw new IllegalStateException("WinClipSync provider missing");
        Object provider = holder.getClass().getField("provider").get(holder);
        ((IInterface) provider).asBinder().linkToDeath(() -> System.exit(0), 0);
        Method open = Class.forName("android.content.IContentProvider").getMethod("openFile", AttributionSource.class, Uri.class, String.class,
                Class.forName("android.os.ICancellationSignal"));
        ParcelFileDescriptor pipe = (ParcelFileDescriptor) open.invoke(provider, context.getAttributionSource(), Uri.parse("content://com.winclipsync.bridge/events"), "w", null);
        DataOutputStream output = new DataOutputStream(new ParcelFileDescriptor.AutoCloseOutputStream(pipe));
        ArrayBlockingQueue<Copy> changes = new ArrayBlockingQueue<>(1);
        AtomicLong lastTimestamp = new AtomicLong(-1);
        Method changed = Class.forName("android.content.IContentProvider").getMethod("call", AttributionSource.class, String.class, String.class, String.class, android.os.Bundle.class);
        clipboard.addPrimaryClipChangedListener(() -> {
            try {
                android.os.Bundle state = (android.os.Bundle) changed.invoke(provider, context.getAttributionSource(), "com.winclipsync.bridge", "status", null, null);
                if (!state.getBoolean("enabled")) { changes.clear(); return; }
                // Check metadata first so Android needn't report a read of a received clip.
                if (isRemote(clipboard.getPrimaryClipDescription())) return;
                ClipData clip = clipboard.getPrimaryClip();
                if (clip != null && isRemote(clip.getDescription())) return;
                PersistableBundle flags = clip == null ? null : clip.getDescription().getExtras();
                long timestamp = clip == null ? -1 : clip.getDescription().getTimestamp();
                if (clip != null && timestamp == lastTimestamp.get()) return;
                lastTimestamp.set(timestamp);
                changes.clear();
                Uri copiedUri = clip != null && clip.getItemCount() > 0 ? clip.getItemAt(0).getUri() : null;
                String retained = copiedUri != null && "com.winclipsync.images".equals(copiedUri.getAuthority()) ? copiedUri.getLastPathSegment() : null;
                Bundle event = (Bundle) changed.invoke(provider, context.getAttributionSource(), "com.winclipsync.bridge", "changed", retained, null);
                long version = event.getLong("version", -1);
                if (version < 0) return;
                if (clip != null && clip.getItemCount() > 0) {
                    if (flags != null && flags.getBoolean("android.content.extra.IS_SENSITIVE", false)) return;
                    String origin = source(clipboard);
                    if (Privacy.blockedSource(origin)) return;
                    CharSequence text = clip.getItemAt(0).getText();
                    if (text != null && Privacy.blockedText(text.toString())) return;
                    changes.offer(new Copy(clip, version));
                }
            } catch (Exception failure) { System.err.println("Clipboard read denied"); }
        });
        new Thread(() -> {
            try {
                while (true) {
                    Copy copy = changes.take();
                    ClipData clip = copy.clip;
                    android.os.Bundle state = (android.os.Bundle) changed.invoke(provider, context.getAttributionSource(), "com.winclipsync.bridge", "status", null, null);
                    if (!state.getBoolean("enabled")) continue;
                    PersistableBundle extras = clip.getDescription().getExtras();
                    if (extras != null && extras.getBoolean("android.content.extra.IS_SENSITIVE", false)) continue;
                    ClipData.Item copied = clip.getItemAt(0);
                    Wire.Item item = null;
                    long age = System.currentTimeMillis() - clip.getDescription().getTimestamp();
                    if (age < 0 || age >= Wire.MAX_AGE_MS) continue;
                    long created = SystemClock.elapsedRealtime() - age;
                    if (copied.getUri() != null && "content".equals(copied.getUri().getScheme()) && clip.getDescription().hasMimeType("image/*")) {
                        try {
                            String type = "";
                            for (int index = 0; index < clip.getDescription().getMimeTypeCount(); index++) {
                                String candidate = clip.getDescription().getMimeType(index);
                                if (candidate.startsWith("image/")) { type = candidate; break; }
                            }
                            if (!type.isEmpty()) {
                                byte[] bytes = copiedImage(activityManager, context, copied.getUri());
                                BitmapFactory.Options bounds = new BitmapFactory.Options(); bounds.inJustDecodeBounds = true;
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
                                if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > 16384 || bounds.outHeight > 16384 || (long) bounds.outWidth * bounds.outHeight > 32000000) throw new IllegalArgumentException("Image too large or unsupported");
                                int kind = "image/png".equals(bounds.outMimeType) ? 2 : "image/jpeg".equals(bounds.outMimeType) ? 3 : 0;
                                if (kind == 0) { bytes = png(bytes); kind = 2; }
                                item = new Wire.Item(kind, bytes, created);
                            }
                        } catch (Exception failure) {
                            Throwable reason = failure instanceof java.lang.reflect.InvocationTargetException && failure.getCause() != null ? failure.getCause() : failure;
                            System.err.println("Copied image is not readable: " + reason.getClass().getSimpleName());
                        }
                    } else if (copied.getText() != null) {
                        byte[] bytes = copied.getText().toString().getBytes(StandardCharsets.UTF_8);
                        if (bytes.length > 0 && bytes.length <= Wire.MAX_TEXT) item = new Wire.Item(1, bytes, created);
                    }
                    long now = SystemClock.elapsedRealtime();
                    if (item != null && clip.getDescription().getTimestamp() == lastTimestamp.get() && !Wire.expired(item, now)) {
                        output.writeLong(copy.version);
                        Wire.write(output, item, now);
                    }
                }
            } catch (Exception failure) { System.exit(1); }
        }, "winclipsync-clipboard").start();
        Looper.loop();
    }

    static byte[] readImage(InputStream source) throws Exception {
        if (source == null) throw new IllegalArgumentException("Missing image");
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[32768];
        int count;
        while ((count = source.read(chunk)) != -1) {
            if (buffer.size() + count > Wire.MAX_IMAGE) throw new IllegalArgumentException("Image too large");
            buffer.write(chunk, 0, count);
        }
        return buffer.toByteArray();
    }

    private static byte[] copiedImage(Object activityManager, Context context, Uri uri) throws Exception {
        Binder token = new Binder();
        Class<?> manager = Class.forName("android.app.IActivityManager");
        Object holder = manager.getMethod("getContentProviderExternal", String.class, int.class, IBinder.class, String.class)
                .invoke(activityManager, uri.getAuthority(), 0, token, "WinClipSync copied clipboard image");
        if (holder == null) throw new IllegalStateException("Image provider unavailable");
        try {
            Object provider = holder.getClass().getField("provider").get(holder);
            Method open = Class.forName("android.content.IContentProvider").getMethod("openAssetFile", AttributionSource.class, Uri.class, String.class, Class.forName("android.os.ICancellationSignal"));
            try (AssetFileDescriptor descriptor = (AssetFileDescriptor) open.invoke(provider, context.getAttributionSource(), uri, "r", null);
                 InputStream source = descriptor.createInputStream()) { return readImage(source); }
        } finally {
            try { manager.getMethod("removeContentProviderExternalAsUser", String.class, IBinder.class, int.class).invoke(activityManager, uri.getAuthority(), token, 0); }
            catch (ReflectiveOperationException ignored) { }
        }
    }

    private static byte[] png(byte[] bytes) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options(); bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > 16384 || bounds.outHeight > 16384 || (long) bounds.outWidth * bounds.outHeight > 32000000) throw new IllegalArgumentException("Image too large");
        Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (bitmap == null) throw new IllegalArgumentException("Unsupported image");
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output) || output.size() > Wire.MAX_IMAGE) throw new IllegalArgumentException("Image too large");
            return output.toByteArray();
        } finally { bitmap.recycle(); }
    }

    private static String source(ClipboardManager clipboard) {
        try {
            Field service = ClipboardManager.class.getDeclaredField("mService");
            service.setAccessible(true);
            Object manager = service.get(clipboard);
            for (Method method : Class.forName("android.content.IClipboard").getMethods()) {
                if (!"getPrimaryClipSource".equals(method.getName())) continue;
                Class<?>[] types = method.getParameterTypes();
                Object[] arguments = new Object[types.length];
                for (int index = 0; index < types.length; index++) arguments[index] = types[index] == int.class ? 0 : index == 0 ? "com.android.shell" : null;
                return (String) method.invoke(manager, arguments);
            }
        } catch (Exception unavailable) { }
        return null;
    }
}
