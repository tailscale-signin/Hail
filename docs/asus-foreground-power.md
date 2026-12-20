# ASUS foreground battery management

Mark an app for Battery Saver in Hail. When it becomes foreground, Hail
requests Android Battery Saver and the lowest refresh mode exposed by the
display at its current resolution. This is a display refresh-rate limit,
not a guarantee of the app's rendered FPS or a hardware LTPO floor.

On the captured AI2501 Android 16 firmware, the ASUS adapter requests
Ultra Durable using the paired system selectors. Dynamic is the baseline
for Hail-owned transitions. Manually selected X Mode takes priority. Hail
restores its recorded Android, display and ASUS values when the app leaves
the foreground, the screen locks, or the policy is disabled. External
changes are preserved where detectable. Restoration requires the same
authorized Shizuku identity; pending recovery is reported if unavailable.

The selector adapter is limited to the captured firmware and checks both
selectors and the game flag. Selector readback does not establish actual
power savings. Use the optional native test and inspect Armoury Crate to
verify the physical profile. Android may refuse Battery Saver while
charging. OEM firmware may ignore refresh-rate settings. Other firmware
retains Android controls without automatic ASUS selector writes.

For a physical test, select Dynamic in ASUS settings, open a marked app,
check Android Battery Saver and the reported display mode, then return
home and inspect Dynamic and the original settings. Repeat with X Mode
manually enabled and confirm Hail leaves it alone. Copy Hail's ASUS
diagnostics if any step fails.

## Following Android Battery Saver

The Follow Android Battery Saver switch is enabled by default. It requests
Ultra Durable when Android saving is externally enabled, subject to the same
firmware, Shizuku and Dynamic baseline checks. Global saving and selected-app
policies remain independently configurable. A Hail-owned Android setting
cannot sustain the follow policy after its original trigger ends. Manual X Mode
takes priority. An external selector change is respected for the current policy
generation. Transient activation failures receive one delayed retry.

The standard JSONL export includes an asusPower snapshot and bounded trace.
The Home badge is dim for a saved policy and bright when the foreground app's
Ultra Durable selectors are confirmed. Selector confirmation does not measure
hardware power savings.

## Mark one or more apps

On Home or Apps, long-press an eligible app and choose **Add to Battery Saver**
or **Remove from Battery Saver**. On Home, enter multiselect, choose the apps
and tap **Battery Saver** in the toolbar or long-press a selected app. In Apps,
**Battery Saver for visible checked apps** uses the current filtered list.
Check the counts in the dialog. **Add** marks only the unmarked apps and
**Remove** unmarks only the marked ones. Existing pauses survive an Add.
Neither action changes the Home list or freezes apps.

Hail saves the selection without Shizuku. An authorized owner-user Shizuku
session is required to apply or restore settings. The ASUS console shows the
last marked app's result for this Hail session, separately from the current
mode. Check this after returning to Hail, when the live mode may already be
back to Dynamic. Automatic ASUS mode must be enabled. The native adapter is
limited to the captured AI2501 build 36.0810.1810.96. The global and Follow
Android switches can both be off for per-app activation.

A Hail launch wakes the foreground probe. Only an observed foreground app
with matching installation identity can trigger its policy. A busy or timed-out
probe gets two quick retries. Three consecutive failures release app-owned
settings. A confirmed exit, lock or disconnection invalidates focus immediately.
The runtime requests Android saving and checks the ASUS selectors before
applying display limits. A separate worker handles background restrictions.

## Device regression checks

1. Start in Dynamic with global saving off and Android Battery Saver off.
   Mark one app, select it together with a second app, then Add. Reopen Hail
   and verify both marks, including after restarting the process.
2. Open each app from Home and the system launcher. Check the notification
   and the native profile. Return to an unmarked app and verify restoration.
   Check the last result in the ASUS console.
3. Pause an app from its notification. Add a mixed group containing it and
   verify it stays paused. Remove the group and confirm unrelated marks,
   Home entries and manual background restrictions remain unchanged.
4. Repeat with manual X Mode, with automatic ASUS mode off, and with
   Shizuku disconnected. Check that a saved mark never implies confirmation.
   Reconnect and verify recovery. Lock the screen during a transition and
   verify Hail restores only the settings it owns.
