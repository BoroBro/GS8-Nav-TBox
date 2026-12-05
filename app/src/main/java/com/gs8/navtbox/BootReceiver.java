package com.gs8.navtbox;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

/** Автозапуск моста после включения ГУ/бокса. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        SharedPreferences p = ctx.getSharedPreferences(BridgeService.PREFS, Context.MODE_PRIVATE);
        boolean src  = p.getBoolean(BridgeService.K_SRC, false);
        boolean sink = p.getBoolean(BridgeService.K_SINK, false);
        boolean ovl  = p.getBoolean(BridgeService.K_OVERLAY, false);
        if (!src && !sink && !ovl) return;
        Intent svc = new Intent(ctx, BridgeService.class);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(svc);
            else ctx.startService(svc);
        } catch (Exception ignore) {}
    }
}
