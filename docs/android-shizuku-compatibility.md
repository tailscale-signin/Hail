# Android and Shizuku compatibility qualification

This change keeps Android 6 / API 23 support and the existing Shizuku-first model. It adds no VPN, no mutation of other apps' permissions, and no global background activity launch exemption. Source review and JVM verification are distinct from device qualification.

## Implemented boundaries

| Area | Behavior and evidence | Limit |
| --- | --- | --- |
| Shizuku identity | Debug export separates installed manager package/version, observed service API and UID, and Hail helper protocol. Package metadata has an explicit source. | An unavailable manager package is reported as unknown. Service API `13` does not establish manager version `13.6.0`. |
| Helper liveness | One on-demand functional helper transaction has a 1,500 ms caller wait bound. A completed response is briefly reusable within a batch; a timed-out transaction keeps its single slot until it finishes. | This proves helper transaction responsiveness, not UID rule application or packet blocking. There is no periodic heartbeat. |
| Helper publication | Connection and helper-publication generations fence functional evidence. Invalidated or late results cannot make a replacement helper ready. | Reboot and reconnect still need actual restoration/readback; saved intent is not continuous protection. |
| Foreground registration | Shizuku start and stop calls run outside the watcher lifecycle monitor. A single registration lease owns start, active subscription and retirement. Caller cancellation or timeout signals retirement but never frees a hung call's slot. | The app cannot interrupt an Android Binder call already executing remotely. Its caller wait, worker count and admission are bounded. A permanently hung remote call leaves the observer unavailable until it can retire. |
| Late registration | A late successful old start must finish its own stop before a replacement can register. Stops are generation-owned. Failed stop remains quarantined; a later start can request one conflated cleanup retry. | Foreground observation is withheld while retirement is unconfirmed. Old callbacks are also rejected by the watcher generation. |
| Compatibility failures | Signature/linkage failures at helper discovery and liveness boundaries become capability failures for the current binding. A new connection permits a new check. Security, cancellation and ordinary operational failures retain their meanings. | This does not promise compatibility with every OEM hidden API. Actual API 36 ASUS and API 37 fixtures remain required. |
| Foreground diagnostics | Process-local planned starts, recoveries, subscriptions, failed starts, cancellations, binder invalidations and stream failures are separate. The old start-attempt count is explicitly marked deprecated. | Lock/unlock starts are not called crashes. A focused task is not a list of all visible apps. |
| Launch evidence | A pre-dispatch generation/sequence fence can wait up to 1,500 ms for a new matching event from an already-running observer. No extra task poll or service start is created. | No observation means unknown/not observed. It does not establish first frame, app readiness, all-window visibility or network health. |
| Widgets | The parent `RemoteViews` contains resource-backed content. Collection icons load on demand and are copied into an ARGB allocation of at most 128 KiB each, with bounded dimensions. Host ID failures are isolated. | Launcher caching and Android's total widget limit still require real host tests. Hail cannot keep a stopped target app's own widgets active. |
| Blocked launches | API 36+ debug builds add the official StrictMode blocked-background-launch detector to the current VM policy. | A successful `startActivity` return is only dispatch evidence. Release builds do not install this diagnostic, and no launch privilege is granted by it. |

The functional probe also bounds the wait for old helper lease retirement. It does **not** convert every firewall mutation into an interruptible transaction. Existing write/readback ownership and uncertain-reply recovery remain responsible for those operations.

## Inventory and launch audit

`MultiUserApps` uses `pm list users`, per-user package shell queries and its parsed `dumpsys` fallback. It has no direct `IUserManager.getUsers` or `getInstalledPackages` invocation to change. Its existing freshness requirement continues to prevent cached profile display data from authorizing a fresh profile-wide rule change. The app's `HShizuku` application inventory adapter handles the actual supported list return shapes separately.

The all-apps widget keeps its explicit activity component, fixed action and per-widget data URI. Its collection template remains mutable because Android supplies each cell's package extra; heading, refresh and pin callbacks remain immutable. Modern tile navigation already uses `startActivityAndCollapse(PendingIntent)` on API 34+. Notification and widget activity actions remain direct user-triggered entries.

The one `IntentSender.sendIntent` relay found in the shortcut path forwards a pin acknowledgement to Hail's own broadcast callback. It is not an activity launch and does not need a new activity-launch opt-in. No broad creator or sender `MODE_BACKGROUND_ACTIVITY_START_ALLOWED` flag was added.

The privileged UserService implementation does not register app receivers or obtain a content resolver. App lifecycle, receivers and durable preferences remain in the Android app process; narrow privileged operations remain in the helper.

## Regression coverage

The production pure state machines and parsers have JVM coverage for:

- Planned lock/unlock subscriptions versus failed starts and stale/disconnect recovery.
- Old or duplicate completion, binder invalidation and caller cancellation.
- A hung registration or stop keeping exactly one registration worker and preventing later starts.
- Late start completion being retired before replacement and stale-owner stop rejection.
- Failed retirement remaining quarantined until confirmed cleanup.
- Helper evidence freshness, future timestamps, generation/publication changes and late replies.
- Removed/missing signatures versus authorization, cancellation and ordinary failures.
- Transient health failure retry classification versus nonretryable capability/linkage failure.
- Same-millisecond old focus failing to confirm a new launch, other-user/task mismatches, and observer replacement.
- Bounded widget dimensions, byte estimates, extreme input sizes and aspect ratio.
- Privacy exports preserving the approved scopes/counters while removing raw identities and free text.

Host-only tests cannot validate Android Binder, hidden API availability, actual launcher `RemoteViews`, package-manager metadata visibility, or ASUS firmware behavior. Android builds and instrumentation results must be recorded separately in CI; the presence of a test source is not a passed device test.

## Required device qualification

Run the existing Android fixture lanes and a disposable real-device test before considering this fully qualified:

1. API 23: install/start, basic app list, notification and launcher entries, and widgets without invoking newer APIs.
2. API 36 ASUS ROG Phone 9 Pro: authorized Shizuku connect, process recreation, lock/unlock observer mode, Shizuku restart and helper protocol/manager identity export.
3. API 37: collection widget update and resize with many apps/high-resolution icon packs; shortcuts, tiles and notifications with debug BAL diagnostics; profile inventory return shapes.
4. Fault injection: a helper that answers health but hangs start or stop; verify caller timeout, bounded workers, stale callback rejection and ordered eventual retirement.
5. Observer idle: confirm no periodic task polling/heartbeat; enforcing mode retains its existing stale-evidence fallback.
6. Launch: distinguish dispatch, fresh focused observation, timeout and observer replacement. Split-screen/PiP/desktop visibility must never be inferred from a single focused task.

## API 23 dependency exception and required runtime evidence

The resolved AAR audit found that `dev.rikka.shizuku:api:13.1.5` declares minimum SDK 24. Hail's existing app manifest already names `rikka.shizuku.api` in `tools:overrideLibrary`, and both app and firewall modules retain `minSdk = 23`. The override allows manifest merging; it does not establish that every library path works on API 23. No dependency version or application minimum SDK is changed by this qualification policy.

`scripts/dependency-sdk-exceptions.json` contains exactly one audited exception. `scripts/qualify-dependencies.py` requires its complete reviewed contract to match: coordinate `dev.rikka.shizuku:api:13.1.5`, AAR manifest package `rikka.shizuku.api`, library minimum SDK 24, app minimum SDK 23, and an explicit matching app manifest override. An added or changed exception, a changed resolved coordinate/version/package/minimum SDK, an unused exception, a missing override, or an incomplete runtime gate fails qualification. The existing `com.rosan.dhizuku.api` manifest override is not an audit exception and cannot authorize a higher runtime SDK.

The report uses schema 2. An applied exception produces `CONDITIONAL_RUNTIME_GATE_REQUIRED`, never ordinary `PASS` or `COMPATIBLE_MIN_SDK`. Exit code zero permits candidate construction so that the required tests can execute. It does not permit release without the device gate. The report records the inspected AAR SHA-256, policy SHA-256, app manifest SHA-256, application minimum SDK, and `requiredRuntimeGates`. Instrumentation dependencies remain a distinct scope; their minimum SDK is not silently attributed to the production application.

The exception requires API 23 job `verify_platform_api_23` to complete all three exact cases on the same candidate APKs:

- `com.aistra.hail.utils.ShizukuCompatibilityTest#shizukuListenersCanBeAddedAndRemovedOnSupportedAndroidVersions`
- `com.aistra.hail.utils.PlatformCompatibilityTest#mainActivityStartsAndOwnMetadataRemainsReadable`
- `com.aistra.hail.utils.PlatformCompatibilityTest#installedComponentsPreservePermissionBoundary`

The platform result checker must consume the dependency report and verify the required API and exact class/method completion records; a label, skipped case, missing case or successful process exit alone is insufficient. Platform evidence retains the dependency report SHA-256 alongside candidate APK checksums. API 23 and API 37 platform lanes remain mandatory release dependencies. A resolved metadata report by itself never clears these runtime requirements.

Source review provides the following limited basis for testing this existing exception:

- Both Android modules enable core library desugaring, with `desugar_jdk_libs` pinned at 2.1.5. `ShizukuConnection` installs library listeners during initialization and removes request listeners during cleanup, so these library calls are reachable on API 23. The dedicated instrumentation case executes add/remove and repeated removal against the actual packaged Shizuku library, without requiring an authorized service.
- `HShizuku` gates `HiddenApiBypass` calls behind `HTarget.P` (API 28) and uses reflection on older platforms. Package query flags use `Int` below API 33; the batch component-setting path is API 33 gated. The public suspension mutation path returns before accessing suspension APIs below API 24. `HTarget` exposes SDK-checked predicates. These guards explain intended dispatch, but source inspection cannot establish hidden-service availability on a device.
- The startup case opens `MainActivity` and reads Hail's own metadata; the manifest case checks the installed permission/service boundary. Neither case claims full privileged package inventory, freezer transactions, widget-host behavior, all OEM firmware support, or all Shizuku API paths on API 23.

The Python audit tests use synthetic AARs to verify rejection and reporting behavior; they do not substitute for Android execution. The API 23 runtime gate must be recorded from CI for each candidate. A successful API 23 smoke gate establishes only the exercised paths; the broader device checks above retain their stated scope and limits.

## Primary references

Reviewed against the published documentation available on 2026-12-13:

- [Shizuku API integration and UserService limitations](https://github.com/RikkaApps/Shizuku-API)
- [Shizuku v13.6.0 release](https://github.com/RikkaApps/Shizuku/releases/tag/v13.6.0) — the verified stable release was published on 2025-05-25; it is not a new December 2026 release.
- [Android background activity launch security and opt-ins](https://developer.android.com/guide/components/activities/secure-bal)
- [StrictMode VM policy API](https://developer.android.com/reference/android/os/StrictMode.VmPolicy.Builder#detectBlockedBackgroundActivityLaunch()) — detector added in API 36.
- [Android 17 target behavior changes](https://developer.android.com/about/versions/17/behavior-changes-17) — widget bitmap memory enforcement.
- [AppWidgetManager bitmap memory contract](https://developer.android.com/reference/android/appwidget/AppWidgetManager#updateAppWidget(int,android.widget.RemoteViews))
- [Android 15 stopped-package behavior](https://developer.android.com/about/versions/15/behavior-changes-all)

## Published platform and emulator package selection

The API 37 runtime lane uses the published `platforms;android-37.2` SDK and
`system-images;android-37.2;google_apis_ps16k;x86_64` image. The exact image path
was verified against Google's [system-image repository metadata](https://dl.google.com/android/repository/sys-img/google_apis/sys-img2-3.xml),
and Google's [Android 17 QPR2 setup guide](https://developer.android.com/about/versions/17/qpr2/get)
identifies API 37.2 as the current QPR2 emulator image. Requesting
`platforms;android-37` failed before any emulator or test started.

The pinned [emulator runner implementation](https://github.com/ReactiveCircus/android-emulator-runner/blob/a421e43855164a8197daf9d8d40fe71c6996bb0d/src/sdk-installer.ts)
passes platform and system-image version strings separately. The workflow therefore
uses `37.2` for those package inputs and still verifies runtime `SDK_INT == 37`.
API 23 keeps its own `23` platform/image and default target. The gate remains required;
a package installation or emulator startup failure is never a test pass.
