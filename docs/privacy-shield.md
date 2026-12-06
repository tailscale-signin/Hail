# Privacy Shield 2.0

Privacy Shield combines Hail's existing freeze and firewall controls with a read-only
access audit and Android-managed isolation. It **does not change other apps' permissions**.

The Privacy tab is one of the five main destinations. About is available in Settings.
The UI separates Hail enforcement, Android settings reviews, and operating-system limits.
It does not present a single green shield as proof of complete privacy.

## Feature coverage

| Requested area | Implementation | Boundary |
| --- | --- | --- |
| App discovery protection | Audit broad package visibility and provide isolation guidance. | Hail cannot suppress other apps' package queries or hide an installation from Android. |
| Usage access protection | Identify usage-access declarations and open Android's usage-access settings. | A declaration is not a verified grant; Hail never changes the app-op. |
| Launch tracking protection | Review usage and accessibility access together. | No deletion of Android activity history; the new observer stores no launch history. |
| App inventory auditing | Searchable current-profile inventory with capability filters, enabled service states, and explicit unknown/partial results. | Includes Hail itself; narrower manifest queries and implicit visibility are not exhaustively observable. |
| Background tracking protection | Connect to Hail's managed apps and existing freeze/screen-off controls. | Disable, stop, hide, and suspend are different restrictions. Suspension alone is not proof of no background collection. |
| Network telemetry blocking | Reuse existing verified UID/VPN firewall enforcement and show saved verification separately from intent. | Blocking transmission does not prevent local collection or remove already transmitted data. |
| Accessibility privacy | Read enabled accessibility services; show declarations separately; open system accessibility settings. | No service is enabled or disabled by Privacy Shield. |
| Notification privacy | Read enabled notification-listener packages and declared services; open notification-access settings. | No listener access or runtime notification permission is changed. |
| Private profile integration | Show only accessible profile metadata; provide Android 15+ Private Space setup guidance and work-profile settings handoff. | No HOME role, hidden-profile permission, profile enrollment, app relocation, or copying of private app data. Install Hail in the relevant profile for its existing supported controls. |
| Automatic privacy restoration | Expose existing backend reboot/reconnection preferences and retry Hail-owned firewall recovery. Preserve manual versus freeze-owned policy and explicit Off. | Permission/app-op/settings grants are never recorded or restored. Unavailable backends remain visibly unavailable. |
| Android telemetry controls | Resolve official system privacy/security settings with safe fallback and vendor-neutral guidance. | No universal telemetry-disable claim or hidden settings writes. |
| Firewall launch toast | Show exactly `Firewall enabled` after fresh network-block readback and a foreground recheck, or briefly valid evidence of a successful Hail launch when task inspection is unavailable. | Skip unverified/stale/configured-only rules; reuse foreground callbacks without a new periodic privacy scanner. |

Performance protection is shared across these features: a cancellable, serialized,
in-memory audit cache; package-change invalidation while the tab is visible; lazy UI rows;
and no usage-statistics history, notification-content collection, disk audit database,
or periodic privacy worker. Foreground toast state is bounded and kept in memory.

## Protection levels

1. **Standard protection:** Hail-owned freeze/firewall controls and user-managed access reviews.
2. **Advanced isolation:** Android Private Space or an existing work profile, configured by
   the user through Android. A supported OS version does not prove that the OEM exposes
   Private Space. An unlisted profile is not assumed absent.
3. **Operating system protection:** informational guidance. Hail cannot make apps,
   running processes, or usage records invisible to Android itself. Root access alone
   does not provide that guarantee.

## Permission boundary

- Removed the existing `MANAGE_APP_OPS_MODES` manifest request.
- Removed unused background app-op setters.
- Removed the Settings Terminal and the public arbitrary root/Shizuku command wrappers.
- Replaced the parameterized root grant helper with a fixed, no-argument operation
  that authorizes only Hail's own existing component-freeze mode.
- Privacy audit and settings code cannot depend on a privileged command executor.
- No runtime grant/revoke authority, secure-settings write authority, role management,
  or new device/profile-owner enrollment is requested.
- Settings links resolve exported system handlers and handle missing/OEM-restricted
  activities. They do not perform the user's settings change.

Existing internal authenticated shell/root transports are retained for typed freezing
and firewall operations. This is a tested application-behavior boundary, not a claim
that Android has made a Shizuku/root bridge intrinsically incapable of other operations.

## Verification

`scripts/check-privacy-boundary.py` checks production source and manifests for forbidden
authorities and mutation routes. It also accepts `--manifest` to inspect built merged
manifests. `scripts/test_privacy_boundary.py` verifies that the guard rejects regressions.
Android CI runs both source and merged-manifest checks.

JVM tests cover capability classification, unknown service state, cache concurrency,
invalidation during reads, cancellation, expiry, failed-source retry, settings compatibility,
and firewall toast transition/verification policy. Android tests check the installed
permission boundary, real Privacy tab navigation, audit contents, settings handoff,
and existing firewall/freeze behavior. The device gate requires actual completed results.

No assertion of on-device success should be made from static checks or compilation alone.
The pull request's exact commit and Android CI results are the verification record.

## Android references

- [Package visibility](https://developer.android.com/training/package-visibility/declaring)
- [Settings actions and compatibility](https://developer.android.com/reference/android/provider/Settings)
- [Accessibility service enumeration](https://developer.android.com/reference/android/view/accessibility/AccessibilityManager)
- [Notification-listener package enumeration](https://developer.android.com/reference/androidx/core/app/NotificationManagerCompat)
- [Private Space architecture](https://source.android.com/docs/security/features/private-space)
- [LauncherApps and hidden-profile access](https://developer.android.com/reference/android/content/pm/LauncherApps)
- [Accessible user profiles](https://developer.android.com/reference/android/os/UserManager)
