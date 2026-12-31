package com.winclipsync;

import android.Manifest;
import android.app.KeyguardManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Network;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Base64;
import java.io.Closeable;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import javax.net.ssl.SSLContext;
import org.json.JSONObject;

final class AndroidPeers implements Closeable {
    private static final int PORT = 42174;
    private static final String SERVICE = "_uni-clip._tcp.";
    private static final UUID BLUETOOTH = UUID.fromString("3b5f38e1-b9c1-4afe-a187-59a76fc03ab2");
    private final Context context;
    private final PowerManager power;
    private final KeyguardManager keyguard;
    private final String ownId;
    private final JSONObject peer;
    private final JSONObject client;
    private final boolean server;
    private final ScheduledExecutorService deadlines;
    private final BiFunction<Wire.Item, Long, Boolean> receive;
    private final LongSupplier version;
    private final Consumer<String> status;
    private final ScheduledThreadPoolExecutor connections = new ScheduledThreadPoolExecutor(2);
    private final ScheduledThreadPoolExecutor sender = new ScheduledThreadPoolExecutor(1);
    private final Semaphore authentication = new Semaphore(2);
    private final Object gate = new Object();
    private final Set<Closeable> transports = new HashSet<>();
    private final Set<SecureChannel> announcing = new HashSet<>();
    private volatile boolean running;
    private volatile boolean paused;
    private volatile SecureChannel wifi;
    private volatile SecureChannel bluetooth;
    private volatile String hosts;
    private volatile ServerSocket wifiServer;
    private volatile BluetoothServerSocket bluetoothServer;
    private ScheduledFuture<?> wifiRetry;
    private ScheduledFuture<?> bluetoothRetry;
    private ScheduledFuture<?> discoveryStop;
    private ScheduledFuture<?> flushRetry;
    private ScheduledFuture<?> resolveTimeout;
    private NsdManager.RegistrationListener registration;
    private NsdManager.DiscoveryListener discovery;
    private NsdManager.ResolveListener resolution;
    private Network network;
    private String addresses = "";
    private String wifiAddress;
    private long resolvedAt;
    private long authenticationAfter;
    private boolean resolving;
    private boolean connectingWifi;
    private boolean wifiRetryRequested;
    private boolean connectingBluetooth;
    private boolean wifiStarting;
    private boolean bluetoothStarting;
    private boolean startingServers;
    private int attempts;
    private int bluetoothAttempts;
    private Wire.Item pending;
    private long generation;
    private boolean sending;
    private int retries;

    AndroidPeers(Context context, String ownId, JSONObject peer, ScheduledExecutorService deadlines,
            BiFunction<Wire.Item, Long, Boolean> receive, LongSupplier version, Consumer<String> status) throws Exception {
        this.context = context.getApplicationContext(); this.ownId = ownId;
        power = context.getSystemService(PowerManager.class);
        keyguard = context.getSystemService(KeyguardManager.class);
        this.peer = new JSONObject(peer.toString()); this.deadlines = deadlines;
        this.receive = receive; this.version = version; this.status = status;
        String remote = peer.getString("id");
        if (!ownId.matches("[a-f0-9]{32}") || !remote.matches("[a-f0-9]{32}") || ownId.equals(remote)
                || !peer.getString("pin").matches("[a-fA-F0-9]{64}") || Base64.decode(peer.getString("secret"), Base64.NO_WRAP).length != 32)
            throw new IOException("Invalid Android pairing");
        hosts = checkedHosts(peer.optString("hosts", ""));
        String mac = peer.optString("bluetooth", "").toUpperCase(Locale.ROOT);
        if (!mac.isEmpty() && !BluetoothAdapter.checkBluetoothAddress(mac)) throw new IOException("Invalid Bluetooth address");
        this.peer.put("bluetooth", mac);
        server = ownId.compareTo(remote) < 0;
        client = new JSONObject(peer.toString()).put("id", ownId);
        connections.setRemoveOnCancelPolicy(true); sender.setRemoveOnCancelPolicy(true);
    }

    void start() { running = true; networkChanged(); }

    void send(Wire.Item item) {
        synchronized (gate) {
            if (!running || paused) return;
            pending = item; generation++; retries = 0;
            wakeSender();
        }
        connectSoon(0); bluetoothSoon(0);
    }

    void clearPending() {
        synchronized (gate) {
            pending = null; generation++;
            if (!sending) { if (flushRetry != null) flushRetry.cancel(false); flushRetry = null; }
        }
    }

    private void wakeSender() {
        synchronized (gate) {
            if (!running || paused || pending == null || sending) return;
            if (flushRetry != null) flushRetry.cancel(false);
            flushRetry = sender.schedule(this::flush, 0, TimeUnit.SECONDS);
        }
    }

    void setPaused(boolean value) {
        paused = value; clearPending();
        if (value) { close(wifi); close(bluetooth); screenOff(); unregister(); }
        else networkChanged();
    }

    void screenOff() {
        synchronized (gate) {
            if (wifiRetry != null) wifiRetry.cancel(false);
            if (bluetoothRetry != null) bluetoothRetry.cancel(false);
            wifiRetry = null;
            bluetoothRetry = null;
            wifiRetryRequested = false;
            resolvedAt = 0;
        }
        stopDiscovery();
    }

    void networkChanged() {
        if (!running || paused) return;
        Network next = PeerIdentity.wifi(context);
        String local = PeerIdentity.localHosts(context);
        boolean changed;
        synchronized (gate) { changed = !Objects.equals(network, next) || !addresses.equals(local); network = next; addresses = local; }
        if (changed) { close(wifi); stopDiscovery(); unregister(); }
        if (server) {
            synchronized (gate) {
                if (running && !paused && !startingServers) {
                    startingServers = true;
                    connections.execute(() -> {
                        try { startWifiServer(); startBluetoothServer(); register(); }
                        finally { synchronized (gate) { startingServers = false; } }
                    });
                }
            }
        }
        else { discover(); connectSoon(0); bluetoothSoon(0); }
        if (changed) { announce(wifi); announce(bluetooth); }
    }

    private void flush() {
        Wire.Item item; long current;
        synchronized (gate) { item = pending; current = generation; sending = true; flushRetry = null; }
        boolean complete = false;
        try {
            if (!running || paused || item == null || Wire.expired(item, SystemClock.elapsedRealtime())) complete = true;
            else {
                boolean applied;
                String route = "Wi-Fi";
                try { applied = transmit(wifi, item); }
                catch (Exception failure) { route = "Bluetooth"; applied = transmit(bluetooth, item); }
                complete = true;
                status.accept(applied ? "Sent to Android over " + route : "Android peer declined this copy over " + route);
            }
        } catch (Exception failure) { if (running && !paused) status.accept("Android peer unreachable; latest copy waits up to 2 minutes"); }
        synchronized (gate) {
            sending = false;
            if (!running) return;
            if (current == generation && complete) pending = null;
            if (pending != null) flushRetry = sender.schedule(this::flush, current != generation ? 0 : Math.min(30, 2 << Math.min(retries++, 4)), TimeUnit.SECONDS);
        }
    }

    private boolean transmit(SecureChannel channel, Wire.Item item) throws Exception {
        if (channel == null || !channel.alive || !running || paused) throw new IOException("Android peer unavailable");
        synchronized (gate) { if (pending != item) throw new IOException("Copy replaced"); }
        ScheduledFuture<?> deadline = deadlines.schedule(() -> close(channel), Wire.MAX_AGE_MS, TimeUnit.MILLISECONDS);
        try { return channel.send(item); }
        catch (Exception failure) { close(channel); throw failure; }
        finally { deadline.cancel(false); }
    }

    private boolean canConnect() {
        return running && !paused && power.isInteractive() && !keyguard.isKeyguardLocked();
    }

    private void connectSoon(int seconds) {
        synchronized (gate) {
            if (server || wifi != null && wifi.alive || !canConnect()) return;
            if (connectingWifi) {
                if (seconds == 0) wifiRetryRequested = true;
                return;
            }
            if (wifiRetry != null && !wifiRetry.isDone()) { if (seconds != 0) return; wifiRetry.cancel(false); }
            wifiRetry = connections.schedule(this::connectWifi, seconds, TimeUnit.SECONDS);
        }
    }

    private void connectWifi() {
        synchronized (gate) { wifiRetry = null; if (connectingWifi) return; connectingWifi = true; }
        try {
        if (wifi != null && wifi.alive || !canConnect()) return;
        discover();
        for (String host : hosts.split(",")) {
            if (!canConnect()) return;
            if (host.isEmpty()) continue;
            Socket socket = new Socket();
            if (!track(socket)) { close(socket); return; }
            ScheduledFuture<?> deadline = null;
            try {
                deadline = deadlines.schedule(() -> close(socket), 15, TimeUnit.SECONDS);
                InetAddress destination = ipv4(host);
                if (!PeerIdentity.onLink(context, destination)) throw new IOException("Peer is outside the local Wi-Fi link");
                Network network = PeerIdentity.wifi(context, destination);
                if (network != null) network.bindSocket(socket);
                socket.connect(new InetSocketAddress(destination, PORT), 1200);
                if (!PeerIdentity.localWifi(context, socket.getLocalAddress())) throw new IOException("Local Wi-Fi path unavailable");
                socket.setTcpNoDelay(true); socket.setSoTimeout(15000);
                SecureChannel channel = new SecureChannel(socket.getInputStream(), socket.getOutputStream(), socket, client);
                socket.setSoTimeout(0); attach(channel, socket, true); attempts = 0; return;
            } catch (Exception failure) { close(socket); untrack(socket); }
            finally { if (deadline != null) deadline.cancel(false); }
        }
        } finally {
            boolean immediate;
            synchronized (gate) {
                connectingWifi = false;
                immediate = wifiRetryRequested;
                wifiRetryRequested = false;
            }
            if ((wifi == null || !wifi.alive) && canConnect()) {
                int delay = bluetooth != null && bluetooth.alive ? 300 : Math.min(300, 2 << Math.min(attempts++, 8));
                connectSoon(immediate ? 0 : delay);
            }
        }
    }

    private BluetoothAdapter adapter() {
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return null;
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        return adapter != null && adapter.isEnabled() ? adapter : null;
    }

    private void bluetoothSoon(int seconds) {
        synchronized (gate) {
            if (server || connectingBluetooth || bluetooth != null && bluetooth.alive
                    || peer.optString("bluetooth", "").isEmpty() || !canConnect()) return;
            if (bluetoothRetry != null && !bluetoothRetry.isDone()) { if (seconds != 0) return; bluetoothRetry.cancel(false); }
            bluetoothRetry = connections.schedule(this::connectBluetooth, seconds, TimeUnit.SECONDS);
        }
    }

    private void connectBluetooth() {
        synchronized (gate) { bluetoothRetry = null; if (connectingBluetooth) return; connectingBluetooth = true; }
        BluetoothSocket socket = null;
        int retryDelay = 60;
        try {
            if (bluetooth != null && bluetooth.alive || !canConnect()) return;
            BluetoothAdapter adapter = adapter();
            if (adapter == null) return;
            BluetoothDevice remote = adapter.getRemoteDevice(peer.getString("bluetooth"));
            if (remote.getBondState() != BluetoothDevice.BOND_BONDED) return;
            retryDelay = Math.min(60, 2 << Math.min(bluetoothAttempts++, 5));
            socket = remote.createRfcommSocketToServiceRecord(BLUETOOTH);
            if (!track(socket)) { close(socket); return; }
            final BluetoothSocket transport = socket;
            ScheduledFuture<?> deadline = deadlines.schedule(() -> close(transport), 15, TimeUnit.SECONDS);
            try {
                socket.connect();
                attach(new SecureChannel(socket.getInputStream(), socket.getOutputStream(), socket, client), socket, false);
                bluetoothAttempts = 0;
            }
            finally { deadline.cancel(false); }
        } catch (Exception failure) { close(socket); untrack(socket); }
        finally {
            synchronized (gate) { connectingBluetooth = false; }
            bluetoothSoon(retryDelay);
        }
    }

    private void startWifiServer() {
        synchronized (gate) { if (!running || paused || wifiServer != null || wifiStarting) return; wifiStarting = true; }
        ServerSocket listener = null;
        try {
                listener = new ServerSocket();
                listener.bind(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), PORT), 2);
                final ServerSocket active = listener;
                boolean accepted;
                synchronized (gate) { accepted = running && !paused; if (accepted) wifiServer = active; }
                if (!accepted) { close(listener); return; }
                new Thread(() -> {
                    try { while (running && !active.isClosed()) {
                        Socket socket = active.accept();
                        if (paused) { close(socket); continue; }
                        authenticate(socket, true);
                    } } catch (Exception ignored) { }
                    finally { close(active); synchronized (gate) { if (wifiServer == active) wifiServer = null; } }
                }, "winclipsync-peer-wifi").start();
        } catch (Exception failure) { close(listener); if (running) status.accept("Android peer Wi-Fi listener unavailable"); }
        finally { synchronized (gate) { wifiStarting = false; } }
    }

    private void startBluetoothServer() {
        synchronized (gate) { if (!running || paused || bluetoothServer != null || bluetoothStarting) return; bluetoothStarting = true; }
        BluetoothServerSocket listener = null;
        try {
                BluetoothAdapter adapter = adapter();
                if (adapter == null) return;
                listener = adapter.listenUsingRfcommWithServiceRecord("WinClipSync Android", BLUETOOTH);
                final BluetoothServerSocket active = listener;
                boolean accepted;
                synchronized (gate) { accepted = running && !paused; if (accepted) bluetoothServer = active; }
                if (!accepted) { close(listener); return; }
                new Thread(() -> {
                    try { while (running) { BluetoothSocket socket = active.accept(); if (paused) close(socket); else authenticate(socket, false); } }
                    catch (Exception ignored) { }
                    finally { close(active); synchronized (gate) { if (bluetoothServer == active) bluetoothServer = null; } }
                }, "winclipsync-peer-bluetooth").start();
        } catch (Exception failure) { close(listener); if (running) status.accept("Android peer Bluetooth unavailable"); }
        finally { synchronized (gate) { bluetoothStarting = false; } }
    }

    private void authenticate(Closeable socket, boolean wifiLink) {
        boolean allowed;
        synchronized (gate) { allowed = running && !paused && SystemClock.elapsedRealtime() >= authenticationAfter; }
        if (!allowed) { close(socket); return; }
        if (!authentication.tryAcquire()) { close(socket); return; }
        if (!track(socket)) { authentication.release(); close(socket); return; }
        new Thread(() -> {
            ScheduledFuture<?> deadline = null;
            try {
                if (!running || paused) throw new IOException("Android peer paused");
                deadline = deadlines.schedule(() -> close(socket), 15, TimeUnit.SECONDS);
                if (wifiLink && (!PeerIdentity.localWifi(context, ((Socket) socket).getLocalAddress())
                        || !PeerIdentity.onLink(context, ((Socket) socket).getInetAddress()))) throw new IOException("Local Wi-Fi path required");
                SSLContext identity = PeerIdentity.server();
                SecureChannel channel;
                if (wifiLink) {
                    Socket tcp = (Socket) socket; tcp.setTcpNoDelay(true); tcp.setSoTimeout(15000);
                    channel = new SecureChannel(tcp.getInputStream(), tcp.getOutputStream(), tcp, peer, identity); tcp.setSoTimeout(0);
                } else {
                    BluetoothSocket radio = (BluetoothSocket) socket;
                    channel = new SecureChannel(radio.getInputStream(), radio.getOutputStream(), radio, peer, identity);
                }
                attach(channel, socket, wifiLink);
            } catch (Exception failure) {
                synchronized (gate) { authenticationAfter = SystemClock.elapsedRealtime() + 1000; }
                close(socket); untrack(socket);
            }
            finally { if (deadline != null) deadline.cancel(false); authentication.release(); }
        }, "winclipsync-peer-auth").start();
    }

    private void attach(SecureChannel channel, Closeable transport, boolean wifiLink) throws IOException {
        SecureChannel previous = null; boolean accepted;
        synchronized (gate) {
            accepted = running && !paused;
            if (accepted) {
                previous = wifiLink ? wifi : bluetooth;
                if (wifiLink) {
                    wifiAddress = ((Socket) transport).getInetAddress().getHostAddress();
                    wifi = channel;
                } else bluetooth = channel;
            }
        }
        if (!accepted) { close(channel); untrack(transport); return; }
        close(previous);
        channel.listen((item, expected) -> {
            boolean applied = receive.apply(item, expected);
            if (applied) status.accept("Received from Android over " + (wifiLink ? "Wi-Fi" : "Bluetooth"));
            return applied;
        }, version, value -> updateHosts(channel, value), deadlines, () -> {
            untrack(transport);
            synchronized (gate) {
                if (wifi == channel) { wifi = null; wifiAddress = null; }
                if (bluetooth == channel) bluetooth = null;
            }
            if (wifiLink) connectSoon(2); else bluetoothSoon(2);
        });
        if (wifiLink) stopDiscovery();
        else connectSoon(0);
        announce(channel);
        if (wifiLink || wifi == null || !wifi.alive)
            status.accept(wifiLink ? "Android peer connected securely over Wi-Fi" : "Android peer Bluetooth connected");
        wakeSender();
    }

    private void announce(SecureChannel channel) {
        if (channel == null || !channel.alive || !running || paused) return;
        synchronized (gate) {
        if (!running || paused || !announcing.add(channel)) return;
        connections.execute(() -> {
            ScheduledFuture<?> deadline = null;
            try { deadline = deadlines.schedule(() -> close(channel), 15, TimeUnit.SECONDS); channel.sendHosts(PeerIdentity.localHosts(context)); }
            catch (Exception failure) { close(channel); }
            finally { if (deadline != null) deadline.cancel(false); synchronized (gate) { announcing.remove(channel); } }
        });
        }
    }

    private void updateHosts(SecureChannel source, String value) {
        try { value = checkedHosts(value); } catch (IOException failure) { return; }
        SecureChannel obsolete = null;
        synchronized (gate) {
            if (source != null && source != wifi && source != bluetooth) return;
            if (source != null && source == bluetooth && wifiAddress != null
                    && !Arrays.asList(value.split(",")).contains(wifiAddress)) obsolete = wifi;
        }
        close(obsolete);
        if (!hosts.equals(value)) { hosts = value; connectSoon(0); }
    }

    private void register() {
        final NsdManager manager = context.getSystemService(NsdManager.class);
        NsdManager.RegistrationListener listener = new NsdManager.RegistrationListener() {
            public void onServiceRegistered(NsdServiceInfo service) { if (!running || paused) try { manager.unregisterService(this); } catch (Exception ignored) { } }
            public void onRegistrationFailed(NsdServiceInfo service, int error) { synchronized (gate) { if (registration == this) registration = null; } }
            public void onServiceUnregistered(NsdServiceInfo service) { }
            public void onUnregistrationFailed(NsdServiceInfo service, int error) { }
        };
        synchronized (gate) { if (registration != null || wifiServer == null || !running || paused) return; registration = listener; }
        NsdServiceInfo info = new NsdServiceInfo(); info.setServiceName("WinClipSync-" + ownId); info.setServiceType(SERVICE); info.setPort(PORT);
        try { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener); }
        catch (Exception failure) { synchronized (gate) { if (registration == listener) registration = null; } }
    }

    private void unregister() {
        NsdManager.RegistrationListener listener;
        synchronized (gate) { listener = registration; registration = null; }
        if (listener != null) try { context.getSystemService(NsdManager.class).unregisterService(listener); } catch (Exception ignored) { }
    }

    private void discover() {
        if (server || wifi != null && wifi.alive || !canConnect()) return;
        final NsdManager manager = context.getSystemService(NsdManager.class);
        NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            public void onDiscoveryStarted(String type) { }
            public void onDiscoveryStopped(String type) { }
            public void onStartDiscoveryFailed(String type, int error) { stopDiscovery(this); }
            public void onStopDiscoveryFailed(String type, int error) { }
            public void onServiceLost(NsdServiceInfo service) { }
            public void onServiceFound(NsdServiceInfo service) {
                String name = service.getServiceName();
                if (name == null || !name.matches("WinClipSync-" + peer.optString("id") + "(?: \\([0-9]{1,5}\\))?")) return;
                NsdManager.ResolveListener resolver = new NsdManager.ResolveListener() {
                    public void onResolveFailed(NsdServiceInfo info, int error) { resolved(this); }
                    public void onServiceResolved(NsdServiceInfo info) {
                        if (!resolved(this)) return;
                        if (info.getPort() != PORT || !canConnect()) return;
                        LinkedHashSet<String> candidates = new LinkedHashSet<>();
                        for (InetAddress address : info.getHostAddresses()) if (address instanceof Inet4Address && candidates.size() < 4) candidates.add(address.getHostAddress());
                        for (String host : hosts.split(",")) if (!host.isEmpty() && candidates.size() < 4) candidates.add(host);
                        updateHosts(null, String.join(",", candidates));
                    }
                };
                synchronized (gate) {
                    long now = SystemClock.elapsedRealtime();
                    if (discovery != this || resolving || resolvedAt != 0 && now - resolvedAt < 5000 || !canConnect()) return;
                    resolving = true; resolvedAt = now; resolution = resolver;
                    try {
                        manager.resolveService(service, resolver);
                        resolveTimeout = connections.schedule(() -> stopResolution(resolver), 10, TimeUnit.SECONDS);
                    } catch (Exception failure) { resolved(resolver); }
                }
            }
        };
        try {
            synchronized (gate) {
                if (discovery != null || !canConnect()) return;
                discovery = listener;
                manager.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, listener);
                discoveryStop = connections.schedule(() -> stopDiscovery(listener), 20, TimeUnit.SECONDS);
            }
        } catch (Exception failure) { stopDiscovery(listener); }
    }

    private void stopDiscovery() { stopDiscovery(null); }

    private void stopDiscovery(NsdManager.DiscoveryListener expected) {
        NsdManager.DiscoveryListener listener; NsdManager.ResolveListener resolver;
        synchronized (gate) {
            if (expected != null && discovery != expected) return;
            listener = discovery; discovery = null; resolver = resolution;
            if (discoveryStop != null) discoveryStop.cancel(false);
            discoveryStop = null;
        }
        if (resolver != null) stopResolution(resolver);
        if (listener != null) try { context.getSystemService(NsdManager.class).stopServiceDiscovery(listener); } catch (Exception ignored) { }
    }

    private boolean resolved(NsdManager.ResolveListener listener) {
        synchronized (gate) {
            if (resolution != listener) return false;
            resolution = null; resolving = false;
            if (resolveTimeout != null) resolveTimeout.cancel(false);
            resolveTimeout = null; return true;
        }
    }

    private void stopResolution(NsdManager.ResolveListener listener) {
        if (!resolved(listener)) return;
        try { context.getSystemService(NsdManager.class).stopServiceResolution(listener); } catch (Exception ignored) { }
    }

    private boolean track(Closeable transport) { synchronized (gate) { return running && !paused && transports.size() < 6 && transports.add(transport); } }
    private void untrack(Closeable transport) { synchronized (gate) { transports.remove(transport); } }

    private static InetAddress ipv4(String value) throws IOException {
        if (!value.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) throw new IOException("IPv4 address required");
        String[] parts = value.split("\\."); byte[] address = new byte[4];
        for (int index = 0; index < 4; index++) { int number = Integer.parseInt(parts[index]); if (number > 255) throw new IOException("Invalid address"); address[index] = (byte) number; }
        int first = address[0] & 255;
        if (first == 0 || first == 127 || first >= 224) throw new IOException("Invalid address");
        return InetAddress.getByAddress(address);
    }

    private static String checkedHosts(String value) throws IOException {
        if (value.isEmpty()) return value;
        String[] hosts = value.split(",", -1);
        if (hosts.length > 4) throw new IOException("Too many addresses");
        for (String host : hosts) ipv4(host);
        return value;
    }

    private static void close(Closeable resource) { if (resource != null) try { resource.close(); } catch (Exception ignored) { } }

    @Override public void close() {
        running = false; paused = true; clearPending(); stopDiscovery(); unregister();
        close(wifiServer); close(bluetoothServer); close(wifi); close(bluetooth);
        Set<Closeable> remaining;
        synchronized (gate) { remaining = new HashSet<>(transports); transports.clear(); }
        for (Closeable transport : remaining) close(transport);
        connections.shutdownNow(); sender.shutdownNow();
    }
}
