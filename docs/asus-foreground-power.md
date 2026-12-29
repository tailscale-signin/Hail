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
changes are preserved where detectable. Restoration requires an
authorized Shizuku session; pending recovery is reported if unavailable.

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

## Chargers, X Mode and system updates

Android turns Battery Saver off on any charger and ignores requests until the
charger is removed. Hail does not request it while charging. It still requests
Ultra Durable, and requests Battery Saver again after unplugging if the app is
still open. A manual Battery Saver request is sticky in Android and would return
by itself after the next charge or reboot, so Hail clears `low_power_sticky` for
the requests it makes. If a charger event moves the ASUS selectors back to
Dynamic, Hail requests Ultra Durable once more. A later change to Dynamic is
treated as manual.

Hail keeps its recovery record while X Mode is selected, because ASUS can return
to the profile that preceded X Mode. When X Mode ends, Hail restores Dynamic or
resumes the policy. Choosing Ultra Durable by hand directly after X Mode is
indistinguishable from that return, so Hail restores Dynamic once.

Selecting another complete profile, such as Advanced, releases the recovery
record and leaves that profile unchanged. After a system update, Android's
refresh-rate limits and Battery Saver are still restored. The ASUS selectors are
not written on unknown firmware; choose Dynamic in ASUS settings if needed.

## Privileged commands

Each Shizuku command starts and stops a process. Both selectors are read, checked
and written in one script, and so are both refresh-rate limits. Entering a marked
app takes about 9 commands. Holding confirmed settings takes 2 per minute,
because settings observers report changes immediately.

## Following Android Battery Saver

The Follow Android Battery Saver switch is enabled by default. It requests
Ultra Durable when Android saving is externally enabled, subject to the same
firmware, Shizuku and Dynamic baseline checks. Global saving and selected-app
policies remain independently configurable. A Hail-owned Android setting
cannot sustain the follow policy after its original trigger ends. Manual X Mode
takes priority. An external selector change is respected for the current policy
generation. Transient activation failures receive one delayed retry.

The standard JSONL export includes an asusPower snapshot and bounded trace.
Follow needs a running process. Hail stays active in the background only while an
app is marked or global saving is on, and Android holds back background jobs while
Battery Saver is on. The ASUS tab links to the battery optimization list when
Hail is still optimized.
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
