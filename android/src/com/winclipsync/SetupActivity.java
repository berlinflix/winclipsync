package com.winclipsync;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;

public final class SetupActivity extends Activity {
    private static final int SCREENSHOTS = 2;
    private TextView status;
    private Switch screenshots;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (24 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);
        TextView title = new TextView(this);
        title.setText("WinClipSync");
        title.setTextSize(24);
        layout.addView(title);
        TextView explanation = new TextView(this);
        explanation.setText("To pair with your PC, connect it by USB, tap Allow setup below, then choose Pair USB device in the PC tray. To link two Android devices already paired with that PC, tap Allow setup on both, then choose Pair Android devices in the PC tray; no cable is needed. After Android restarts, use USB recovery for background clipboard access.\n\nPause before copying private material. Unmarked secrets can still sync.");
        layout.addView(explanation);
        status = new TextView(this);
        status.setPadding(0, padding, 0, padding);
        layout.addView(status);
        Button pair = new Button(this);
        pair.setText("Allow setup for 60 seconds");
        pair.setOnClickListener(view -> {
            Settings.allowSetup();
            status.setText("Setup allowed for 60 seconds. Finish it on your trusted PC.");
        });
        layout.addView(pair);
        Button start = new Button(this);
        start.setText("Enable background sync");
        start.setOnClickListener(view -> requestStart());
        layout.addView(start);
        Button stop = new Button(this);
        stop.setText("Pause");
        stop.setOnClickListener(view -> {
            Settings.prefs(this).edit().putBoolean("enabled", false).apply();
            SyncService service = SyncService.active;
            if (service != null) service.setPaused(true);
            refresh();
        });
        layout.addView(stop);
        screenshots = new Switch(this);
        screenshots.setText("Automatic screenshots");
        screenshots.setMinHeight(48 * padding / 24);
        screenshots.setOnClickListener(view -> changeScreenshotAccess());
        layout.addView(screenshots);
        TextView folderNote = new TextView(this);
        folderNote.setText("Select your Screenshots folder to sync new captures while unlocked. Android grants read access to the folder tree. Private screenshots can sync.");
        layout.addView(folderNote);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(layout);
        // Android 15+ draws apps edge to edge: keep the content clear of the status and navigation bars.
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        setContentView(scroll);
    }

    private void changeScreenshotAccess() {
        Uri folder = Settings.screenshotFolder(this);
        if (screenshots.isChecked()) {
            screenshots.setChecked(false);
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                            "com.android.externalstorage.documents", "primary:Pictures/Screenshots"));
            try { startActivityForResult(picker, SCREENSHOTS); }
            catch (android.content.ActivityNotFoundException failure) { message("Android's folder picker is unavailable."); }
        } else if (folder != null) {
            SyncService service = SyncService.active;
            if (service != null) service.stopScreenshots();
            try {
                getContentResolver().releasePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                message("Automatic screenshots off.");
            } catch (SecurityException failure) {
                if (Settings.screenshotFolder(this) != null) {
                    screenshots.setChecked(true);
                    if (service != null) service.startScreenshots();
                    message("Could not release folder access.");
                }
            }
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SCREENSHOTS || result != RESULT_OK || data == null) return;
        Uri folder = data.getData();
        try {
            if (!ScreenshotWatcher.validTree(folder)) throw new IllegalArgumentException("Invalid screenshot folder");
            revokeUriPermission(folder, Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            getContentResolver().takePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            SyncService service = SyncService.active;
            if (service != null) service.startScreenshots();
            message("Automatic screenshots on.");
        } catch (IllegalArgumentException | SecurityException failure) {
            message("Choose the Screenshots folder on this device.");
        } finally {
            // The picker can grant temporary write access to its caller. Finish that activity to drop it.
            finish();
            startActivity(new Intent(this, SetupActivity.class));
        }
    }

    private void message(String text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }

    @Override public void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        screenshots.setChecked(Settings.screenshotFolder(this) != null);
        try {
            status.setText(Settings.load(this) == null ? "Not paired." : Settings.prefs(this).getBoolean("enabled", false)
                    ? "Background sync enabled. You can close this screen." : "Paused.");
        } catch (Exception failure) {
            status.setText("Saved pairing could not be read. Pair again over USB.");
        }
    }

    private void requestStart() {
        ArrayList<String> required = new ArrayList<>();
        required.add(Manifest.permission.POST_NOTIFICATIONS);
        required.add(Manifest.permission.BLUETOOTH_CONNECT);
        required.removeIf(permission -> checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED);
        if (!required.isEmpty()) requestPermissions(required.toArray(new String[0]), 1);
        else enable();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        enable();
    }

    private void enable() {
        try {
            if (Settings.load(this) == null) {
                status.setText("Pair over USB first.");
                return;
            }
            Settings.prefs(this).edit().putBoolean("enabled", true).apply();
            startForegroundService(new Intent(this, SyncService.class));
            refresh();
        } catch (Exception failure) {
            status.setText("Could not start. Check pairing and permissions.");
        }
    }
}
