package com.uniecosystem;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.Handler;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.util.Base64;
import java.io.FileNotFoundException;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import org.json.JSONObject;

public final class BridgeProvider extends ContentProvider {
    private boolean setupBusy;
    private volatile String setupRequest;
    private volatile int setupResult = -1;
    @Override public boolean onCreate() { return true; }
    @Override public Bundle call(String method, String argument, Bundle extras) {
        if (Binder.getCallingUid() != 2000 || extras != null && !extras.isEmpty()) throw new SecurityException("ADB shell only");
        SyncService service = SyncService.active;
        if ("setupResult".equals(method) && argument != null && argument.matches("[a-f0-9]{32}")) {
            Bundle result = new Bundle();
            result.putString("request", argument);
            result.putInt("result", argument.equals(setupRequest) ? setupResult : -1);
            return result;
        }
        if ("peerIdentity".equals(method) && argument == null) {
            if (Settings.setupWindow() == 0) throw new SecurityException("Allow USB setup first");
            try {
                JSONObject pc = Settings.load(getContext());
                if (pc == null) throw new IllegalStateException("Pair this PC first");
                JSONObject identity = new JSONObject().put("id", PeerIdentity.id()).put("pin", PeerIdentity.pin())
                        .put("hosts", PeerIdentity.localHosts(getContext())).put("pcId", pc.getString("id")).put("pcPin", pc.getString("pin"));
                Bundle result = new Bundle();
                result.putString("identity", Base64.encodeToString(identity.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
                return result;
            } catch (Exception failure) { throw new IllegalStateException("Android identity unavailable"); }
        }
        if ("status".equals(method) && argument == null) {
            Bundle result = new Bundle();
            result.putBoolean("active", service != null);
            result.putBoolean("enabled", service != null && service.clipboardEnabled());
            result.putBoolean("helper", service != null && service.clipboardHelperConnected());
            result.putString("status", service == null ? "Stopped" : service.statusText());
            return result;
        }
        if (!"changed".equals(method) || argument != null && !argument.matches("[a-f0-9]{32}\\.(png|jpg)")) throw new SecurityException("Invalid clipboard request");
        if (service == null) throw new IllegalStateException("Enable background sync first");
        Bundle result = new Bundle();
        result.putLong("version", service.localCopy(argument));
        return result;
    }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (Binder.getCallingUid() != 2000 || !"w".equals(mode)) throw new SecurityException("ADB shell only");
        if ("/pc-setup".equals(uri.getPath()) || "/peer-setup".equals(uri.getPath())) return openSetup("/peer-setup".equals(uri.getPath()));
        if (!"/events".equals(uri.getPath())) throw new SecurityException("Invalid clipboard request");
        SyncService service = SyncService.active;
        if (service == null) throw new FileNotFoundException("Enable background sync first");
        try {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
            service.acceptBridge(pipe[0]);
            return pipe[1];
        } catch (Exception failure) { throw new FileNotFoundException("Clipboard bridge unavailable"); }
    }
    private synchronized ParcelFileDescriptor openSetup(boolean peer) throws FileNotFoundException {
        long window = Settings.setupWindow();
        if (window == 0 || setupBusy) throw new FileNotFoundException("USB setup is unavailable; allow setup again");
        setupBusy = true;
        setupRequest = null;
        setupResult = -1;
        ParcelFileDescriptor[] pipe = null;
        try {
            pipe = ParcelFileDescriptor.createReliablePipe();
            ParcelFileDescriptor input = pipe[0];
            new Thread(() -> readSetup(input, peer, window), "uni-usb-setup").start();
            return pipe[1];
        } catch (Exception failure) {
            setupBusy = false;
            if (pipe != null) for (ParcelFileDescriptor end : pipe) try { end.close(); } catch (Exception ignored) { }
            throw new FileNotFoundException("USB setup pipe unavailable");
        }
    }
    private void readSetup(ParcelFileDescriptor pipe, boolean peer, long window) {
        try (java.io.InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(pipe)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            StructPollfd descriptor = new StructPollfd();
            descriptor.fd = pipe.getFileDescriptor();
            descriptor.events = (short) OsConstants.POLLIN;
            long until = SystemClock.elapsedRealtime() + 10000;
            int count;
            while (true) {
                long remaining = until - SystemClock.elapsedRealtime();
                if (remaining <= 0 || Os.poll(new StructPollfd[] { descriptor }, (int) remaining) == 0) throw new IllegalStateException("USB setup timed out");
                count = input.read(buffer);
                if (count == -1) break;
                if (bytes.size() + count > 4096) throw new IllegalArgumentException("USB setup too large");
                bytes.write(buffer, 0, count);
            }
            String body = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
            JSONObject envelope = new JSONObject(body);
            String request = envelope.getString("request");
            if (!request.matches("[a-f0-9]{32}")) throw new IllegalArgumentException("Invalid setup request");
            setupResult = -1;
            setupRequest = request;
            Settings.commitSetup(getContext(), envelope, peer, window);
            new Handler(getContext().getMainLooper()).post(() -> {
                SyncService service = SyncService.active;
                if (peer) { if (service != null) service.reloadPeer(); }
                else {
                    if (service != null) service.setPaused(true);
                    getContext().stopService(new android.content.Intent(getContext(), SyncService.class));
                }
            });
            setupResult = 1;
        } catch (Exception failure) { setupResult = 0; }
        finally {
            synchronized (this) { setupBusy = false; }
        }
    }
    @Override public String getType(Uri uri) { return null; }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] arguments, String order) { throw new SecurityException(); }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new SecurityException(); }
    @Override public int delete(Uri uri, String selection, String[] arguments) { throw new SecurityException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] arguments) { throw new SecurityException(); }
}
