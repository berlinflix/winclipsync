package com.winclipsync;

import android.content.Context;
import android.os.SystemClock;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import org.json.JSONObject;

public final class PeerLoopback {
    private static void check(boolean valid, String message) throws IOException { if (!valid) throw new IOException(message); }
    private static void close(Closeable resource) { if (resource != null) try { resource.close(); } catch (Exception ignored) { } }

    public static void run(Context context) throws Exception {
        byte[] image;
        try (InputStream asset = context.getAssets().open("sample.png"); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384]; int count;
            while ((count = asset.read(buffer)) != -1) {
                check(bytes.size() + count <= Wire.MAX_IMAGE, "Peer TLS fixture asset exceeds the image limit");
                bytes.write(buffer, 0, count);
            }
            image = bytes.toByteArray();
        }
        check(image.length > 8 && image[0] == (byte) 137 && image[1] == 80 && image[2] == 78 && image[3] == 71, "Peer TLS fixture asset is not PNG");
        String pin = PeerIdentity.pin();
        check(PeerIdentity.id().equals(pin.substring(0, 32)), "Peer identity differs from its certificate");
        SSLContext identity = PeerIdentity.server();
        byte[] secret = new byte[32]; new SecureRandom().nextBytes(secret);
        byte[] wrong = secret.clone(); wrong[0] ^= 1;
        try {
            String id = UUID.randomUUID().toString().replace("-", "");
            JSONObject expected = new JSONObject().put("id", id).put("pin", pin).put("secret", Base64.encodeToString(secret, Base64.NO_WRAP));
            attempt(identity, expected, new JSONObject(expected.toString()), false, image);
            String wrongPin = (pin.charAt(0) == '0' ? "1" : "0") + pin.substring(1);
            attempt(identity, expected, new JSONObject(expected.toString()).put("pin", wrongPin), true, image);
            attempt(identity, expected, new JSONObject(expected.toString()).put("secret", Base64.encodeToString(wrong, Base64.NO_WRAP)), true, image);
        } finally { Arrays.fill(secret, (byte) 0); Arrays.fill(wrong, (byte) 0); }
    }

    private static void attempt(SSLContext identity, JSONObject expected, JSONObject offered, boolean reject, byte[] image) throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        ServerSocket listener = new ServerSocket(0, 1, loopback);
        Socket source = new Socket();
        AtomicReference<Socket> acceptedSocket = new AtomicReference<>();
        AtomicReference<SecureChannel> acceptedChannel = new AtomicReference<>();
        AtomicReference<SecureChannel> sourceChannel = new AtomicReference<>();
        ArrayBlockingQueue<Wire.Item> atServer = new ArrayBlockingQueue<>(4);
        ArrayBlockingQueue<Wire.Item> atClient = new ArrayBlockingQueue<>(4);
        ArrayBlockingQueue<String> serverHosts = new ArrayBlockingQueue<>(1);
        ArrayBlockingQueue<String> clientHosts = new ArrayBlockingQueue<>(1);
        AtomicInteger callbacks = new AtomicInteger();
        CountDownLatch serverClosed = new CountDownLatch(1);
        CountDownLatch clientClosed = new CountDownLatch(1);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor();
        ScheduledFuture<?> timeout = deadlines.schedule(() -> {
            close(sourceChannel.get()); close(acceptedChannel.get()); close(source); close(acceptedSocket.get()); close(listener);
        }, 12, TimeUnit.SECONDS);
        Future<SecureChannel> accepted = worker.submit(() -> {
            boolean listening = false;
            try {
                Socket target = listener.accept(); acceptedSocket.set(target);
                if (Thread.currentThread().isInterrupted()) throw new IOException("Peer TLS fixture stopped");
                target.setTcpNoDelay(true); target.setSoTimeout(5000);
                SecureChannel channel = new SecureChannel(target.getInputStream(), target.getOutputStream(), target, expected, identity);
                acceptedChannel.set(channel); target.setSoTimeout(0);
                channel.listen((item, version) -> { callbacks.incrementAndGet(); return atServer.offer(item); }, () -> 0L, serverHosts::offer, deadlines, serverClosed::countDown);
                listening = true; return channel;
            } finally { if (!listening) { close(acceptedSocket.get()); serverClosed.countDown(); } }
        });
        boolean clientListening = false;
        try {
            source.connect(new InetSocketAddress(loopback, listener.getLocalPort()), 2000);
            source.setTcpNoDelay(true); source.setSoTimeout(5000);
            SecureChannel outbound = null;
            boolean denied = false;
            try {
                outbound = new SecureChannel(source.getInputStream(), source.getOutputStream(), source, offered);
                sourceChannel.set(outbound);
            } catch (Exception failure) {
                close(source);
                if (!reject) {
                    try { accepted.get(6, TimeUnit.SECONDS); }
                    catch (ExecutionException rejected) { throw rejected; }
                    throw failure;
                }
                denied = true;
            }
            if (reject) {
                check(denied, "Peer TLS accepted an incorrect pin or token");
                boolean serverDenied = false;
                try { accepted.get(6, TimeUnit.SECONDS); } catch (ExecutionException failure) { serverDenied = true; }
                check(serverDenied && callbacks.get() == 0, "Unauthorized peer reached an item callback");
                return;
            }
            check(!denied && outbound != null, "Peer TLS rejected the valid fixture pairing");
            source.setSoTimeout(0);
            outbound.listen((item, version) -> { callbacks.incrementAndGet(); return atClient.offer(item); }, () -> 0L, clientHosts::offer, deadlines, clientClosed::countDown);
            clientListening = true;
            SecureChannel inbound = accepted.get(6, TimeUnit.SECONDS);
            Field engine = SecureChannel.class.getDeclaredField("engine"); engine.setAccessible(true);
            check("TLSv1.3".equals(((SSLEngine) engine.get(outbound)).getSession().getProtocol())
                    && "TLSv1.3".equals(((SSLEngine) engine.get(inbound)).getSession().getProtocol()), "Peer TLS negotiated another protocol");
            inbound.sendHosts("192.0.2.1"); outbound.sendHosts("192.0.2.2");
            check("192.0.2.1".equals(clientHosts.poll(2, TimeUnit.SECONDS)) && "192.0.2.2".equals(serverHosts.poll(2, TimeUnit.SECONDS)), "Authenticated peer address hints changed");
            byte[] text = "WinClipSync Android peer नमस्ते 🌍".getBytes(StandardCharsets.UTF_8);
            transfer(outbound, atServer, 1, text); transfer(inbound, atClient, 1, text);
            transfer(outbound, atServer, 2, image); transfer(inbound, atClient, 2, image);
            check(callbacks.get() == 4 && atServer.isEmpty() && atClient.isEmpty(), "Peer TLS duplicated a frame");
        } finally {
            close(sourceChannel.get()); close(acceptedChannel.get()); close(source); close(acceptedSocket.get()); close(listener);
            accepted.cancel(true); timeout.cancel(false); worker.shutdownNow(); deadlines.shutdownNow();
            if (!clientListening) clientClosed.countDown();
            check(worker.awaitTermination(2, TimeUnit.SECONDS) && deadlines.awaitTermination(2, TimeUnit.SECONDS)
                    && serverClosed.await(2, TimeUnit.SECONDS) && clientClosed.await(2, TimeUnit.SECONDS), "Peer TLS fixture did not stop its workers");
        }
    }

    private static void transfer(SecureChannel source, ArrayBlockingQueue<Wire.Item> destination, int kind, byte[] bytes) throws Exception {
        Wire.Item sent = new Wire.Item(UUID.randomUUID(), kind, bytes, SystemClock.elapsedRealtime(), System.currentTimeMillis() + 60000);
        check(source.send(sent), "Peer TLS declined a valid frame");
        Wire.Item received = destination.poll(2, TimeUnit.SECONDS);
        check(received != null && sent.id.equals(received.id) && sent.kind == received.kind && Arrays.equals(sent.bytes, received.bytes)
                && sent.expires == received.expires && !Wire.expired(received, SystemClock.elapsedRealtime()), "Peer TLS changed UUID, payload, or expiry");
    }
}
