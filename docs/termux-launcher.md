# Optional Termux launcher

The Android agent accepts the exact shell request `ir-termux telegram-start`.
This is a reserved local_exec command, available to callers with shell access
on this device. It asks Termux to run bash with one fixed argument,
`~/.project-ir/telegram-start`, in the Termux home directory. Only the owner
should provision that file, inside the private Termux directory. Do not put
scripts on shared storage or pass parameters, secrets, or message bodies.

The permission is optional. The Android permission grants the app broad
command execution in Termux. The launcher restricts this build to one fixed
script. Review the phone's other holders of this permission before enabling
external apps. Follow the [Termux intent requirements](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent).
Use **Allow Termux launcher** in the agent to request the Android permission.
This only requests permission after a user action.

Check that a call before granting returns exit 77. A grant permits a launch
request, with exit 0 and TERMUX_START_REQUESTED indicating Android dispatch.
Termux can still reject the request or the script can fail. Check the service
independently, including a fresh challenge with the screen locked. Do not
replay writes after an uncertain result. Test first with synthetic data.

Revoke the permission in Android app settings to prevent further launches.
Stop running jobs separately. Restore the prior Termux external apps setting
if it was changed for this purpose, then reload settings. No Telegram login,
session, Python runtime or service is bundled with this APK.
