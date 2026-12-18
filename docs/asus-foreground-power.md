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
