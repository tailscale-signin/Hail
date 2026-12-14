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

## Primary references

Reviewed against the published documentation available on 2026-12-13:

- [Shizuku API integration and UserService limitations](https://github.com/RikkaApps/Shizuku-API)
- [Shizuku v13.6.0 release](https://github.com/RikkaApps/Shizuku/releases/tag/v13.6.0) — the verified stable release was published on 2025-05-25; it is not a new December 2026 release.
- [Android background activity launch security and opt-ins](https://developer.android.com/guide/components/activities/secure-bal)
- [StrictMode VM policy API](https://developer.android.com/reference/android/os/StrictMode.VmPolicy.Builder#detectBlockedBackgroundActivityLaunch()) — detector added in API 36.
- [Android 17 target behavior changes](https://developer.android.com/about/versions/17/behavior-changes-17) — widget bitmap memory enforcement.
- [AppWidgetManager bitmap memory contract](https://developer.android.com/reference/android/appwidget/AppWidgetManager#updateAppWidget(int,android.widget.RemoteViews))
- [Android 15 stopped-package behavior](https://developer.android.com/about/versions/15/behavior-changes-all)

