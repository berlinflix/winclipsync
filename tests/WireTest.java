import com.winclipsync.Wire;
import com.winclipsync.Privacy;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class WireTest {
    interface Checked { void run() throws Exception; }
    static void reject(Checked action) throws Exception {
        try { action.run(); } catch (IOException expected) { return; }
        throw new AssertionError("Invalid input accepted");
    }
    public static void main(String[] arguments) throws Exception {
        byte[] text = "WinClipSync: नमस्ते 🌍\nhttps://example.com/α".getBytes(StandardCharsets.UTF_8);
        Wire.Item original = new Wire.Item(1, text, 1000);
        ByteArrayOutputStream memory = new ByteArrayOutputStream();
        Wire.write(new DataOutputStream(memory), original, 2000);
        byte[] encoded = memory.toByteArray();
        byte[] legacy = encoded.clone(); legacy[3] = 0x32;
        reject(() -> Wire.read(new DataInputStream(new ByteArrayInputStream(legacy)), 2000));
        Wire.Item decoded = Wire.read(new DataInputStream(new ByteArrayInputStream(encoded)), 2000);
        if (!decoded.id.equals(original.id) || !Arrays.equals(text, decoded.bytes) || decoded.created != 1000) throw new AssertionError("Round trip changed content");
        reject(() -> Wire.validate(0, 5));
        reject(() -> Wire.validate(1, -1));
        reject(() -> Wire.validate(1, Wire.MAX_TEXT + 1));
        reject(() -> Wire.validate(2, Wire.MAX_IMAGE + 1));
        reject(() -> Wire.write(new DataOutputStream(new ByteArrayOutputStream()), original, 121000));
        reject(() -> Wire.write(new DataOutputStream(new ByteArrayOutputStream()), original, 999));
        reject(() -> Wire.read(new DataInputStream(new ByteArrayInputStream(Arrays.copyOf(encoded, encoded.length - 1))), 2000));
        encoded[0] = 0;
        reject(() -> Wire.read(new DataInputStream(new ByteArrayInputStream(encoded)), 2000));
        ByteArrayOutputStream invalidText = new ByteArrayOutputStream();
        Wire.write(new DataOutputStream(invalidText), new Wire.Item(1, new byte[] { (byte) 0xff }, 0), 1);
        reject(() -> Wire.read(new DataInputStream(new ByteArrayInputStream(invalidText.toByteArray())), 1));
        for (long expires : new long[] { System.currentTimeMillis() - 1, System.currentTimeMillis() + Wire.MAX_AGE_MS + 70000 }) {
            byte[] invalidExpiry = memory.toByteArray();
            java.nio.ByteBuffer.wrap(invalidExpiry).putLong(25, expires);
            reject(() -> Wire.read(new DataInputStream(new ByteArrayInputStream(invalidExpiry)), 2000));
        }
        ByteArrayOutputStream delayed = new ByteArrayOutputStream();
        Wire.write(new DataOutputStream(delayed), new Wire.Item(1, text, 0), Wire.MAX_AGE_MS - 20);
        Thread.sleep(40);
        reject(() -> Wire.read(new DataInputStream(new ByteArrayInputStream(delayed.toByteArray())), Wire.MAX_AGE_MS - 20));
        if (!Wire.readHosts(new DataInputStream(new ByteArrayInputStream(new byte[] { 2, 10, 0, 0, 1, (byte) 192, (byte) 168, 1, 4 }))).equals("10.0.0.1,192.168.1.4")) throw new AssertionError("Address hints changed");
        if (!Wire.readHosts(new DataInputStream(new ByteArrayInputStream(new byte[] { 0 }))).isEmpty()) throw new AssertionError("Empty address list changed");
        for (byte[] invalid : new byte[][] { { 5 }, { 1, 10, 0 }, { 1, 127, 0, 0, 1 }, { 1, 0, 0, 0, 0 }, { 1, (byte) 224, 0, 0, 1 } }) {
            reject(() -> Wire.readHosts(new DataInputStream(new ByteArrayInputStream(invalid))));
        }
        ByteArrayOutputStream control = new ByteArrayOutputStream();
        byte[] setup = "{\"op\":\"identity\",\"request\":\"0123456789abcdef0123456789abcdef\"}".getBytes(StandardCharsets.UTF_8);
        Wire.writeControl(new DataOutputStream(control), setup);
        DataInputStream controlInput = new DataInputStream(new ByteArrayInputStream(control.toByteArray()));
        if (controlInput.readInt() != Wire.PEER || !Arrays.equals(Wire.readControl(controlInput), setup)) throw new AssertionError("Peer setup message changed");
        reject(() -> Wire.writeControl(new DataOutputStream(new ByteArrayOutputStream()), new byte[Wire.MAX_CONTROL + 1]));
        for (int length : new int[] { 0, -1, Wire.MAX_CONTROL + 1 }) {
            ByteArrayOutputStream invalid = new ByteArrayOutputStream();
            new DataOutputStream(invalid).writeInt(length);
            reject(() -> Wire.readControl(new DataInputStream(new ByteArrayInputStream(invalid.toByteArray()))));
        }
        for (String secret : new String[] { "password: example-secret", "123456", "https://example.com/?access_token=private", "MixedCase123!", "-----BEGIN PRIVATE KEY-----" }) {
            if (!Privacy.blockedText(secret)) throw new AssertionError("Sensitive pattern accepted");
        }
        for (String ordinary : new String[] { "hello world", "https://example.com/alpha", "नमस्ते 🌍" }) {
            if (Privacy.blockedText(ordinary)) throw new AssertionError("Ordinary text blocked");
        }
        if (!Privacy.blockedSource("com.x8bit.bitwarden") || Privacy.blockedSource("com.android.chrome")) throw new AssertionError("Source filter failed");
        System.out.println("Java wire checks passed: Unicode, limits, expiry, malformed/truncated frames, bounded peer setup messages");
    }
}
