package com.winclipsync;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

public final class Wire {
    public static final int MAGIC = 0x554e4933;
    public static final int ACK = 0x41434b32;
    public static final int HOSTS = 0x484f5331;
    public static final int PEER = 0x50454552;
    public static final int MAX_CONTROL = 4096;
    public static final int MAX_TEXT = 1024 * 1024;
    public static final int MAX_IMAGE = 20 * 1024 * 1024;
    public static final int MAX_AGE_MS = 120000;
    public static final UUID BLUETOOTH_SERVICE = UUID.fromString("df7ed81a-07c9-4ac6-9b74-753a242f1049");

    public static final class Item {
        public final UUID id;
        public final int kind;
        public final byte[] bytes;
        public final long created;
        public final long expires;

        public Item(int kind, byte[] bytes, long created) throws IOException {
            this(UUID.randomUUID(), kind, bytes, created);
        }

        public Item(UUID id, int kind, byte[] bytes, long created) throws IOException {
            this(id, kind, bytes, created, 0);
        }

        public Item(UUID id, int kind, byte[] bytes, long created, long expires) throws IOException {
            validate(kind, bytes.length);
            this.id = id;
            this.kind = kind;
            this.bytes = bytes;
            this.created = created;
            this.expires = expires;
        }
    }

    public static void validate(int kind, int length) throws IOException {
        if (kind < 1 || kind > 3 || length <= 0 || length > (kind == 1 ? MAX_TEXT : MAX_IMAGE)) {
            throw new IOException("Unsupported content or size");
        }
    }

    public static void write(DataOutputStream output, Item item, long now) throws IOException {
        long remaining = MAX_AGE_MS - (now - item.created);
        if (remaining <= 0 || remaining > MAX_AGE_MS) throw new IOException("Expired item");
        long utc = System.currentTimeMillis();
        long expires = item.expires == 0 ? utc + remaining : Math.min(item.expires, utc + remaining);
        if (expires <= utc) throw new IOException("Expired item");
        output.writeInt(MAGIC);
        output.writeLong(item.id.getMostSignificantBits());
        output.writeLong(item.id.getLeastSignificantBits());
        output.writeByte(item.kind);
        output.writeInt((int) remaining);
        output.writeLong(expires);
        output.writeInt(item.bytes.length);
        output.write(item.bytes);
        output.flush();
    }

    static byte[] hosts(String value) throws IOException {
        String[] addresses = value.isEmpty() ? new String[0] : value.split(",", -1);
        if (addresses.length > 4) throw new IOException("Too many addresses");
        java.io.ByteArrayOutputStream encoded = new java.io.ByteArrayOutputStream(17);
        encoded.write(addresses.length);
        for (String address : addresses) {
            if (!address.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) throw new IOException("IPv4 address required");
            String[] parts = address.split("\\.");
            for (int index = 0; index < parts.length; index++) {
                int octet = Integer.parseInt(parts[index]);
                if (octet > 255 || index == 0 && (octet == 0 || octet == 127 || octet >= 224)) throw new IOException("Invalid address");
                encoded.write(octet);
            }
        }
        return encoded.toByteArray();
    }

    public static void writeHosts(DataOutputStream output, String value) throws IOException {
        byte[] encoded = hosts(value);
        output.writeInt(HOSTS);
        output.write(encoded);
        output.flush();
    }

    // Peer-pairing messages from the paired PC: a bounded UTF-8 JSON body inside the authenticated channel.
    public static void writeControl(DataOutputStream output, byte[] message) throws IOException {
        if (message.length == 0 || message.length > MAX_CONTROL) throw new IOException("Invalid setup message");
        output.writeInt(PEER);
        output.writeInt(message.length);
        output.write(message);
        output.flush();
    }

    public static byte[] readControl(DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length <= 0 || length > MAX_CONTROL) throw new IOException("Invalid setup message");
        byte[] message = new byte[length];
        input.readFully(message);
        return message;
    }

    public static String readHosts(DataInputStream input) throws IOException {
        int count = input.readUnsignedByte();
        if (count > 4) throw new IOException("Too many addresses");
        String[] hosts = new String[count];
        for (int index = 0; index < count; index++) {
            int first = input.readUnsignedByte();
            if (first == 0 || first == 127 || first >= 224) throw new IOException("Invalid address");
            hosts[index] = first + "." + input.readUnsignedByte() + "." + input.readUnsignedByte() + "." + input.readUnsignedByte();
        }
        return String.join(",", hosts);
    }

    public static Item read(DataInputStream input, long now) throws IOException {
        if (input.readInt() != MAGIC) throw new IOException("Invalid protocol");
        return readBody(input, now);
    }

    public static Item readBody(DataInputStream input, long now) throws IOException {
        UUID id = new UUID(input.readLong(), input.readLong());
        int kind = input.readUnsignedByte();
        int remaining = input.readInt();
        long expires = input.readLong();
        int length = input.readInt();
        validate(kind, length);
        long utc = System.currentTimeMillis();
        if (remaining <= 0 || remaining > MAX_AGE_MS || expires <= utc || expires > utc + MAX_AGE_MS + 60000) throw new IOException("Invalid lifetime or device clock");
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        if (kind == 1) {
            String text = new String(bytes, StandardCharsets.UTF_8);
            if (!java.util.Arrays.equals(bytes, text.getBytes(StandardCharsets.UTF_8))) throw new IOException("Invalid UTF-8");
        }
        return new Item(id, kind, bytes, now - (MAX_AGE_MS - remaining), expires);
    }

    public static boolean expired(Item item, long now) {
        return now - item.created >= MAX_AGE_MS || item.expires != 0 && System.currentTimeMillis() >= item.expires;
    }
}
