# Privacy settings

The Privacy tab contains settings for Hail's own interface, launches, automation,
notifications and diagnostic data. Its four groups are **Access**, **Protection**,
**Notifications** and **Diagnostics**. Compact rounded sections contain short labels,
icons and immediately saved toggles. Long press reveals the explanation without
changing the preference; the same action is exposed to accessibility services.
There are no audit cards,
verification counters, refresh/recheck buttons, quick actions, profile information
or links to Android settings. Opening the tab reads saved configuration without
requesting a privacy audit or enforcement readback.

Hail creates **no VPN connections** and never changes another app's permissions,
app-ops, accessibility access, notification access or protected Android settings.
There are no Hail privacy profiles or DNS filtering/tunnel services.

## Settings

Defaults apply when no saved preference exists. Upgrades retain saved choices.

| Setting | Behavior | Default |
| --- | --- | --- |
| Lock Hail | Use Hail's existing biometric/device-credential authentication when available. Recent app shortcuts are disabled while enabled. | Off |
| Require an unlocked device | Refuse a Hail app launch while the device/keyguard is locked or Android cannot supply lock state. The central guard runs before thaw and again before launch, including Hail shortcuts and widgets. | Off |
| Hide Hail from recent apps | Exclude Hail's existing main task from Recents immediately and on resume. Turning it off restores visibility without closing tasks or changing permanently excluded action tasks. | Off |
| Recent app shortcuts | Allow recently opened apps in Hail's launcher shortcut menu. Turning this off removes dynamic recent shortcuts, preserving deliberately pinned shortcuts. | Off |
| Protect app launches | Verify already-requested manual/lockdown network protection before thaw and launch; repair stale authorized rules. | On |
| Stop unprotected launches | Refuse a Hail launch when required network protection cannot be verified. Applies while launch protection is enabled. | On |
| Firewall frozen apps | Acquire automatic UID protection after a confirmed freeze. Turning this off releases only freeze-owned claims, preserving manual and lockdown rules; unavailable cleanup remains durable and is retried. Off prevents acquisition after reboot/reconnect or delayed events. | On |
| Refreeze apps after use | Observe departures from managed apps, wait the delay, then recheck foreground and safety exclusions before freezing. | Off |
| Refreeze delay | Expanded inline only while refreezing is enabled. Valid values from 1 to 300 seconds save immediately; invalid/incomplete input leaves the saved value unchanged. | 10 seconds |
| Lockdown | Request or release the existing owned freeze/network operation. The switch shows requested policy, not verification; release preserves independently owned protection. | Off |
| Lockdown on screen off | Activate the existing owned network-block/freeze operation on screen-off, subject to foreground and safety checks. Screen-on does not release an active lockdown. | Off |
| Restore manual firewall | Restore existing requested manual protection after reboot or backend reconnection with Shizuku/root. Explicit Off stays off. | Off |
| Firewall launch toast | Show the exact `Firewall enabled` message only for verified unconditional all-network blocking. Conditional and metered-only policies stay silent. | On |
| Hide app details in notifications | Use generic install alerts without app names, packages, profile labels or icons; omit profile names from app-monitor notifications and keep these notifications off the lock screen. Enabling it clears old identifying install alerts without stopping service controls. | Off |
| Record diagnostic logs | Enable/disable Hail's existing local diagnostic recording. Turning it off does not erase older files. | Off |
| Redact diagnostic details | Redact app identifiers, raw text and absolute timestamps in diagnostic writes and exports. | Off |

Screenshot protection and overlay blocking remain enabled. Recents exclusion does
not hide Hail from Android or its installed-app list. Authentication preferences and
successful authentication/device-lock state are not portable backup receipts.
Portable settings use typed allowlists; active enforcement journals remain device-local.

## Firewall launch feedback

The app's **configured policy** must be unconditional and the **live all-network deny**
must pass fresh backend readback. A saved switch, old evidence or metered deny is
insufficient for the launch toast.

- Foreground-only, screen-off and focus-dependent modes never show the toast.
- A per-app conditional choice stays silent even when a separate lockdown/freeze
  owner or shared-UID rule currently denies traffic.
- Metered/mobile-only restrictions stay silent even on a metered connection or when
  another owner has applied a stronger deny.
- Malformed/unknown policy, pending target changes and failed readback stay silent.
- The policy, launch ticket and foreground/unlocked state are checked again before
  display. Duplicate feedback for the same launch is suppressed.

External-launch observation supplies feedback when supported backend events are
available. It does not intercept external launches or add Hail's launch guard to
other launchers. Launch evidence is bounded and memory-only; this feedback records
no app usage history.

## Enforcement and automation

Verified network enforcement requires Android 13 or later and a working compatible
Shizuku, root or wireless-debugging backend. Refreeze observation requires Android 11
or later and a supported foreground observer. Unsupported controls have short static
requirements. Existing saved automation can still be disabled on older versions.

The Privacy lockdown switch requests or releases lockdown directly. Its existing
Quick Settings tile and launcher widget control the same saved request. Privacy also
configures the separate screen-off trigger. Disabling that trigger prevents future
automatic activation; it does not release existing lockdown. Turn off the Privacy
lockdown switch to release the current request. An existing request can be turned
off even when enabling new protection is unavailable. Offline cleanup remains
recorded for recovery; the switch does not claim that pending changes have completed.
Lockdown snapshots eligible Hail-managed apps, records ownership before changes,
attempts network denial first, then uses the existing freeze working mode. Network
failure can leave partial freeze-only protection. Release undoes only lockdown-owned
operations, preserving independent manual rules and freezes. It never launches
force-stopped apps.

Refreeze and lockdown retain managed-app whitelist, foreground/shared-UID and
critical-app exclusions. Unknown foreground state and active audio/calls defer
freezing. Keep media, navigation and call apps whitelisted when they must keep running.
Manual actions override queued automatic work. Installation identity and expected UID
checks prevent old recovery operations from affecting a replacement installation.

Runtime recovery and launch verification remain active where needed for enforcement;
they are not Privacy-screen audit controls. Operation/backend errors remain on the
relevant firewall and operation surfaces. Removing the dashboard does not turn a saved
request into verified protection.

The independent **Local** entry belongs in each app's expanded Firewall controls. It
combines LAN and IP loopback rather than suggesting that either alone proves local
isolation. Existing UID backends do not provide that complete independent scope, so
the entry is unavailable with an explanation. Privacy does not duplicate it with a
nonfunctional global toggle. Android Binder, intents, content providers and Unix
domain sockets are outside IP filtering.

## Data and protection boundaries

There is no privacy audit database, permission inventory or periodic privacy scanner.
Settings and operation ownership persist to apply/recover the chosen behavior. Existing
diagnostic files can be erased in Settings. Redaction does not erase older files or
change network enforcement.

A firewall restricts covered transmission; it cannot prevent local data collection,
erase already-sent information or hide installations/processes/activity from Android.
Apps sharing a UID share network policy. Freeze methods differ: suspension restricts
interaction without proving background execution has stopped.

Source and merged-manifest checks reject other-app permission mutation, arbitrary
privileged command routes and VPN APIs/services. Typed Shizuku/root operations remain
for freeze and UID firewall enforcement. No new permission-mutation authority, role,
device-owner enrollment or profile-owner enrollment is introduced.

## Verification

Regressions cover unconditional/conditional toast policy, malformed choices, real
all-network readback, launch protection, independent ownership, settings-only navigation,
toggle/delay persistence, device-lock handling, actual Recents exclusion, private
notifications and typed backups. Device tests retain no-VPN and permission-boundary
coverage. The release checker requires completed passing results; missing/skipped cases
fail. Source inspection and registered tests alone do not establish device success.
