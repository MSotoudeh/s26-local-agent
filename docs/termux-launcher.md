# Optional Termux launcher

The Android agent accepts the exact shell request `ir-termux telegram-status`
for a read-only health check. Version 0.3.3 replaces the pilot launcher with
one process per request. There is no HTTP listener. Telegram actions arrive
in a dedicated WebSocket packet, outside the shell outbox. Results are
returned on that socket only. The Android service invokes Bash with a fixed
file in the private Termux home and sends the JSON request via stdin.
Never interpolate text into a shell command. Keep verbose Termux logging off.

The owner provisions [the launcher](../scripts/termux-telegram/telegram-rpc)
as ~/.project-ir/telegram-rpc and [the client](../scripts/termux-telegram/telegram_rpc.py)
in ~/.ir-telethon-1221 with an isolated venv and Telethon 1.46.0. Use private
directories and a separate authorized session. The client expects secrets/app.json
with api_id and api_hash and secrets/phone.session there. Never copy or commit
live files. Use local interactive enrollment. Keep access restricted to the
Termux UID. Run python -B scripts/termux-telegram/test_rpc.py with the same
Telethon version for synthetic coverage.

The permission is optional. The Android permission grants the app broad
command execution in Termux. The launcher restricts this build to one fixed
script. Review the phone's other holders of this permission before enabling
external apps. Follow the [Termux intent requirements](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent).
Use **Allow Termux launcher** in the agent to request the Android permission.
This only requests permission after a user action.

Check for TERMUX_PERMISSION_REQUIRED before granting. READY requires a fresh
get_me from a personal account. Check again with the screen locked. Keep the
same operation_id to inspect a write receipt after a timeout. Never replay a
write automatically. Test first with synthetic data.

Revoke the permission in Android app settings to prevent further launches.
Stop running jobs separately. Restore the prior Termux external apps setting
if it was changed for this purpose, then reload settings. No Telegram login,
session, Python runtime or service is bundled with this APK.

## Version 0.3.4 candidate

The settings screen displays the Termux permission and the outcome of an explicit Telegram status check alongside the existing agent state. The private client supports me, contact lookup, per-chat message search, unread dialog counts, and unread incoming messages. These are bounded read operations, preserve unread markers, and do not expose credentials. Deploy the private client before enabling the additional Hub actions. The owner deferred reboot and network interruption testing.
