package io.projectir.mobile;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import org.json.JSONException;
import org.json.JSONObject;

/** No caller-supplied path, arguments, script, environment or stdin. */
final class TermuxLauncher {
    static final String PERMISSION = "com.termux.permission.RUN_COMMAND";
    static final String COMMAND = "ir-termux telegram-start";
    private static final String HOME = "/data/data/com.termux/files/home";

    static JSONObject request(Context app) throws JSONException {
        if (app.checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            return result(77, "TERMUX_PERMISSION_REQUIRED");
        }
        Intent request = new Intent("com.termux.RUN_COMMAND")
                .setClassName("com.termux", "com.termux.app.RunCommandService")
                .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS",
                        new String[]{HOME + "/.project-ir/telegram-start"})
                .putExtra("com.termux.RUN_COMMAND_WORKDIR", HOME)
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true);
        try {
            if (app.startForegroundService(request) == null) {
                return result(69, "TERMUX_UNAVAILABLE");
            }
        } catch (IllegalStateException | SecurityException ex) {
            return result(77, "TERMUX_LAUNCH_DENIED");
        }
        // Android accepted the intent. Only a separate health check can establish readiness.
        return result(0, "TERMUX_START_REQUESTED");
    }

    private static JSONObject result(int code, String status) throws JSONException {
        return new JSONObject().put("exit_code", code).put("timed_out", false)
                .put("stdout", code == 0 ? status : "").put("stderr", code == 0 ? "" : status);
    }
}
