# Hail Firewall: upstream inventory and integration behavior

The Firewall tab is based on the ShizuWall application feature module
from [revision f58ce539](https://github.com/ahmetcanarslan/shizuwall/tree/f58ce539cfe7c05a2ef8e6dff1cab4c41fb8a97d),
dated 2026-11-28. The latest upstream stable release at import was
[v4.7.2](https://github.com/ahmetcanarslan/shizuwall/releases/tag/v4.7.2); the
imported source also includes the seven subsequent fixes on upstream main.
Hail's integration starts from Hail v1.13.9. This document maps the source
features and describes the intentional host/security adaptations. It is not a
claim that every OEM/backend combination has been exercised on a physical
device.

## Host integration

Hail keeps its existing package, signing identity, freeze/unfreeze functions and
Android 6.0 installation support. The new **Firewall** tab hosts the app list and
controls inside Hail's normal navigation. The Firewall feature requires Android 11 or later; earlier versions display
that requirement without starting Firewall services. Firewall rules are unavailable on
Android 11–12. Privileged UID rule backends require Android 13 or later,
plus supported, observable network-policy APIs on the particular device. Firewall's setup and settings screens remain available from
the tab, and widget/tile/notification entry points route back into the host.

Upstream uses AppCompat, XML layouts and view binding, not Compose. Its UI,
backends, resources, AIDL interfaces and Java helper were imported as an Android
library. The helper remains built from source by `CompileDaemonDexTask` into
`daemon.bin`; there are no imported native `.so` binaries or JNI dependencies.
The upstream `Application` initialization is integrated with Hail's existing
application instead of registering a second application.

## Backends

| Backend | Preserved setup and behavior | Limits that remain visible to the user |
| --- | --- | --- |
| Shizuku | Service discovery, permission request, support for compatible Shizuku packages, binder user service, batched per-UID rules and optional reapply when Shizuku starts | Requires a running authorized service and the necessary Android network-policy capabilities |
| Root | Root authorization, persistent shell/helper, rule application and optional root reapply after reboot | Requires granted root; verified rule readback must be available |
| Wireless debugging | Built-in ADB pairing/client, pairing notification, manual/advanced host/port controls, helper setup/restart, status and logs | Android wireless-debugging setup is required; the helper must be started again when it no longer survives a reboot/session |

All supported backends require Android 13 or newer and operate on Android UID/network-policy rules. Hail verifies
capabilities and the observed result, journals rules before changes, and restores
the previously observed rule when relinquishing ownership. An unsupported
operation, unavailable helper or conflicting observed rule is an error rather
than an assumed success. The old package-shell fallback is not used: it cannot
make Android 11–12 support the required OEM UID firewall API, and it can affect
all user copies of a package. Android documents these constraints in
[AOSP BpfNetMaps](https://android.googlesource.com/platform/packages/modules/Connectivity/+/68897055cd/service/src/com/android/server/BpfNetMaps.java)
(`setChildChain`/`setUidRule`) and
[ConnectivityService](https://android.googlesource.com/platform/packages/modules/Connectivity/+/refs/heads/main/service/src/com/android/server/ConnectivityService.java)
(`setPackageFirewallRule`). The ownership journal is separate from user settings
and is never imported/exported or discarded by Reset Firewall after a failed
cleanup. The chain and UID policies are shared Android resources, so running
another privileged firewall concurrently can still cause conflicts; separate
daemon names do not make those kernel policies private.

The **mobile-only** option uses metered-network policy, which also
includes Wi-Fi marked as metered. It requires Android 13 or later in the upstream
UI and is subject to available backend APIs/readback. Wi-Fi-only filtering is not
offered. Hail has no VPN service or connection. A saved legacy VPN backend migrates
to inactive Shizuku, preserving app choices without automatically applying rules.

### Expanded per-app controls

App rows expand to show saved network scope and **Always on**, **Screen off** and
**Foreground only** settings. The collapsed row retains the mode indicator.
Turning an app off keeps its mode and scope for reuse; editing a saved setting does
not enable a stopped firewall. Batch editing uses the same controls for selected apps.

Four granular entries are shown as capability-aware controls: **Wi-Fi**, **Mobile**,
**Local** and **VPN**. **Local** is one complete scope containing LAN, IP localhost,
router destinations and multicast/broadcast IP discovery, on IPv4 and IPv6. None of
the current UID-policy transports independently implements these four scopes,
including Root. These entries are unavailable, with explanations; unsupported writes
are rejected by the typed API. They do not show green Allow or red Block as if a
granular policy had been installed. **All networks** and **Metered networks** remain
the actual enforceable choices. A metered rule is not a cellular-interface rule and
an all-network UID readback does not prove loopback isolation.

Per-app mode edits retain hidden/filtered/profile selections. Modes that can be
represented per app migrate to Hybrid while retaining other selected apps' effective
behavior. Whitelist and Focus Tracker keep their global semantics; row settings are
saved without silently replacing those policies. Screen-off protection includes a
non-interactive display even when no credential lock is configured, and continues
while a credential lock remains engaged after the display wakes.

## Firewall modes

| Mode | Preserved semantics | Backend availability |
| --- | --- | --- |
| Default | Block selected apps. Changes made while enabled are applied on the next enable/reapply. | All three |
| Adaptive | Changes to the selection apply immediately while enabled. | All three |
| Whitelist | Selected apps are allowed; other eligible apps are blocked. System apps are excluded when Show system apps is off. New-install coverage depends on the install monitor/policy. | All three, within each backend's profile scope |
| Screen Lock | Block selected apps when the device locks and allow them on unlock, with configurable 2–10 second delay and monitoring/watchdog. | Shizuku, Root, Wireless debugging |
| Smart Foreground | Selected apps remain blocked in the background and receive temporary access while confirmed foreground. | Shizuku, Root, Wireless debugging with foreground observation and lease support |
| Focus Tracker | Blocking follows the host application's focus: leaving Hail enables blocking, returning pauses it. | Shizuku, Root, Wireless debugging |
| Hybrid | Each selected app can use Default, Smart Foreground or Screen Lock behavior; modes coexist in one selection. | Shizuku, Root, Wireless debugging |

### Unblock only while foreground

Use **Smart Foreground** to apply this behavior to the selected apps, or choose
**Hybrid** and set individual apps to **Smart Foreground**. The foreground
service starts from blocked state and confirms the observed package before
granting its temporary exception. A changed or missing foreground observation
does not grant a speculative exception to an unselected app.

Temporary exceptions are privileged-helper leases: a confirmed foreground app
renews its lease approximately every **3 seconds**, and an unrenewed lease becomes
due for expiry after **10 seconds**. The helper checks expiry once per second and
restores the blocked rule, retrying failed restorations. This bounds an
exception if the ordinary app process/service stops renewing while the helper
continues to run. It is not an absolute fail-closed guarantee after the entire
privileged helper is killed: expiry code cannot execute in a dead process.
Backend failure/reconnect and device reboot still require recovery/reapply and
device testing. UID sharing also means packages sharing one UID cannot receive
independent network policies.

## App list, profiles and controls

| Feature group | Included functionality |
| --- | --- |
| App inventory | Names/icons/package identity, installed-user and system apps, work/clone/Secure Folder/private-profile copies when the backend can enumerate them, profile chips/badges, loading and backend state |
| Search/filter/sort | Text search; user/system/favorite/selected categories; selected-first preference; alphabetical and reverse alphabetical order; installation-date sort; Hybrid block-mode sort |
| Selection | Select/unselect filtered or all apps, favorites, immediate updates in dynamic modes, per-copy selection when other profiles are shown, package-wide copy handling when that option is off |
| Eligibility | Protect the host and backend packages, recognize shared UIDs, disable/hide unblockable system UIDs, optionally hide apps without INTERNET permission, preserve remembered disabled/removed app selections |
| Rule scope | All networks or mobile/metered networks per app; per-app Hybrid mode assignment |
| App details | Package/version, min/target SDK, INTERNET permission, icon/name/profile details, Android app-info shortcut where available |
| Tracker information | Bundled offline Exodus signature registry, DEX/code scan, per-app cache, tracker name/category/website details; no packet inspection or runtime Exodus API calls |
| Saved profiles | Capture selected apps, firewall mode, per-app modes and Show system apps; name/icon selection; rename/update/delete; activation and optional auto-enable |
| Quick Settings | Firewall tile plus five assignable profile tile slots, refresh/state display and optional shade collapse |
| Widgets | Firewall toggle widget, profile activation widget, configuration and color/theme preview |
| Floating control | Draggable firewall toggle, size/opacity/fade options, edge tuck and no-dim behavior; requires Android overlay permission |
| Install monitoring | New-app notification and actions, auto-block policy, allow/select actions, tracking when apps are reinstalled/re-enabled, authenticated automation reports for installs in other profiles |
| Status/lifecycle | Optional ongoing status notification, backend readiness/error feedback, root reboot opt-in, Shizuku-start reapply, mode services and screen-lock watchdog |

The manual firewall tile follows the durable on/off request, including partial
operations. Accepted taps run in an application-owned queue, and each toggle is
resolved under the firewall mutation lock. A disappearing tile service does not
cancel its accepted operation. The floating control and home widget use the
same path, including recording an off request when the backend is unavailable.
Status and mode notifications expose explicit
Turn on/Turn off actions and retain a click target that opens Firewall. Manual
off can coexist with automatic protection from frozen apps; unresolved cleanup
is displayed separately. Turning manual mode off releases only its own claims.

The debug export retains bounded aggregate control events and
saved per-target failure categories. A successful update to one app does not
erase unresolved failures for other targets. Historical operation errors and
current pending-policy evidence have separate fields, including boot/age and
automatic-retry eligibility; unknown causes remain unclassified.

The current upstream improvements are included: Hybrid Smart Foreground starts
blocked, only selected foreground apps can be allowed, Hybrid screen-lock
changes affect only its Screen Lock apps, AMOLED applies only in dark mode,
monochrome appearance is available, and Wireless debugging status polling pauses
while its screen is in the background. The imported originals can be inspected
in the [pinned source tree](https://github.com/ahmetcanarslan/shizuwall/tree/f58ce539cfe7c05a2ef8e6dff1cab4c41fb8a97d/app/src/main).

## Appearance, privacy and settings

| Feature | Hail integration |
| --- | --- |
| Appearance | Light/dark/system appearance, dynamic colors, AMOLED, monochrome and default/Ndot font; upstream translations retained |
| App lock | PIN length 4–8, biometric option, retry/lockout behavior and protected recents; protects Firewall UI, while authorized tiles/widgets/macros remain available |
| Setup/help | Backend guidance, onboarding, Android permission flows and setup diagnostics retained |
| Version/support | Host version/update path is used; Firewall must not install an unrelated ShizuWall APK over Hail. Upstream provenance/support attribution remains available. |
| Manual backup | JSON export/import of four explicitly allowlisted Firewall stores; Hail schema v4 plus validated mapping from upstream ShizuWall schemas v1–v3 |
| Reset | Clear Firewall selections, saved profiles, appearance and access settings after disabling/restoring rules; preserve Hail's freeze/app-list/database/files. If cleanup cannot complete, settings needed for recovery are retained. |
| Licenses | Offline GPLv3 source license, ShizuWall provenance, Exodus database attribution/terms and complete Ndot font OFL notice in Settings → Firewall licenses |

Firewall stores are `HailFirewallPrefs`, `hail_firewall_ui`,
`hail_firewall_adb`, `hail_firewall_daemon`, `hail_firewall_adb_logs`,
`hail_firewall_adb_ui` and `HailFirewallTrackers`. Backup includes only the first four and excludes app-lock
credentials, active/enabled state, elapsed/server/foreground recovery markers,
pairing status/error logs and daemon tokens. Firewall ADB files live in
`filesDir/hail-firewall-adb`. The ownership journal (`hail_firewall_ownership`)
and private automation/daemon keys are not backup settings. Legacy import maps
only the exact four known upstream store names into their Firewall counterparts;
arbitrary shared-preference paths or Hail stores are rejected before any write.
Known keys must match their expected preference type and value type. Unknown
legacy keys, caches, credentials and live-state markers are ignored, so imports
cannot replace a string/set setting with a boolean or overwrite recovery state.

## Secure external automation

Tasker, MacroDroid, Automate and ADB retain global toggle, per-app control,
profile activation and other-profile install-report operations. Hail replaces
the upstream unauthenticated exported command receivers with one narrow gateway.
External access is **off by default**. Enable it from **Firewall → Settings →
Firewall automation**, then explicitly select **Show setup and commands** to
reveal the private receiver/action/key examples for the installed build.

Every external command requires a 256-bit randomly generated, per-install
`access_key`. The gateway compares it to the private stored capability, validates
typed input and package/profile IDs, and constructs a fresh explicit internal
intent containing only the validated fields. No shell command is accepted. The
original command receivers are non-exported. The key is held under
`noBackupFilesDir`, excluded from manual/Android backup and diagnostics, never
logged, and shown/copied only on user request. The setup window is secure and
copied setup is marked sensitive. Disabling access stops new external commands;
replacing the key invalidates existing macro configurations.

| External action suffix | Required extras | Optional extras and result |
| --- | --- | --- |
| `CONTROL` | String `access_key`, Boolean `state` | String `apps` containing comma-separated package keys. Without `apps`, enable/disable the whole Firewall. With `apps`, apply the existing mode's per-app semantics and update selection. |
| `PROFILE` | String `access_key`; String `profile_id` or `profile` | Boolean `force_enable`. Restore the named/specified saved profile and optionally enable. |
| `APP_INSTALLED` | String `access_key`, String `apps` | Apply the configured install policy and notification behavior for the reported packages, including explicit profile keys. |

The full action prefix is `<installed application ID>.firewall.`. Use the exact
component shown on the setup screen: debug and release installations use
different application IDs. Package keys may be `com.example.app` or
`150:com.example.app`. `0:` normalizes to the primary-user package key. Whitelist
mode continues to address the allow list rather than an ordinary block list.
Missing or wrongly typed `state` is rejected; it does not silently disable the
firewall. An ordered broadcast's `accepted` result means the command was queued,
not that the asynchronous backend operation succeeded. Inspect Firewall's state
to confirm application.

Keep the key private to trusted automation tools. The app lock intentionally does
not revoke already authorized background macros. The settings screen explains
this behavior before enabling access.

## Validation boundaries

The focused unit tests cover opt-in and exact-key authentication, missing/wrong
types, malformed package lists, UID-overflow/injection inputs, profile command
validation and limits. Backup policy tests reject known-key type confusion,
invalid numeric/set values, foreign stores and credential/recovery keys. The mode tests cover target-selection decisions; the
backend's ownership and lease behavior also needs device testing. A successful local build/unit-test run does not establish
device-wide network behavior.

Before publishing a production APK, exercise the device-dependent paths with
the intended Android versions/backends: allow/block and restoration, IPv4/IPv6,
metered Wi-Fi versus cellular, backend loss and network transitions,
shared UIDs and multiple profiles, lock/unlock and foreground transitions,
helper/app/service death, reboot/reapply, automation opt-out/rotation, malicious
backup store rejection, and preservation of Hail data after Firewall reset.
Record the build and device results with the release rather than representing
this inventory as completed physical-device coverage.

See [UPSTREAM.md](../firewall/UPSTREAM.md) for provenance, notices and the complete
corresponding-source requirements for redistributed binaries.
