package io.projectir.mobile;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** One ephemeral callback per private Termux invocation. Never log the payload. */
public final class TelegramResult extends BroadcastReceiver {
    static final String PERMISSION = "com.termux.permission.RUN_COMMAND";
    private static final String HOME = "/data/data/com.termux/files/home";
    private static final ConcurrentHashMap<String, CompletableFuture<JSONObject>> results =
            new ConcurrentHashMap<>();

    @Override public void onReceive(Context context, Intent intent) {
        String key = intent.getDataString();
        if (key == null) return;
        CompletableFuture<JSONObject> f = results.remove(key);
        if (f == null) return;
        try {
            Bundle b = intent.getBundleExtra("result");
            if (b == null || b.getInt("exitCode", -1) != 0) throw new IllegalStateException();
            String out = b.getString("stdout", "");
            if (out.length() > 56000) throw new IllegalStateException();
            JSONObject value = new JSONObject(out);
            if (!value.has("status")) throw new IllegalStateException();
            f.complete(value);
        } catch (Exception e) {
            f.complete(status("OUTCOME_UNKNOWN"));
        }
    }

    static JSONObject status(String s) {
        try { return new JSONObject().put("status", s); }
        catch (Exception impossible) { throw new IllegalStateException(); }
    }

    static JSONObject call(Context app, JSONObject data) {
        if (app.checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED)
            return status("TERMUX_PERMISSION_REQUIRED");
        if (data == null || data.toString().length() > 24000) return status("INVALID_REQUEST");
        String key = "ir-telegram://result/" + UUID.randomUUID();
        Intent callback = new Intent(app, TelegramResult.class).setData(Uri.parse(key));
        PendingIntent pi = PendingIntent.getBroadcast(app, 0, callback,
                PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_MUTABLE);
        CompletableFuture<JSONObject> f = new CompletableFuture<>();
        results.put(key, f);
        try {
            Intent run = new Intent("com.termux.RUN_COMMAND")
                    .setClassName("com.termux", "com.termux.app.RunCommandService")
                    .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
                    .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{HOME + "/.project-ir/telegram-rpc"})
                    .putExtra("com.termux.RUN_COMMAND_WORKDIR", HOME)
                    .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                    .putExtra("com.termux.RUN_COMMAND_STDIN", data.toString() + "\n")
                    .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi);
            if (app.startForegroundService(run) == null) return status("TERMUX_UNAVAILABLE");
            return f.get(23, TimeUnit.SECONDS);
        } catch (Exception e) {
            return status("OUTCOME_UNKNOWN");
        } finally {
            results.remove(key);
            pi.cancel();
        }
    }
}
