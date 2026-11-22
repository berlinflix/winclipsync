package com.uniecosystem.fixture;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class ResultReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (CopyActivity.request == null) { setResultCode(0); setResultData("NONE:NOT_READY"); return; }
        String code = context.getSharedPreferences("fixture", Context.MODE_PRIVATE).getString("result", "NOT_READY");
        setResultCode(1);
        setResultData(CopyActivity.request + ":" + code);
    }
}
