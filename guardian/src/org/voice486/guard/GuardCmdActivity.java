package org.voice486.guard;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Invisible trampoline activity. The 486 app starts this (foreground app -> activity start is
 * allowed), then this activity starts GuardService (starting FGS is allowed from a visible
 * activity, whereas AutoLaunch / background-FGS rules block direct cross-package service starts).
 */
public class GuardCmdActivity extends Activity {
    static void trace(android.content.Context c, String s) {
        try {
            File f = new File(c.getFilesDir(), "trace.log");
            FileOutputStream o = new FileOutputStream(f, true);
            o.write((System.currentTimeMillis() + " " + s + "\n").getBytes(StandardCharsets.UTF_8));
            o.close();
            if (f.length() > 20000) f.delete();
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String a = getIntent() == null ? null : getIntent().getAction();
        if (a == null) a = "org.voice486.guard.action.STATUS";
        trace(this, "activity onCreate action=" + a);
        try {
            Intent s = new Intent(a);
            s.setClassName(getPackageName(), GuardService.class.getName());
            if (a.endsWith("TAKEOVER_OFF") || a.endsWith("STOP")) {
                startService(s);
                trace(this, "startService ok");
            } else {
                startForegroundService(s);
                trace(this, "startForegroundService ok");
            }
        } catch (Throwable t) {
            trace(this, "start FAILED " + t.getClass().getSimpleName() + " " + t.getMessage());
        }
        finish();
        overridePendingTransition(0, 0);
    }
}