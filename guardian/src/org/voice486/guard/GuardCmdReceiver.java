package org.voice486.guard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Broadcast entry point for the 486 main app (which cannot startService() into this package
 * because MyOS AutoLaunch blocks cross-package service starts).
 * Protected by the signature-level CONTROL permission.
 */
public class GuardCmdReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        GuardCmdActivity.trace(context, "receiver action=" + intent.getAction());
        String a = intent.getAction();
        if (a == null) a = "org.voice486.guard.action.STATUS";
        Intent s = new Intent(a);
        s.setClassName(context.getPackageName(), GuardService.class.getName());
        try {
            if (a.endsWith("TAKEOVER_OFF") || a.endsWith("STOP")) {
                context.startService(s);
            } else {
                context.startForegroundService(s);
            }
        } catch (Throwable ignored) {
        }
    }
}