package com.winclipsync;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.net.Uri;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

final class Settings {
    private static final String[] FIELDS = { "id", "secret", "pin", "hosts" };
    private static final String[] PEER_FIELDS = { "id", "secret", "pin", "hosts", "bluetooth" };
    private static long pairUntil;
    static synchronized void allowSetup() { pairUntil = android.os.SystemClock.elapsedRealtime() + 60000; }
    static synchronized long setupWindow() {
        long remaining = pairUntil - android.os.SystemClock.elapsedRealtime();
        return remaining > 0 && remaining <= 60000 ? pairUntil : 0;
    }
    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("winclipsync", Context.MODE_PRIVATE);
    }

    static Uri screenshotFolder(Context context) {
        for (UriPermission permission : context.getContentResolver().getPersistedUriPermissions())
            if (permission.isReadPermission() && ScreenshotWatcher.validTree(permission.getUri())) return permission.getUri();
        return null;
    }

    static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias("winclipsync.settings")) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder("winclipsync.settings", KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            generator.generateKey();
        }
        return (SecretKey) store.getKey("winclipsync.settings", null);
    }

    private static JSONObject read(Context context, String name, String[] fields) throws Exception {
        String saved = prefs(context).getString(name, "");
        if (saved.isEmpty()) return null;
        String[] parts = saved.split(":", -1);
        if (parts.length != 2) throw new IllegalStateException("Invalid saved credentials");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
        return new JSONObject(new JSONObject(new String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.UTF_8)), fields);
    }

    static JSONObject load(Context context) throws Exception { return read(context, "credentials", FIELDS); }
    static JSONObject loadPeer(Context context) throws Exception {
        JSONObject peer = read(context, "peer", PEER_FIELDS);
        if (peer != null) validatePeer(peer);
        return peer;
    }

    private static void validate(JSONObject config) throws Exception {
        if (!config.getString("id").matches("[a-f0-9]{32}") || Base64.decode(config.getString("secret"), Base64.NO_WRAP).length != 32
                || !config.getString("pin").matches("[A-Fa-f0-9]{64}")) throw new IllegalArgumentException("Invalid pairing");
        Wire.hosts(config.getString("hosts"));
    }
    private static void validatePeer(JSONObject peer) throws Exception {
        validate(peer);
        String bluetooth = peer.getString("bluetooth");
        if (!peer.getString("id").equalsIgnoreCase(peer.getString("pin").substring(0, 32))
                || !bluetooth.isEmpty() && !bluetooth.matches("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}")) throw new IllegalArgumentException("Invalid Android peer");
    }
    private static String encrypt(JSONObject config) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] encrypted = cipher.doFinal(config.toString().getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":" + Base64.encodeToString(encrypted, Base64.NO_WRAP);
    }
    static synchronized void commitSetup(Context context, JSONObject envelope, boolean androidPeer, long window) throws Exception {
        JSONObject config = new JSONObject(envelope.getJSONObject("config"), androidPeer ? PEER_FIELDS : FIELDS);
        SharedPreferences.Editor editor = prefs(context).edit();
        if (androidPeer) {
            validatePeer(config);
            JSONObject pc = load(context);
            if (pc == null || !pc.getString("id").equals(envelope.getString("pcId"))
                    || !pc.getString("pin").equalsIgnoreCase(envelope.getString("pcPin"))) throw new IllegalArgumentException("PC pairing changed");
            if (config.getString("id").equals(PeerIdentity.id()) || java.security.MessageDigest.isEqual(Base64.decode(config.getString("secret"), Base64.NO_WRAP), Base64.decode(pc.getString("secret"), Base64.NO_WRAP)))
                throw new IllegalArgumentException("Independent Android peer required");
            String hosts = envelope.getString("pcHosts");
            if (hosts.isEmpty()) throw new IllegalArgumentException("PC address required");
            Wire.hosts(hosts);
            pc.put("hosts", hosts);
            editor.putString("peer", encrypt(config)).putString("credentials", encrypt(pc));
        } else {
            validate(config);
            if (config.getString("hosts").isEmpty()) throw new IllegalArgumentException("PC address required");
            editor.putString("credentials", encrypt(config)).putBoolean("enabled", false);
        }
        if (window == 0 || window != setupWindow()) throw new SecurityException("USB setup window closed");
        if (!editor.commit()) throw new IllegalStateException("Could not save pairing");
        pairUntil = 0;
    }
}
