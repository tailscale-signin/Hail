# Disabled apps, execution and networking

## Disable mode

Hail's Disable modes apply Android's disabled setting for the current user, then verify that the installed app is disabled and force-stopped. Shell-backed Shizuku uses `DISABLED_USER`; root-backed Shizuku uses `DISABLED`. The verification also covers apps that were already disabled, so a repeated freeze repairs a missing stopped state instead of assuming that the prior operation is sufficient.

For an ordinary app, this prevents its normal activities, services, receivers and providers from starting and ends the app's processes. A process that has stopped cannot continue its own network connections. This network effect follows from stopping execution; An ordinary freeze does not add an independent firewall rule. The separate Firewall tab can independently block networking while an app remains enabled; see [Firewall behavior](firewall-feature-parity.md).

Enabling restores component eligibility. Launching the app resumes its ordinary execution and network use. Hail preserves the app's data, permissions and network-policy settings. Android can cancel pending intents when an app is force-stopped, so previously scheduled work is not a snapshot that Hail restores automatically.

Freeze completion counts only targeted installed apps whose requested state was confirmed. An uncertain or failed result is excluded from the count and retained in the optional diagnostic log.

## System-package limits

Disabled and stopped package flags do not prove that every operation associated with a system package has ended. Android can retain persistent system processes. Shared-UID siblings or a system service may carry out work outside the target package's own normal processes, including work delegated before the freeze. Another privileged actor can also change the package's state.

The described component restriction applies specifically to Disable modes. Suspend and Force Stop modes retain their separate Android semantics.

Android's metered-background-data policy is not a complete network block. Modern hidden connectivity APIs can manage UID firewall rules, but their chains are shared with Android and OEM policy, and a UID can represent multiple packages. Hail does not enable a shared debugging firewall chain or revoke app permissions as part of an ordinary freeze. That would require separate ownership, conflict and restoration handling to avoid changing unrelated apps or leaving restrictions after re-enable.

## Release verification

The Android device gate includes a dedicated executable fixture with a background service in a separate process and real loopback socket traffic. It exercises the actual Shizuku-backed Disable path, checks disabled and stopped state, process exit and cessation of acknowledged traffic, and confirms that enabling and launching resumes the fixture. The test does not give Hail the Internet permission or depend on an external server.

This establishes behavior for the tested ordinary app and Android image. It is not a device-independent guarantee for protected or shared system components.

## Android sources

- [Application-wide component enable checks](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/pm/pkg/PackageUserStateUtils.java)
- [ActivityManager force-stop and persistent-process handling](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/am/ActivityManagerService.java)
- [Android 15 stopped-state and pending-intent behavior](https://developer.android.com/about/versions/15/behavior-changes-all#stopped-state)
- [NetworkPolicyManager policy and derived-rule constants](https://android.googlesource.com/platform/frameworks/base/+/master/core/java/android/net/NetworkPolicyManager.java)
- [ConnectivityService UID firewall and shared debugging-chain commands](https://android.googlesource.com/platform/packages/modules/Connectivity/+/refs/heads/main/service/src/com/android/server/ConnectivityService.java)

Reviewed for Hail 1.13.9 on 2026-11-28.
