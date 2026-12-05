# Disabled apps, execution and networking

## Disable mode

Hail's Disable modes apply Android's disabled setting for the current user, then verify that the installed app is disabled and force-stopped. Shell-backed Shizuku uses `DISABLED_USER`; root-backed Shizuku uses `DISABLED`. The verification also covers apps that were already disabled, so a repeated freeze repairs a missing stopped state instead of assuming that the prior operation is sufficient.

For an ordinary app, this prevents its normal activities, services, receivers and providers from starting and ends the app's processes. A process that has stopped cannot continue its own network connections. On supported UID backends, a confirmed installed-package transition also requests a separately journaled automatic firewall rule. Package freezing and network verification have independent outcomes: successful freezing does not prove that the firewall request succeeded. The separate Firewall tab can independently block networking while an app remains enabled; see [Firewall behavior](firewall-feature-parity.md).

Enabling restores component eligibility. Launching the app resumes its ordinary execution and network use. Hail preserves the app's data, permissions and network-policy settings. Android can cancel pending intents when an app is force-stopped, so previously scheduled work is not a snapshot that Hail restores automatically.

Explicit freeze actions show one short completion toast with the number of newly frozen apps. Already-frozen apps, repaired stopped states, and retained settings for uninstalled packages do not increase that count. The toast includes concise failure/unavailable counts and reports unverified network protection when applicable. Unfreeze actions and automatic screen-off work remain quiet. Result dialogs, count overlays, and snackbars do not return.

Valid API actions, `hail://` links, and legacy shortcuts execute without the “Allow this Hail action?” popup. Configured biometric authentication and request validation still apply. Auto Freeze runs directly, honors its configured exclusions, and skips retained packages that are uninstalled in the current profile. Explicit per-app controls can still change a retained system package's stored setting without reinstalling it. Actual package state and failure details remain available in the app and optional diagnostic log.

Automatic firewall reconciliation reads the current owned UID rules and their required chain state. Cached verification from earlier in the boot is not proof that a rule is still enforced. Unreadable or conflicting observations remain pending, with bounded recovery for transient failures. The normal debug export includes saved firewall state and historical verification receipts, clearly separated from fresh network testing.

## System-package limits

Disabled and stopped package flags do not prove that every operation associated with a system package has ended. Android can retain persistent system processes. Shared-UID siblings or a system service may carry out work outside the target package's own normal processes, including work delegated before the freeze. Another privileged actor can also change the package's state.

The described component restriction applies specifically to Disable modes. Suspend and Force Stop modes retain their separate Android semantics.

Android's metered-background-data policy is not a complete network block. Modern hidden connectivity APIs can manage UID firewall rules, but their chains are shared with Android and OEM policy, and a UID can represent multiple packages. Hail's automatic network protection uses the durable UID ownership journal and conflict/restoration checks. Thawing removes only the automatic claim; an independently requested manual block remains. An explicit per-app firewall removal is preserved rather than reacquired merely because the app remains frozen.

## Release verification

The Android device gate includes a dedicated executable fixture with a background service in a separate process and real loopback socket traffic. It exercises the actual Shizuku-backed Disable path, checks disabled and stopped state, process exit and cessation of acknowledged traffic, and confirms that enabling and launching resumes the fixture. The test does not give Hail the Internet permission or depend on an external server.

This establishes behavior for the tested ordinary app and Android image. It is not a device-independent guarantee for protected or shared system components.

## Android sources

- [Application-wide component enable checks](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/pm/pkg/PackageUserStateUtils.java)
- [ActivityManager force-stop and persistent-process handling](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/am/ActivityManagerService.java)
- [Android 15 stopped-state and pending-intent behavior](https://developer.android.com/about/versions/15/behavior-changes-all#stopped-state)
- [NetworkPolicyManager policy and derived-rule constants](https://android.googlesource.com/platform/frameworks/base/+/master/core/java/android/net/NetworkPolicyManager.java)
- [ConnectivityService UID firewall and shared debugging-chain commands](https://android.googlesource.com/platform/packages/modules/Connectivity/+/refs/heads/main/service/src/com/android/server/ConnectivityService.java)

Updated for Hail 1.13.24 on 2026-12-05. Physical ASUS verification remains outstanding.
