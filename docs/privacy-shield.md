# Privacy Shield 3.0

Privacy Shield controls Hail-owned freeze and UID firewall operations. It never changes
another app's permissions, app-ops, accessibility access, notification access or protected
Android settings. The Privacy tab remains one of the five main destinations; About is in
Settings. The previous privacy auditor, app inventory, capability filters, audit cache and
package-change scanner have been removed. There are no Hail privacy profiles: automation
uses existing managed apps, exclusions and firewall selections.

## Feature coverage

| Control | Implemented behavior | Boundary |
| --- | --- | --- |
| Protected launches | Check existing authorized network policy before thawing and immediately before a Hail launch; repair stale rules. Strict launch protection refuses a launch that cannot be verified. | External launchers do not pass through Hail's launch path. The guard does not authorize a new block for an unrelated app. |
| Network blocking | Apply and read back supported UID rules. Manual, automatic freeze and lockdown protection retain independent ownership. | A block prevents covered transmission; it does not prevent local data collection or delete previously transmitted data. Apps sharing a UID share network policy. |
| Selective DNS tracker filtering | Not enabled. | Hail has no DNS filtering service, list updater, custom resolver or tunnel. UID rules block a selected app's traffic as a whole. |
| Android Private DNS | Open Android's public network settings on Android 9 or later, with a system-settings fallback. The card says **Managed by Android**. | Hail neither reads a configuration as proof of active protection nor changes it. Android and the user manage the setting; there are no Hail DNS counters or active badges. |
| Background refreeze | Reuse foreground transition events and a bounded user-selected delay. Recheck foreground, whitelist, lock state and activity safety before an automatic operation. | Unknown foreground state and active audio/calls defer freezing. The managed-app whitelist is the place for media, navigation and call exceptions. |
| Privacy lockdown | Apply protection to eligible managed apps from the dashboard, Quick Settings tile or widget. Journal operation ownership before changes and retain failed work for recovery. | Release restores only operations owned by lockdown. It preserves pre-existing manual rules and freeze state; partial results stay visible. |
| Android profiles | Show only public accessible-profile count, current-profile managed state and platform availability. Offer system settings and setup guidance. | No profile enrollment, app relocation, hidden-profile enumeration, cross-profile data copying or installation invisibility. Availability of an API does not prove that an OEM exposes Private Space. |
| Leak prevention | Guard Hail launches, apply whole-app rules and recover authorized protection when the backend returns. | This cannot erase Android usage history or guarantee that an app cannot collect data locally. |
| Verification | Read back selected enforced targets and show requested, verified, failed and pending counts, evidence age and errors. | Fresh evidence is bounded and memory-only. A saved selection or previous successful operation is not a current verified result. No installed-app capability scan runs. |
| Automatic recovery | Retry existing Hail-owned operations and opt-in manual protection on a supported backend. | Explicit manual Off remains Off, including after migration and when an old reconnect preference is enabled. Permissions and Android settings are never restored by Hail. |
| Protection feedback | Show current status, concrete failures and the existing exact `Firewall enabled` launch toast only with fresh rule evidence. | No privacy score, universal green shield, periodic privacy scanner or claim that all traffic everywhere is covered. |

## Network scope and Android handoff

Hail creates **no VPN connections**. The earlier full-block VPN backend and Wi-Fi-only
selector have been removed, along with the proposed DNS VPN implementation. There is no
replacement proxy, packet processor, local resolver, browser-DNS path or socket-based
filter. The Privacy tab has no tracker-list downloads, custom domain rules, DNS provider
inputs, DNS connection tests, VPN consent flow or synthetic traffic statistics.

The Private DNS button resolves `android.settings.WIRELESS_SETTINGS`, then general
Settings if required. Only an exported system handler is accepted. It sends no provider
name, settings value or configuration extras and performs no settings mutation. Android
Private DNS is outside Hail's enforcement evidence.

Firewall backends are Shizuku, root and wireless debugging. Verified UID protection
requires Android 13 or later and compatible observable network-policy APIs. Unsupported
versions and unavailable backends are shown as unavailable; there is no VPN fallback.
A saved legacy VPN configuration migrates to inactive Shizuku with selected app choices
preserved. Starting protection on the replacement backend requires an explicit enable.

## Ownership and automation

Freeze and firewall operations record ownership before mutation. Successful changes and
uncertain interrupted operations remain available for recovery. Lockdown does not take
ownership of an app that was already frozen, and release does not thaw that app. Manual
freeze/thaw actions relinquish automatic freeze ownership. Saved package installation
identity and expected UID are checked before protected mutation and readback, so an old
record cannot silently change a replacement installation. Releasing a force-stop-owned
operation never launches the app.

The launch guard checks only existing authorized policy. With strict mode disabled, a
launch may proceed with an explicit unverified outcome; this is not reported as verified
protection. The launch toast needs fresh enforcement evidence and a foreground recheck.

Refreeze is event-driven. Returning to the app, locking the device, losing the observer,
changing exclusions or performing a manual action cancels or rechecks pending work.
Choose a delay from 1 to 300 seconds. Keep media, navigation and call apps whitelisted;
active audio and calls are treated conservatively across the device. The UI reports when
the required foreground observer is unavailable.

## Data and permission boundary

There is no privacy audit database or inventory cache. Profile metadata contains only
counts, current-profile managed status and platform availability. Persistent privacy
settings and operation ownership exist to apply and recover the user's chosen actions;
evidence ages are not restored as if they were fresh after process death or reboot.

Optional diagnostic redaction is off by default. When enabled it removes raw diagnostic
text and absolute timestamps, pseudonymizes app and operation identifiers, and retains
bounded structural fields and aggregate numeric/boolean evidence. Existing diagnostic
controls still allow logs to be cleared. This setting does not change enforcement.

The source and merged-manifest privacy boundary checks reject permission mutation
permissions, arbitrary privileged command routes and VPN APIs/services. Typed internal
Shizuku/root transports remain for freeze and UID firewall operations. This is an
application behavior boundary, not a claim that a privileged bridge is an OS sandbox.
No new permission/app-op mutation authority, role, device owner or profile owner is used.

## Verification

JVM tests cover ownership decisions, recovery policy, evidence expiry, background
refreeze decisions, settings compatibility, diagnostic redaction and the permission
boundary guard. Device tests exercise actual Privacy navigation, toggles/recreation,
absence of auditor classes, Android-managed DNS handoff, exactly three privileged
backends, absence of VPN services and safe system-settings resolution.

Disposable emulator traffic fixtures check stale manual-rule repair before a Hail
shortcut can thaw and launch an app, strict rejection before thaw with an unavailable
backend, independent manual/lockdown ownership, metered-only policy preservation,
unrelated thaw after evidence invalidation and original-UID identity fences. The UID
fence test checks live traffic both before a refused deny and after a refused release.
A separate navigation test performs the legacy VPN migration with a remembered auto-start
preference and verifies that opening or recreating Firewall cannot reactivate manual Off.
The release checker requires completed passing results; missing or skipped cases fail.

Source inspection, compilation and test-name registration do not establish device
success. Record the exact release revision, actual CI results and device limitations;
do not describe unexecuted scenarios as passed.

## Android references

- [Android 9 DNS privacy](https://developer.android.com/about/versions/pie/android-9.0-changes-28#dns-privacy)
- [Public wireless settings action](https://developer.android.com/reference/android/provider/Settings#ACTION_WIRELESS_SETTINGS)
- [Private Space architecture](https://source.android.com/docs/security/features/private-space)
- [Accessible user profiles](https://developer.android.com/reference/android/os/UserManager)
