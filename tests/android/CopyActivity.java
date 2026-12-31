package com.winclipsync.fixture;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.net.Uri;
import android.os.PersistableBundle;
import java.io.File;
import java.io.FileOutputStream;

public final class CopyActivity extends Activity {
    static final String TEXT = "WinClipSync Android background test नमस्ते 🌍";
    static String request;
    static boolean baselineReady;
    private String command;
    private TextView text;

    private void report(String code) {
        text.setText(code.replace('_', ' '));
        getSharedPreferences("fixture", MODE_PRIVATE).edit().putString("result", code).apply();
    }
    private File imageFile() { return new File(new File(getCacheDir(), "clipboard"), "11111111111111111111111111111111.png"); }
    private void prepareImage() throws Exception {
        File image = imageFile();
        if (!image.getParentFile().isDirectory() && !image.getParentFile().mkdirs()) throw new java.io.IOException("Fixture cache unavailable");
        try (java.io.InputStream source = getAssets().open("sample.png"); FileOutputStream output = new FileOutputStream(image)) {
            byte[] bytes = new byte[8192];
            int count;
            while ((count = source.read(bytes)) != -1) output.write(bytes, 0, count);
        }
        if (image.length() == 0) throw new java.io.IOException("Fixture PNG unavailable");
    }
    private void copyText() {
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("test", TEXT));
        baselineReady = true;
    }
    private void copySensitive() {
        ClipData clip = ClipData.newPlainText("test", "This flagged text must not leave Android");
        PersistableBundle flags = new PersistableBundle();
        flags.putBoolean("android.content.extra.IS_SENSITIVE", true);
        clip.getDescription().setExtras(flags);
        getSystemService(ClipboardManager.class).setPrimaryClip(clip);
        baselineReady = true;
    }
    private void copyImage() throws Exception {
        prepareImage();
        ClipData clip = new ClipData("image", new String[] { "image/jpeg", "text/plain" },
                new ClipData.Item("https://example.com/image", null, null, Uri.parse("content://com.winclipsync.fixture.images/" + imageFile().getName())));
        getSystemService(ClipboardManager.class).setPrimaryClip(clip);
        baselineReady = true;
    }
    private ClipData current() {
        if (!baselineReady) throw new IllegalStateException("Synthetic baseline required");
        return getSystemService(ClipboardManager.class).getPrimaryClip();
    }
    private boolean matchesText(ClipData clip, String expected) {
        return clip != null && clip.getItemCount() == 1 && clip.getItemAt(0).getText() != null && expected.contentEquals(clip.getItemAt(0).getText());
    }
    private String checkImage(ClipData clip) throws Exception {
        if (clip == null || clip.getItemCount() != 1 || clip.getItemAt(0).getUri() == null) return "IMAGE_NOT_RECEIVED";
        Uri uri = clip.getItemAt(0).getUri();
        if (!"content".equals(uri.getScheme()) || !"com.winclipsync.images".equals(uri.getAuthority())) return "IMAGE_NOT_RECEIVED";
        try (java.io.InputStream incoming = new java.io.BufferedInputStream(getContentResolver().openInputStream(uri));
             java.io.InputStream original = new java.io.BufferedInputStream(new java.io.FileInputStream(imageFile()))) {
            int value;
            while ((value = original.read()) != -1) if (incoming.read() != value) return "IMAGE_MISMATCH";
            return incoming.read() == -1 ? "IMAGE_OK" : "IMAGE_MISMATCH";
        }
    }
    private void receiveCommand() {
        if (!"com.winclipsync.fixture.COMMAND".equals(getIntent().getAction())) return;
        command = null;
        request = null;
        String incoming = getIntent().getStringExtra("request");
        if (incoming == null || incoming.length() != 32 || !incoming.matches("[a-f0-9]{32}")) { report("INVALID_REQUEST"); return; }
        request = incoming;
        command = getIntent().getStringExtra("command");
        report("PENDING");
        getWindow().getDecorView().post(this::executeCommand);
    }
    private void executeCommand() {
        if (!hasWindowFocus() || command == null) return;
        String action = command;
        command = null;
        if ("CHECK_PEER_TLS".equals(action)) {
            String operation = request;
            new Thread(() -> {
                String result;
                try { com.winclipsync.PeerLoopback.run(this); result = "PEER_TLS_OK"; }
                catch (Exception failure) {
                    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                        StackTraceElement[] trace = cause.getStackTrace();
                        android.util.Log.w("WinClipSyncPeerFixture", cause.getClass().getSimpleName() + (trace.length == 0 ? "" : " at " + trace[0]));
                        if (cause instanceof javax.net.ssl.SSLException && cause.getMessage() != null) {
                            java.util.regex.Matcher reason = java.util.regex.Pattern.compile("error:[0-9a-fA-F]+:[A-Za-z_ ]+:[A-Za-z_ ]+:([A-Z_0-9]+)").matcher(cause.getMessage());
                            if (reason.find()) android.util.Log.w("WinClipSyncPeerFixture", "TLS reason " + reason.group(1));
                        }
                    }
                    result = "PEER_TLS_FAILED";
                }
                String finished = result;
                runOnUiThread(() -> { if (operation.equals(request)) report(finished); });
            }, "fixture-peer-tls").start();
            return;
        }
        try {
            if ("BASELINE".equals(action)) { prepareImage(); copySensitive(); report("BASELINE_OK"); }
            else if ("COPY_TEXT".equals(action)) { copyText(); report("COPY_TEXT_OK"); }
            else if ("COPY_IMAGE".equals(action)) { copyImage(); report("COPY_IMAGE_OK"); }
            else if (!baselineReady) report("BASELINE_REQUIRED");
            else if ("CHECK_TEXT".equals(action)) report(matchesText(current(), TEXT) ? "TEXT_OK" : "TEXT_MISMATCH");
            else if ("CHECK_IMAGE".equals(action)) report(checkImage(current()));
            else report("UNKNOWN_COMMAND");
        } catch (Exception failure) { report("COMMAND_FAILED"); }
    }
    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); setIntent(intent); receiveCommand(); }
    @Override public void onWindowFocusChanged(boolean focused) { super.onWindowFocusChanged(focused); if (focused) getWindow().getDecorView().post(this::executeCommand); }
    @Override protected void onStop() { baselineReady = false; super.onStop(); }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        text = new TextView(this);
        text.setText("Separate-app clipboard test");
        try {
            getContentResolver().call(Uri.parse("content://com.winclipsync.bridge"), "status", null, null);
            throw new IllegalStateException("Another app accessed the private clipboard bridge");
        } catch (SecurityException expected) { }
        layout.addView(text);
        Button copy = new Button(this);
        copy.setText("Copy test text");
        copy.setOnClickListener(view -> { copyText(); report("COPY_TEXT_OK"); });
        layout.addView(copy);
        Button image = new Button(this);
        image.setText("Copy test image");
        image.setOnClickListener(view -> {
            try {
                copyImage(); report("COPY_IMAGE_OK");
            } catch (Exception failure) { report("IMAGE_COPY_FAILED"); }
        });
        layout.addView(image);
        Button sensitive = new Button(this);
        sensitive.setText("Copy sensitive test");
        sensitive.setOnClickListener(view -> { copySensitive(); report("SENSITIVE_COPY_OK"); });
        layout.addView(sensitive);
        Button stale = new Button(this);
        stale.setText("Check stale copy blocked");
        stale.setOnClickListener(view -> {
            ClipData clip = getSystemService(ClipboardManager.class).getPrimaryClip();
            report(matchesText(clip, TEXT) ? "STALE_COPY_BLOCKED" : "STALE_COPY_OVERWROTE_LOCAL");
        });
        layout.addView(stale);
        Button check = new Button(this);
        check.setText("Check received clipboard");
        check.setOnClickListener(view -> {
            try {
                ClipData clip = getSystemService(ClipboardManager.class).getPrimaryClip();
                if (clip != null && clip.getItemCount() == 1 && clip.getItemAt(0).getText() != null)
                    report(matchesText(clip, "WinClipSync PC to Android test") ? "TEXT_OK" : "TEXT_MISMATCH");
                else report(checkImage(clip));
            } catch (Exception failure) { report("PASTE_FAILED"); }
        });
        layout.addView(check);
        // Android 15+ draws apps edge to edge; without this the first button sits under the status bar and misses taps.
        layout.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        setContentView(layout);
        receiveCommand();
    }
}
