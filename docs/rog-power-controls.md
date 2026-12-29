# ASUS ROG power controls

The ASUS ROG tab now includes a Power & performance modes panel. Use native System modes for X Mode, Dynamic, Ultra Durable and firmware-dependent variants. The panel captures read-only, scalar OEM settings for each selected native mode and exports differences. The paired-selector adapter is experimental and limited to the captured firmware; no Binder transaction codes are guessed.

Android Battery Saver is a separate control. Authorized owner-user Shizuku on ASUS Android 9+ can request Android's documented shell power mode; Hail checks PowerManager.isPowerSaveMode before reporting success. Android may refuse the request while plugged in. No attempt is made to simulate unplugging.

On Home, long-press an installed app and select ASUS / app battery controls. Open the native app details and Battery usage page, or explicitly choose Android background restriction. This latter option changes RUN_ANY_IN_BACKGROUND, verifies readback and restores the saved prior mode (or default if removing an externally applied restriction). System apps, shared-UID apps, Hail itself and secondary Android users must use native settings. Restrictions can delay notifications, sync and jobs. No automatic foreground X Mode switching or OEM per-app performance profile is implied.

The green battery badge is bottom-right, independent from the firewall badge at top-right. Its source is a bounded Shizuku query of actual Android background restrictions, not a saved preference. Inaccessible, unrecognized, or stale/disconnected observations must not imply successful application. The Home list refreshes on resume and after a menu operation; repeated queries are cached briefly.

## Device qualification

1. On the ROG Phone 9 Pro, manually select Dynamic, X Mode and Ultra Durable, capture each in the ASUS ROG panel, and export the report. Verify each setting against the actual native label. For more modes use native Settings or Armoury Crate.
2. Unplug if necessary, toggle Android Battery Saver, verify actual native state and restore original state.
3. Choose a nonessential user-installed app on Home, add background restriction, check the battery badge and native battery usage settings, remove the restriction and verify original state/badge removal. Check firewall badge independence and recycled rows.
4. Verify behavior when Shizuku is disconnected, permission is denied, native app settings change externally, and the app is unavailable or shares its UID. Direct ASUS per-app saver and OEM X Mode writes remain unqualified until there is firmware-specific evidence.

References: ASUS System modes https://rog.asus.com/support/faq/1043103/ ; ASUS X Mode https://rog.asus.com/support/faq/1037140/ ; Android per-app background restriction https://source.android.com/docs/core/power/app_mgmt .

## Native profile discovery follow-up
ASUS documents X Mode in Quick Settings and the three system modes in Armoury Crate Console. AOSP exposes a custom TileService click command, but that does not establish that the ASUS tile is a custom tile, accepts shell calls, or represents a particular target mode. The new tile inventory reads the configured relevant tile specs and matching service names without adding, removing or clicking tiles. Export the inventory with the Dynamic/X Mode/Ultra Durable/Advanced captures. Native profile changes remain manual pending device-specific evidence.
For a selected app, Home → ASUS / app battery controls → Copy current app battery diagnostics records only that app's RUN_ANY_IN_BACKGROUND, RUN_IN_BACKGROUND and standby bucket. Compare before/after native ASUS battery restriction changes for the same app. These Android observations are not assumed to represent the ASUS policy; no undocumented OEM commands are issued.
References: https://rog.asus.com/support/faq/1037140/ ; https://rog-forum.asus.com/t5/faqs-rog-phones/phone-rog-phone-how-do-i-quickly-apply-and-switch-system-modes/ta-p/1089893 ; https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/statusbar/StatusBarShellCommand.java .

## AI2501 observed system profiles
Device capture on exact WW 36.0810.1810.96: global asus_sys_mode / system asus_power_saver_mode / global asus_gamemode = 9/9/0 (Dynamic), 5/5/1 (X Mode), 11/11/0 (Ultra Durable). All three agree before recognizing a profile. Global asus_sys_charging_mode stayed 0 in these captures; it is separate and is not written by the power panel. The configured custom tile was com.asus.gamecenter/.tile.XModeTileService. The experimental user-initiated X Mode request invokes the native tile once via Android statusbar, checks session and mode readback, and reports uncertain transitions without automatic replay. It does not write any of the observed settings. The native tile was not present in the queried service list, so actual acceptance remains to be tested. X Mode off restores whichever profile ASUS chooses. The observed values do not establish a vendor API. The experimental paired-selector adapter requires a supervised native UI check. Verify mode labels, charging state, and thermal/performance behavior on the handset.

## Unified Battery Saver

Select an eligible third-party app from its Home long-press battery menu.
The ASUS console also provides a global switch and Extreme or Adaptive display
settings. Selected apps retain their Android background restriction. While a
selected app is focused, Hail requests Android Battery Saver and supported
refresh-rate settings. After the supervised selector test below, Hail also
requests ASUS Ultra Durable from Dynamic. Leaving the app restores Dynamic.
Manual X Mode takes priority over Hail's device-wide saving requests. Hail
never writes the game-mode flag and waits if the X Mode indicators are ambiguous.
Global mode requests saving independently of focus.
An app notification can pause Hail's requests for that app. Reopening it
extends the exemption, and leaving it starts the 30-minute inactivity period.
Notification permission is required for the notification.

The ASUS test is available on the captured AI2501 firmware with authorized
owner-user Shizuku. Select Dynamic in ASUS settings, then run **Test automatic
ASUS Ultra Durable** in the ASUS ROG panel. The test requests Ultra Durable
through both the global and system selectors, checks all three reported mode indicators and
restores Dynamic. Open ASUS system modes during the test and confirm the native
label in Hail within 60 seconds. Automation requires both selector readback and
user confirmation. Hardware power behavior still needs verification on the phone.
X Mode and unknown profiles are preserved.

Foreground callbacks are supplemented by a bounded Shizuku focus check every
five seconds while managed apps are enabled and the screen is interactive.
Missing focus evidence releases foreground-owned settings. The check operates
independently of the firewall working mode. Shizuku reconnection or recovery
work can restore journaled settings after an interruption.

The display request uses rates advertised for the current display resolution.
Android may override the requested settings. These settings do not measure
LTPO panel rate or application rendering FPS. ASUS selector readback alone
does not establish actual hardware power limits.

The system settings journal records the original values before mutation.
Restoration compares the current value with the requested value and preserves
external changes. Equivalent refresh rates, such as 60 and 60.0, count as the
same value. Unknown values retain recovery debt. Background restrictions are tracked separately by package,
UID and installation time. Firewall and charging settings are never changed
by the battery notification.

### Device verification

Test with Shizuku connected and the shared foreground observer configured.
Select an app, open it, pause saving from its notification, reopen it, then
leave it for 30 minutes. Verify the app restriction and system settings before
and after each step. Repeat with split screen, screen off, reboot, Shizuku
disconnect and a manual native setting change. The task observer reports the
focused task only, so nonfocused split-screen apps and picture-in-picture
cannot be reliably identified by this observer. Verify the actual display
mode separately. Test Mobile Manager transport rules with Wi-Fi, cellular,
Tailscale, IPv4 and IPv6 using a nonessential app. Native firewall rule writes remain unqualified. Ultra Durable requires the supervised selector test above.

For charging, record the charger and physical USB-C port for each supervised
normal/bypass/normal test. Repeat independently on the other port. Current
telemetry is battery current and does not establish USB power flow. Use an
external meter under comparable idle and active loads. The runtime releases
its own request and pauses automation after three sustained discharge samples.

### Recovery scheduling

Hail schedules a periodic recovery check while battery policies or restoration
records exist. Paused apps also receive a delayed recovery request after leaving
the foreground. Android may delay WorkManager execution during Doze or under
background restrictions. Reopening Hail or reconnecting Shizuku also triggers
reconciliation. Screen-off events release display settings promptly when the
process is running. Notification actions are persisted before execution.
