package org.voice486.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Listens for the system power-long-press signal (when takeover is armed) and internal wake events. */
public class WakeReceiver extends BroadcastReceiver {
    private static long lastLaunch = 0;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        String src = null;
        if ("event_Home_Longpressed".equals(action)) {
            String type = intent.getStringExtra("type");
            if (type == null || "power_key".equals(type)) src = "power";
        }
        if (src == null) return;
        // Only take over when guardian reports takeover armed (root active). Otherwise native handles it.
        if (!Store.takeoverArmed(context)) return;
        long now = System.currentTimeMillis();
        if (now - lastLaunch < 700) return;
        lastLaunch = now;
        try {
            Intent wi = new Intent(context, WakeActivity.class);
            wi.putExtra("src", src);
            wi.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            context.startActivity(wi);
        } catch (Throwable ignored) {
        }
    }
}