package com.uniecosystem;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (Settings.prefs(context).getBoolean("enabled", false)) {
            try { context.startForegroundService(new Intent(context, SyncService.class)); }
            catch (RuntimeException failure) { Settings.prefs(context).edit().putBoolean("startFailed", true).apply(); }
        }
    }
}
