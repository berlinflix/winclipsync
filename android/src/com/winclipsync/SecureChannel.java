package com.winclipsync;

import android.os.SystemClock;
import android.util.Base64;
import java.io.*;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.LongSupplier;
import java.util.function.Consumer;
import javax.net.ssl.*;
import org.json.JSONObject;

final class SecureChannel implements Closeable {
    private final InputStream transportInput;
    private final OutputStream transportOutput;
    private final Closeable transport;
    private final SSLEngine engine;
    private final ByteBuffer incoming = ByteBuffer.allocate(65536);
    private final ByteBuffer outgoing = ByteBuffer.allocate(65536);
    private final ByteBuffer plaintext = ByteBuffer.allocate(65536);
    private final Object writeLock = new Object();
    private final DataInputStream input;
    private final DataOutputStream output;
    private final ConcurrentHashMap<UUID, CompletableFuture<Integer>> acknowledgements = new ConcurrentHashMap<>();
    volatile boolean alive = true;

    SecureChannel(InputStream source, OutputStream destination, Closeable transport, JSONObject config) throws Exception {
        this(source, destination, transport, config, null);
    }

    SecureChannel(InputStream source, OutputStream destination, Closeable transport, JSONObject config, SSLContext serverContext) throws Exception {
        transportInput = source; transportOutput = destination; this.transport = transport;
        SSLContext context = serverContext == null ? pinned(config.getString("pin")) : serverContext;
        engine = context.createSSLEngine();
        engine.setUseClientMode(serverContext == null);
        engine.setEnabledProtocols(new String[] { "TLSv1.3" });
        incoming.flip(); plaintext.flip(); engine.beginHandshake();
        while (engine.getHandshakeStatus() != SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING) {
            switch (engine.getHandshakeStatus()) {
                case NEED_TASK: tasks(); break;
                case NEED_WRAP: wrap(ByteBuffer.allocate(0)); break;
                case NEED_UNWRAP: plaintext.clear(); unwrap(); plaintext.flip(); break;
                case FINISHED: break;
                default: throw new IOException("Unsupported handshake state");
            }
        }
        input = new DataInputStream(new InputStream() {
            private void ready() throws IOException {
                while (!plaintext.hasRemaining()) {
                    plaintext.clear(); unwrap(); plaintext.flip(); tasks();
                    if (engine.getHandshakeStatus() == SSLEngineResult.HandshakeStatus.NEED_WRAP) wrap(ByteBuffer.allocate(0));
                }
            }
            @Override public int read() throws IOException { ready(); return plaintext.get() & 255; }
            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                if (length == 0) return 0;
                ready(); int count = Math.min(length, plaintext.remaining()); plaintext.get(bytes, offset, count); return count;
            }
        });
        output = new DataOutputStream(new BufferedOutputStream(new OutputStream() {
            @Override public void write(int value) throws IOException { write(new byte[] { (byte) value }, 0, 1); }
            @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                ByteBuffer source = ByteBuffer.wrap(bytes, offset, length);
                while (source.hasRemaining()) wrap(source);
            }
        }, 16384));
        if (serverContext == null) {
            output.writeInt(Wire.MAGIC);
            output.write(config.getString("id").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            output.write(Base64.decode(config.getString("secret"), Base64.NO_WRAP));
            output.flush();
            if (input.readUnsignedByte() != 1) throw new IOException("Device not authorized");
        } else {
            int magic = input.readInt();
            byte[] identity = new byte[32];
            byte[] secret = new byte[32];
            input.readFully(identity); input.readFully(secret);
            boolean authorized = magic == Wire.MAGIC
                    && MessageDigest.isEqual(identity, config.getString("id").getBytes(java.nio.charset.StandardCharsets.US_ASCII))
                    && MessageDigest.isEqual(secret, Base64.decode(config.getString("secret"), Base64.NO_WRAP));
            java.util.Arrays.fill(secret, (byte) 0);
            output.writeByte(authorized ? 1 : 2); output.flush();
            if (!authorized) throw new IOException("Device not authorized");
        }
    }

    void sendHosts(String value) throws IOException {
        if (!alive) throw new IOException("Connection unavailable");
        synchronized (writeLock) { Wire.writeHosts(output, value); }
    }

    void sendControl(byte[] message) throws IOException {
        if (!alive) throw new IOException("Connection unavailable");
        synchronized (writeLock) { Wire.writeControl(output, message); }
    }

    static SSLContext pinned(final String pin) throws Exception {
        if (pin == null || !pin.matches("[a-fA-F0-9]{64}")) throw new CertificateException("Invalid identity pin");
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] { new X509TrustManager() {
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException { throw new CertificateException(); }
            public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
                try {
                    if (chain.length == 0) throw new CertificateException();
                    chain[0].checkValidity();
                    byte[] expected = new byte[32];
                    for (int index = 0; index < expected.length; index++) expected[index] = (byte) Integer.parseInt(pin.substring(index * 2, index * 2 + 2), 16);
                    if (!MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded()))) throw new CertificateException();
                } catch (Exception failure) { throw new CertificateException("Peer identity mismatch", failure); }
            }
        } }, null);
        return context;
    }

    void listen(BiFunction<Wire.Item, Long, Boolean> receive, LongSupplier version, Consumer<String> hosts, ScheduledExecutorService deadlines, Runnable disconnected) {
        listen(receive, version, hosts, null, deadlines, disconnected);
    }

    // control is non-null only on links to the paired PC, which may send peer-pairing messages.
    void listen(BiFunction<Wire.Item, Long, Boolean> receive, LongSupplier version, Consumer<String> hosts, BiConsumer<SecureChannel, byte[]> control,
            ScheduledExecutorService deadlines, Runnable disconnected) {
        new Thread(() -> {
            try {
                while (alive) {
                    int marker = input.readInt();
                    if (marker == Wire.HOSTS) {
                        hosts.accept(Wire.readHosts(input));
                    } else if (marker == Wire.PEER && control != null) {
                        control.accept(this, Wire.readControl(input));
                    } else if (marker == Wire.ACK) {
                        UUID id = new UUID(input.readLong(), input.readLong());
                        int result = input.readUnsignedByte();
                        CompletableFuture<Integer> waiting = acknowledgements.get(id);
                        if (waiting == null || (result != 1 && result != 2)) throw new IOException("Invalid acknowledgement");
                        waiting.complete(result);
                    } else if (marker == Wire.MAGIC) {
                        long started = SystemClock.elapsedRealtime();
                        long expectedVersion = version.getAsLong();
                        ScheduledFuture<?> deadline = deadlines.schedule(() -> {
                            try { close(); } catch (IOException ignored) { }
                        }, Wire.MAX_AGE_MS, TimeUnit.MILLISECONDS);
                        Wire.Item parsed;
                        try { parsed = Wire.readBody(input, 0); }
                        finally { deadline.cancel(false); }
                        Wire.Item item = new Wire.Item(parsed.id, parsed.kind, parsed.bytes, started + parsed.created, parsed.expires);
                        boolean applied = receive.apply(item, expectedVersion);
                        synchronized (writeLock) {
                            output.writeInt(Wire.ACK); output.writeLong(item.id.getMostSignificantBits()); output.writeLong(item.id.getLeastSignificantBits());
                            output.writeByte(applied ? 1 : 2); output.flush();
                        }
                    } else throw new IOException("Invalid protocol");
                }
            } catch (Exception failure) {
                try { close(); } catch (IOException ignored) { }
            } finally { disconnected.run(); }
        }, "winclipsync-receive").start();
    }

    private void tasks() { Runnable task; while ((task = engine.getDelegatedTask()) != null) task.run(); }

    private void wrap(ByteBuffer source) throws IOException {
        synchronized (writeLock) {
            outgoing.clear();
            SSLEngineResult.HandshakeStatus before = engine.getHandshakeStatus();
            SSLEngineResult result = engine.wrap(source, outgoing);
            if (result.getStatus() != SSLEngineResult.Status.OK || result.bytesConsumed() == 0 && result.bytesProduced() == 0
                    && (source.hasRemaining() || before == engine.getHandshakeStatus())) throw new IOException("TLS write failed");
            if (outgoing.position() > 0) { transportOutput.write(outgoing.array(), 0, outgoing.position()); transportOutput.flush(); }
        }
    }

    private void unwrap() throws IOException {
        while (true) {
            SSLEngineResult result = engine.unwrap(incoming, plaintext);
            if (result.getStatus() == SSLEngineResult.Status.OK) return;
            if (result.getStatus() != SSLEngineResult.Status.BUFFER_UNDERFLOW) throw new IOException("TLS read failed");
            incoming.compact();
            if (!incoming.hasRemaining()) throw new IOException("TLS record too large");
            int count = transportInput.read(incoming.array(), incoming.position(), incoming.remaining());
            if (count < 0) throw new IOException("Connection closed");
            incoming.position(incoming.position() + count); incoming.flip();
        }
    }

    boolean send(Wire.Item item) throws Exception {
        CompletableFuture<Integer> received = new CompletableFuture<>();
        if (!alive || acknowledgements.putIfAbsent(item.id, received) != null) throw new IOException("Connection unavailable");
        try {
            synchronized (writeLock) { Wire.write(output, item, SystemClock.elapsedRealtime()); }
            long remaining = Wire.MAX_AGE_MS - (SystemClock.elapsedRealtime() - item.created);
            if (item.expires != 0) remaining = Math.min(remaining, item.expires - System.currentTimeMillis());
            if (remaining <= 0) throw new IOException("Expired item");
            return received.get(remaining, TimeUnit.MILLISECONDS) == 1;
        } finally { acknowledgements.remove(item.id); }
    }

    @Override public void close() throws IOException {
        alive = false;
        for (CompletableFuture<Integer> waiting : acknowledgements.values()) waiting.completeExceptionally(new IOException("Connection closed"));
        transport.close();
    }
}
