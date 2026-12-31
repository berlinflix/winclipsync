package com.winclipsync;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.KeyguardManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.PersistableBundle;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.LinkedHashSet;
import java.util.UUID;
import org.json.JSONObject;

public final class SyncService extends Service {
    static volatile SyncService active;
    private final ScheduledExecutorService sender = Executors.newSingleThreadScheduledExecutor();
    private final ScheduledExecutorService connector = cancellableScheduler();
    private final ScheduledExecutorService deadlines = cancellableScheduler();
    private volatile boolean running;
    private volatile boolean paused;
    private volatile boolean helperConnected;
    private volatile long localCopyVersion;
    private volatile long localCopyAt;
    private volatile SecureChannel bluetooth;
    private volatile SecureChannel wifi;
    private volatile AndroidPeers peers;
    private volatile Socket wifiSocket;
    private volatile String hosts;
    private ScheduledFuture<?> reconnect;
    private int connectAttempt;
    private final LinkedHashSet<UUID> received = new LinkedHashSet<>();
    private volatile BluetoothSocket bluetoothSocket;
    private BluetoothServerSocket bluetoothServer;
    private volatile ParcelFileDescriptor bridge;
    private JSONObject config;
    private Wire.Item pending;
    private boolean scheduled;
    private int retry;
    private String lastStatus = "Ready";
    private ConnectivityManager.NetworkCallback networkCallback;
    private ConnectivityManager.NetworkCallback wifiNetworkCallback;
    private volatile Network wifiNetwork;
    private ScreenshotWatcher screenshots;
    private long screenshotRun;
    private long screenshotVersion = -1;

    private static ScheduledExecutorService cancellableScheduler() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1);
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }
    private final BroadcastReceiver deviceState = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                stopScreenshots();
                cancelReconnect();
                AndroidPeers current = peers;
                if (current != null) current.screenOff();
                return;
            }
            if (Intent.ACTION_USER_PRESENT.equals(action) || Intent.ACTION_SCREEN_ON.equals(action)) {
                startScreenshots();
                scheduleConnection(0);
                notifyPeers();
                return;
            }
            if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_ON) startBluetooth();
            notifyPeers();
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel("sync", "Background sync", NotificationManager.IMPORTANCE_LOW));
        startForeground(1, notification());
        try {
            config = Settings.load(this);
            if (config == null || !Settings.prefs(this).getBoolean("enabled", false)) { stopSelf(); return; }
            running = true;
            hosts = config.getString("hosts");
            active = this;
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    networkChanged();
                }
                @Override public void onLost(Network network) {
                    networkChanged();
                }
            };
            ConnectivityManager connectivity = getSystemService(ConnectivityManager.class);
            connectivity.registerDefaultNetworkCallback(networkCallback);
            wifiNetworkCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
                    Socket socket = wifiSocket;
                    if (network.equals(wifiNetwork) && socket != null && socket.isConnected()
                            && properties.getLinkAddresses().stream().noneMatch(address -> address.getAddress().equals(socket.getLocalAddress()))) close(socket);
                    networkChanged();
                }
                @Override public void onLost(Network network) {
                    if (network.equals(wifiNetwork)) close(wifiSocket);
                    networkChanged();
                }
            };
            connectivity.registerNetworkCallback(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiNetworkCallback);
            IntentFilter events = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
            events.addAction(Intent.ACTION_SCREEN_ON);
            events.addAction(Intent.ACTION_SCREEN_OFF);
            events.addAction(Intent.ACTION_USER_PRESENT);
            registerReceiver(deviceState, events, Context.RECEIVER_EXPORTED);
            startBluetooth();
            scheduleConnection(0);
            status("Ready");
            reloadPeer();
            startScreenshots();
        } catch (Exception failure) {
            status("Could not start; reopen WinClipSync and check permissions");
            stopSelf();
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) setPaused("pause".equals(intent.getAction()));
        if (running) startForeground(1, notification());
        return START_STICKY;
    }

    boolean clipboardEnabled() { return running && !paused; }
    boolean clipboardHelperConnected() { return helperConnected; }
    synchronized String statusText() { return paused ? "Paused" : lastStatus; }

    private void networkChanged() {
        new Handler(getMainLooper()).post(() -> {
            if (!running) return;
            scheduleConnection(0); wakeSender(); notifyPeers();
        });
    }

    private void notifyPeers() {
        AndroidPeers current = peers;
        if (current != null) current.networkChanged();
    }

    void reloadPeer() {
        if (!running) return;
        AndroidPeers previous;
        synchronized (this) { previous = peers; peers = null; }
        close(previous);
        AndroidPeers next = null;
        try {
            JSONObject pc = Settings.load(this);
            if (pc != null) updateHosts(pc.getString("hosts"));
            JSONObject peer = Settings.loadPeer(this);
            if (peer == null) return;
            next = new AndroidPeers(this, PeerIdentity.id(), peer, deadlines, this::receive, () -> localCopyVersion, this::status);
            synchronized (this) {
                if (!running) { close(next); return; }
                next.setPaused(paused);
                peers = next;
                next.start();
            }
        } catch (Exception failure) {
            synchronized (this) { if (peers == next) peers = null; }
            close(next);
            status("Android peer setup needs attention");
        }
    }

    synchronized void setPaused(boolean value) {
        if (!running || paused == value) return;
        paused = value;
        Settings.prefs(this).edit().putBoolean("enabled", !value).apply();
        advanceClipboard(SystemClock.elapsedRealtime());
        AndroidPeers current = peers;
        if (current != null) current.setPaused(value);
        status(value ? "Paused" : "Ready");
        if (value) stopScreenshots();
        else { scheduleConnection(0); startScreenshots(); }
    }

    private boolean activeUnlocked() {
        return clipboardEnabled() && getSystemService(PowerManager.class).isInteractive()
                && !getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    synchronized void startScreenshots() {
        if (screenshots != null || !activeUnlocked()) return;
        Uri folder = Settings.screenshotFolder(this);
        if (folder == null) return;
        long run = ++screenshotRun;
        ScreenshotWatcher.Listener listener = new ScreenshotWatcher.Listener() {
            @Override public void watching() {
                synchronized (SyncService.this) {
                    if (run == screenshotRun && activeUnlocked()) status("Screenshot sync ready");
                }
            }
            @Override public long captured(long created) {
                synchronized (SyncService.this) {
                    if (run != screenshotRun || !activeUnlocked() || created < localCopyAt) return -1;
                    advanceClipboard(created);
                    return screenshotVersion = localCopyVersion;
                }
            }
            @Override public boolean current(long version) {
                synchronized (SyncService.this) {
                    return run == screenshotRun && version == localCopyVersion && activeUnlocked();
                }
            }
            @Override public void ready(long version, Wire.Item item) {
                synchronized (SyncService.this) {
                    if (current(version) && folder.equals(Settings.screenshotFolder(SyncService.this))) enqueue(version, item);
                }
            }
            @Override public void failure(String message) {
                synchronized (SyncService.this) {
                    if (run == screenshotRun && clipboardEnabled()) status(message);
                }
            }
        };
        try { screenshots = new ScreenshotWatcher(this, folder, listener, deadlines); }
        catch (IllegalArgumentException | SecurityException unavailable) { status("Screenshot folder unavailable"); }
    }

    synchronized void stopScreenshots() {
        screenshotRun++;
        close(screenshots);
        screenshots = null;
        if (screenshotVersion == localCopyVersion) advanceClipboard(SystemClock.elapsedRealtime());
        screenshotVersion = -1;
    }

    private Notification notification() {
        PendingIntent setup = PendingIntent.getActivity(this, 0, new Intent(this, SetupActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent pause = PendingIntent.getService(this, 1, new Intent(this, SyncService.class).setAction(paused ? "resume" : "pause"), PendingIntent.FLAG_IMMUTABLE);
        String detail = paused ? "Paused; clipboard sync is off" : helperConnected ? lastStatus : "Clipboard setup required; " + lastStatus;
        return new Notification.Builder(this, "sync").setSmallIcon(com.winclipsync.R.drawable.notification_icon)
                .setContentTitle("WinClipSync").setContentText(detail).setContentIntent(setup).setOngoing(true).setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setShowWhen(false).addAction(new Notification.Action.Builder(null, paused ? "Resume" : "Pause", pause).build()).build();
    }

    private synchronized void status(String text) {
        lastStatus = text;
        if (running) getSystemService(NotificationManager.class).notify(1, notification());
    }

    private synchronized void enqueue(long version, Wire.Item item) {
        if (!clipboardEnabled() || version != localCopyVersion || Wire.expired(item, SystemClock.elapsedRealtime())) return;
        if (item.kind == 1 && Privacy.blockedText(new String(item.bytes, java.nio.charset.StandardCharsets.UTF_8))) { status("Sensitive copy withheld"); return; }
        pending = item;
        retry = 0;
        AndroidPeers current = peers;
        if (current != null) current.send(item);
        wakeSender();
    }

    private synchronized void wakeSender() {
        if (!clipboardEnabled() || pending == null || scheduled) return;
        scheduled = true;
        sender.execute(this::flush);
    }

    private void flush() {
        Wire.Item item;
        synchronized (this) { item = pending; }
        boolean delivered = false;
        try {
            if (!clipboardEnabled() || item == null || Wire.expired(item, SystemClock.elapsedRealtime())) delivered = true;
            else {
                boolean applied;
                String route = "Wi-Fi";
                try { applied = send(wifi, item); }
                catch (Exception wifiFailure) { route = "Bluetooth"; applied = send(bluetooth, item); }
                delivered = true;
                status(applied ? "Sent to PC over " + route : "PC declined this copy over " + route);
            }
        } catch (Exception failure) { status("PC unreachable; latest item waits up to 2 minutes"); }
        synchronized (this) {
            if (!running) return;
            if (pending == item && delivered) pending = null;
            if (pending == null) scheduled = false;
            else {
                int delay = pending != item ? 0 : Math.min(30, 2 << Math.min(retry++, 4));
                sender.schedule(this::flush, delay, TimeUnit.SECONDS);
            }
        }
    }

    private synchronized void cancelReconnect() {
        if (reconnect != null) reconnect.cancel(false);
        reconnect = null;
    }

    private synchronized void scheduleConnection(int delay) {
        if (!activeUnlocked() || wifi != null && wifi.alive) return;
        if (reconnect != null && !reconnect.isDone()) {
            if (delay != 0) return;
            reconnect.cancel(false);
        }
        reconnect = connector.schedule(this::connectWifi, delay, TimeUnit.SECONDS);
    }

    private void connectWifi() {
        if (!activeUnlocked() || wifi != null && wifi.alive) return;
        synchronized (this) { reconnect = null; }
        try {
        String addresses = hosts;
        for (String host : addresses.split(",")) {
            if (!activeUnlocked()) return;
            if (!addresses.equals(hosts)) { scheduleConnection(0); return; }
            if (host.isEmpty()) continue;
            java.net.InetAddress destination = java.net.InetAddress.getByName(host);
            if (!PeerIdentity.onLink(this, destination)) continue;
            Socket socket = new Socket();
            wifiSocket = socket;
            try {
                Network network = PeerIdentity.wifi(this, destination);
                wifiNetwork = network;
                if (network != null) network.bindSocket(socket);
                socket.connect(new InetSocketAddress(destination, 42173), 1200);
                if (!PeerIdentity.localWifi(this, socket.getLocalAddress())) throw new java.io.IOException("Local Wi-Fi path unavailable");
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(15000);
                ScheduledFuture<?> deadline = deadlines.schedule(() -> close(socket), 15, TimeUnit.SECONDS);
                try {
                    SecureChannel channel = new SecureChannel(socket.getInputStream(), socket.getOutputStream(), socket, config);
                    socket.setSoTimeout(0);
                    wifi = channel;
                    connectAttempt = 0;
                    channel.listen((item, version) -> receiveFromPc(item, version, "Wi-Fi"), () -> localCopyVersion, this::updateHosts, this::control, deadlines, () -> {
                        if (wifi == channel) { wifi = null; scheduleConnection(2); }
                    });
                    status("Connected securely to PC");
                    wakeSender();
                    return;
                } finally { deadline.cancel(false); }
            } catch (Exception failure) {
                if (failure instanceof javax.net.ssl.SSLHandshakeException) status("Secure connection rejected; check pairing");
                close(socket);
            }
        }
        } catch (Exception failure) { status("Check device pairing"); }
        scheduleConnection(bluetooth != null && bluetooth.alive ? 300 : Math.min(300, 2 << Math.min(connectAttempt++, 8)));
    }

    private boolean send(SecureChannel channel, Wire.Item item) throws Exception {
        if (!clipboardEnabled() || channel == null || !channel.alive) throw new IllegalStateException("PC not connected");
        synchronized (this) { if (pending != item) throw new IllegalStateException("Copy replaced"); }
        ScheduledFuture<?> deadline = deadlines.schedule(() -> close(channel), 120, TimeUnit.SECONDS);
        try { return channel.send(item); }
        catch (Exception failure) { close(channel); throw failure; }
        finally { deadline.cancel(false); }
    }

    private synchronized void updateHosts(String value) {
        if (hosts.equals(value)) return;
        hosts = value;
        SecureChannel previous = wifi;
        wifi = null;
        close(previous);
        close(wifiSocket);
        connectAttempt = 0;
        scheduleConnection(0);
    }

    private void advanceClipboard(long changedAt) {
        localCopyVersion++;
        localCopyAt = changedAt;
        pending = null;
        AndroidPeers current = peers;
        if (current != null) current.clearPending();
    }

    synchronized long localCopy(String retained) {
        if (!clipboardEnabled()) return -1;
        advanceClipboard(SystemClock.elapsedRealtime());
        File[] previous = new File(getCacheDir(), "clipboard").listFiles();
        if (previous != null) for (File image : previous) if (!image.getName().equals(retained)) image.delete();
        return localCopyVersion;
    }

    private boolean receive(Wire.Item item, long expectedVersion) {
        synchronized (received) {
            if (!received.add(item.id)) return false;
            while (received.size() > 128) received.remove(received.iterator().next());
        }
        CompletableFuture<Boolean> applied = new CompletableFuture<>();
        new Handler(getMainLooper()).post(() -> {
            File staged = null;
            boolean published = false;
            try {
                if (!activeUnlocked() || applied.isCancelled() || localCopyVersion != expectedVersion || localCopyAt > item.created || Wire.expired(item, SystemClock.elapsedRealtime())) { applied.complete(false); return; }
                ClipData clip;
                if (item.kind == 1) {
                    String text = new String(item.bytes, java.nio.charset.StandardCharsets.UTF_8);
                    if (Privacy.blockedText(text)) { applied.complete(false); return; }
                    clip = ClipData.newPlainText("WinClipSync", text);
                } else {
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(item.bytes, 0, item.bytes.length, bounds);
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > 16384 || bounds.outHeight > 16384
                            || (long) bounds.outWidth * bounds.outHeight > 32000000 || !(item.kind == 2 ? "image/png" : "image/jpeg").equals(bounds.outMimeType)) throw new IllegalArgumentException("Invalid image");
                    File folder = new File(getCacheDir(), "clipboard");
                    if (!folder.isDirectory() && !folder.mkdirs()) throw new IllegalStateException("Image cache unavailable");
                    String name = item.id.toString().replace("-", "") + (item.kind == 2 ? ".png" : ".jpg");
                    File image = new File(folder, name);
                    if (!image.createNewFile()) throw new IllegalStateException("Image already exists");
                    staged = image;
                    try (FileOutputStream output = new FileOutputStream(image)) { output.write(item.bytes); }
                    clip = ClipData.newUri(getContentResolver(), "WinClipSync", Uri.parse("content://com.winclipsync.images/" + name));
                }
                PersistableBundle flags = new PersistableBundle();
                flags.putBoolean(ClipboardBridge.REMOTE, true);
                clip.getDescription().setExtras(flags);
                synchronized (SyncService.this) {
                    if (!activeUnlocked() || applied.isCancelled() || localCopyVersion != expectedVersion || localCopyAt > item.created || Wire.expired(item, SystemClock.elapsedRealtime())) { applied.complete(false); return; }
                    getSystemService(ClipboardManager.class).setPrimaryClip(clip);
                    published = true;
                    advanceClipboard(item.created);
                }
                File[] previous = new File(getCacheDir(), "clipboard").listFiles();
                String retained = clip.getItemAt(0).getUri() == null ? null : clip.getItemAt(0).getUri().getLastPathSegment();
                if (previous != null) for (File image : previous) if (!image.getName().equals(retained)) image.delete();
                applied.complete(true);
            } catch (Exception failure) { applied.complete(false); }
            finally { if (!published && staged != null) staged.delete(); }
        });
        try { return applied.get(5, TimeUnit.SECONDS); }
        catch (Exception failure) { applied.cancel(false); return false; }
    }

    // The paired PC links two Android devices over this authenticated channel, but only while the user's setup window is open.
    private void control(SecureChannel channel, byte[] bytes) {
        String op = null, request = null;
        try {
            JSONObject message = new JSONObject(java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString());
            String candidate = message.getString("request");
            if (!candidate.matches("[a-f0-9]{32}")) return;
            op = message.getString("op"); request = candidate;
            JSONObject reply = new JSONObject().put("op", op).put("request", request);
            long window = Settings.setupWindow();
            if (window == 0) reply.put("error", "setup");
            else if ("identity".equals(op)) reply.put("id", PeerIdentity.id()).put("pin", PeerIdentity.pin()).put("hosts", PeerIdentity.localHosts(this));
            else if ("setup".equals(op)) {
                Settings.commitSetup(this, message, true, window);
                new Handler(getMainLooper()).post(this::reloadPeer);
                reply.put("result", 1);
            } else return;
            channel.sendControl(reply.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception failure) {
            if (request == null) return;
            try { channel.sendControl(new JSONObject().put("op", op).put("request", request).put("result", 0).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
            catch (Exception ignored) { }
        }
    }

    private boolean receiveFromPc(Wire.Item item, long expectedVersion, String route) {
        boolean applied = receive(item, expectedVersion);
        if (applied) status("Received from PC over " + route);
        return applied;
    }

    synchronized void acceptBridge(ParcelFileDescriptor pipe) {
        close(bridge);
        bridge = pipe;
        helperConnected = true;
        status("Ready");
        new Thread(() -> {
                try (DataInputStream input = new DataInputStream(new ParcelFileDescriptor.AutoCloseInputStream(pipe))) {
                    while (running) {
                        long version = input.readLong();
                        Wire.Item item = Wire.read(input, 0);
                        synchronized (SyncService.this) {
                            if (bridge != pipe) return;
                            enqueue(version, new Wire.Item(item.id, item.kind, item.bytes, SystemClock.elapsedRealtime() + item.created, item.expires));
                        }
                    }
                } catch (Exception disconnected) {
                    synchronized (SyncService.this) {
                        if (bridge == pipe) {
                            helperConnected = false;
                            bridge = null;
                            status("USB helper stopped");
                        }
                    }
                }
        }, "winclipsync-clipboard").start();
    }

    private synchronized void startBluetooth() {
        if (!running || bluetoothServer != null) return;
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return;
        try {
            BluetoothAdapter adapter = getSystemService(BluetoothManager.class).getAdapter();
            if (adapter == null || !adapter.isEnabled()) return;
            bluetoothServer = adapter.listenUsingRfcommWithServiceRecord("WinClipSync", Wire.BLUETOOTH_SERVICE);
            new Thread(() -> {
                try {
                    while (running) {
                        BluetoothSocket socket = bluetoothServer.accept();
                        bluetoothSocket = socket;
                        java.util.concurrent.ScheduledFuture<?> deadline = deadlines.schedule(() -> close(socket), 15, TimeUnit.SECONDS);
                        try {
                            SecureChannel channel = new SecureChannel(socket.getInputStream(), socket.getOutputStream(), socket, config);
                            SecureChannel previous = bluetooth;
                            bluetooth = channel;
                            close(previous);
                            channel.listen((item, version) -> receiveFromPc(item, version, "Bluetooth"), () -> localCopyVersion, this::updateHosts, this::control, deadlines, () -> { if (bluetooth == channel) bluetooth = null; });
                            scheduleConnection(0);
                            if (wifi == null || !wifi.alive) status("Bluetooth fallback connected");
                            wakeSender();
                        } catch (Exception failure) { close(socket); }
                        finally { deadline.cancel(false); }
                    }
                } catch (Exception failure) { status("Bluetooth unavailable"); }
                finally { synchronized (SyncService.this) { close(bluetoothServer); bluetoothServer = null; } }
            }, "winclipsync-bluetooth").start();
        } catch (Exception failure) { status("Bluetooth unavailable"); }
    }

    private static void close(Closeable resource) {
        if (resource != null) try { resource.close(); } catch (Exception ignored) { }
    }

    @Override public void onDestroy() {
        running = false;
        if (active == this) active = null;
        stopScreenshots();
        close(bridge);
        close(bluetooth);
        close(bluetoothSocket);
        close(bluetoothServer);
        close(wifi);
        close(wifiSocket);
        close(peers);
        peers = null;
        if (networkCallback != null) try { getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networkCallback); } catch (RuntimeException ignored) { }
        if (wifiNetworkCallback != null) try { getSystemService(ConnectivityManager.class).unregisterNetworkCallback(wifiNetworkCallback); } catch (RuntimeException ignored) { }
        try { unregisterReceiver(deviceState); } catch (RuntimeException ignored) { }
        sender.shutdownNow();
        connector.shutdownNow();
        deadlines.shutdownNow();
        synchronized (this) { pending = null; }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
