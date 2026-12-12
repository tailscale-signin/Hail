# Firewall engine device validation

The `verify` CI job runs the actual firewall backend and socket fixtures on Android 16 (API 36), using shell-backed Shizuku. Its existing network tests verify that packets stop while an unfrozen app keeps running, temporary access expires, foreground access ends when the app leaves the screen, and unrelated firewall ownership survives cleanup. The engine acceptance checker's default CI profile additionally requires all 11 cases below to finish exactly once and pass. Missing, skipped, failed, or duplicated completion records fail the gate.

| Acceptance case | Evidence | Runs in |
| --- | --- | --- |
| Partial activation and backend recovery | A real installed UID is denied before the configured backend becomes unavailable. A second installed target remains selected, requested, pending and eligible for bounded retry; an independent read through the live Shizuku helper proves it has no deny or protection badge. Counts remain 2 requested, 1 verified and 1 pending. Restoring the backend reconciles that request to 2 verified without losing the first deny. | CI and physical session |
| Confirmed absent target | A real privileged lookup confirms exact-user absence. The operation explicitly skips the absent unowned target, preserves selection for reinstall and verifies only the remaining installed app: 1 requested, 1 verified and 0 pending. The absent app receives no badge or retry debt. Subsequent manual stop preserves an independent automatic deny. | CI and physical session |
| Entire selection confirmed absent | Exact-user absence of the only selected target produces `NO_TARGETS` and failed protection with 0 requested, 0 verified and 0 pending. Selection remains intact; skipping absence never manufactures an enabled firewall or a protection badge. | CI and physical session |
| Pending reconciliation | A deliberately staged lost completion record is recovered through the live backend. Retrying one rule preserves another verified deny. Pending allow and deny counts clear only after readback succeeds. | CI and physical session |
| Watcher stream recovery | Stopping the actual foreground subscription causes the running service to start another subscription. The replacement observes the visible app and restores its deny after it leaves the foreground. | CI and physical session |
| Automatic and manual ownership | Freezing and thawing preserve an independently requested manual rule; manual disable preserves an automatic rule; explicitly removed automatic protection stays removed. | CI and physical session |
| Foreground verification ledger | A dynamic Focus Tracker deny enters the requested and verified ledger. A temporary foreground allow removes the active badge, and leaving Hail restores the real deny and its verification. | CI and physical session |
| External rule drift | An external writer clears a fixture UID rule after successful verification. Reconciliation invalidates the old badge, preserves the ownership record, reports a conflict, and does not overwrite the external change. | CI and physical session |
| Disabled shared chain | After direct shared-chain fault injection, reconciliation enables the chain while reading back unchanged UID rules without replaying their writes. | Disposable CI emulator only |
| Explicit profile control | A profile tile or widget can enable a stopped firewall. While the mutation lock is held, its accepted selection and On request are persisted; a newer Off wins and removes the profile's verified rule after its queued activation completes. A later automatic profile refresh cannot reverse the stop. | CI and physical session |
| Unknown package state and explicit release | Unreadable package metadata invalidates verified status without acquiring a new deny. A durably recorded explicit release still removes the owned fixture rule. | CI and physical session |

The standard device suite also clicks the rendered Quick Settings tile with an unavailable backend and a held mutation lock. It verifies immediate durable intent, foreground execution for 31 seconds after shade dismissal, rapid taps, final cleanup-pending presentation, and controller shutdown. This uses the real SystemUI entry point rather than calling the dispatcher directly. The same-boot replay and reboot-policy cases use durable-store unit tests; they do not claim physical process-death testing.

The pending-record setup is fault injection at the durable policy boundary. It does not claim to reproduce a particular OEM readback failure. The stream test disconnects the foreground subscription; it does not kill the Shizuku server. Separate unit and journal tests exercise bounded readback retries, malformed or delayed observations, interruption, and ownership rules.

## Physical-device status

**The ASUS device that produced the diagnostic has not been tested in this development environment.** No physical Android device or local emulator is attached here. CI evidence from an Android 16 emulator is not evidence of ASUS firmware compatibility. Run the opt-in procedure below on the affected device, and attach the generated results before claiming that its original `READBACK_FAILED` issue is resolved.

The physical runner executes 10 live UID-policy acceptance cases and requires every one to complete exactly once and pass. It deliberately does not invoke `automaticReconcileRepairsDisabledChainWithoutReplayingUidWrites`: that test directly disables a shared Android firewall chain and is restricted to the disposable CI emulator, because doing so could affect another firewall's real-device rules. The physical runner never labels a device as a CI fixture or broadens the permission to modify the two fixture UIDs. Its `engine-results.json` identifies the `physical-device` profile and records the excluded case and reason under `notRunCases`; 10 passing cases do not mean the eleventh ran.

The physical runner does **not** certify physical packet blocking, reboot recovery, actual Shizuku server death, or work-profile behavior. Those require the manual checks below. The generated JSON reports label these limits explicitly.

## Set up a dedicated test session

Use a spare device or a controlled test session. These tests temporarily change UID networking rules, freeze and thaw the two fixture apps, open activities, and replace Hail Debug's firewall preferences while each case runs. A `finally` block restores preferences, package enabled states, and owned rules. Interrupting the instrumentation process or unplugging the device can prevent cleanup, so keep the device connected and unlocked.

1. Build or download **matching debug and Android test APKs from the same commit**. Use the `Hail-debug` and `Hail-debug-androidTest` CI artifacts, or build locally:

   ```bash
   ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
   ```

2. Build the disposable network fixture APKs. This command only creates files; it does not install anything:

   ```bash
   bash .github/scripts/install-network-fixture.sh --build-only /tmp/hail-firewall-fixtures
   ```

   The fixture builder requires the same SDK as CI: Build Tools 36.0.0 and the `android-37.2` platform. The fixture names are `com.aistra.hail.testfixture.network` and `com.aistra.hail.testfixture.networkcontrol`. Do not use these package IDs for personal apps or data.

3. Select the exact device serial with `adb devices`, then install the matching APKs and both fixture APKs with `adb -s SERIAL install -t PATH`. Hail Debug uses `com.aistra.hail.debug`; it is separate from the signed release app. The runner does not install APKs, erase application data, restart Shizuku, or change an existing release installation.

4. Start Shizuku through its normal wireless-debugging or ADB setup on the device. Use its shell mode (UID 2000). Open Hail Debug and grant its Shizuku permission. Turn off Hail Debug's manual firewall and any automatic freeze protection; complete any recovery shown by its UI. Stop other firewall tools for this controlled test session. Leave the normal release app's automatic protection inactive during the test so it cannot reapply rules concurrently. If the debug app has outstanding ownership records, the test refuses to start until they are recovered.

5. Run from the repository root, choosing a new output directory for each run:

   ```bash
   bash .github/scripts/test-firewall-engine.sh \
     --device SERIAL --allow-policy-changes \
     --report /tmp/hail-firewall-device-run
   ```

   The explicit flag acknowledges temporary policy changes to the two test UIDs. The permission dialog may appear if Shizuku has not yet authorized the debug app. The test runner requires every scenario to complete; it rejects a skip caused by missing fixtures or permission.

6. Review `engine-results.json`, `TEST-firewall-engine.xml`, `runner.txt`, `environment.json`, `debug-package.txt`, and `firewall-log.txt`. The environment record identifies the model, Android API, firmware fingerprint, and checkout commit. Confirm that the installed APKs came from that commit; the checkout revision alone does not prove the identity of an already installed APK. Logs and package details can contain device information; inspect them before sharing.

## Checks on the affected ASUS firmware

Record the Hail version and commit, Android version, model, firmware fingerprint, Shizuku version, and whether Shizuku runs as shell or root. Keep the original v1 diagnostic beside each new v2 diagnostic. Mark every row `PASS`, `FAIL`, or `NOT RUN`, with observed counts and timestamps; absence of a failure is not a pass.

| Action | Required observation |
| --- | --- |
| Select the same apps that produced the original partial enable, then enable once. | Selection remains intact. Requested, verified, pending block, and pending allow counts agree with what the device can verify. Pending apps show an amber pending badge, and the overall state stays partial or failed until verification succeeds. |
| Wait for the bounded automatic retries, then reopen Hail. | Pending rules are retried without repeatedly rebuilding the complete target set. Permanent authorization or capability failures stay visible. Record retry and readback diagnostics; a successful shell command alone is not enough. |
| Use a controlled non-loopback network probe in a selected, running app; keep an unrelated app connected. | Selected app packets stop while its process continues, and the unrelated app still communicates. Do not use `adb reverse` or localhost as proof: loopback can bypass UID packet policy. The CI fixture's `10.0.2.2` endpoint is emulator-specific. |
| Freeze, then unfreeze a manually firewalled app. | The app becomes runnable again while the separate manual firewall protection stays active. |
| Freeze another app automatically, then disable only the manual firewall. | The automatically protected app stays denied. Thawing it removes its automatic ownership without removing other manual rules. |
| In foreground mode, open the selected app, leave it, then lock the screen. | Temporary access follows the verified visible app and returns to deny when it leaves or the screen locks. A missing watcher must not leave a permanent allow. |
| Stop and restart Shizuku using its own UI during foreground mode, then reopen Hail. | Connection loss is shown; temporary access expires or is revoked. After permission and connection return, the watcher recovers and pending intent is reconciled. Record server-death and reconnect diagnostics separately from the automated stream-stop case. |
| Reboot with automatic start disabled, then repeat with the explicitly enabled start preference. | Behavior follows the selected start preference. Previous-boot verification is not presented as current evidence before a fresh readback. |
| If applicable, repeat with a work-profile target and shared-UID targets. | Explicit user/profile identity is preserved. Unresolved or inaccessible targets stay pending or failed; unrelated UIDs are untouched. |
| Repeat enable, delta selection, and disable with an unrelated rule owned by another firewall in a controlled session. | Hail changes only its own verified ownership. It refuses uncertain restoration and preserves the unrelated rule and a chain still needed by another owner. |

## Cleanup after interruption

Open Hail Debug and disable its manual firewall. Thaw each `Hail network fixture` app and use the app's recovery action if offered. Verify that both fixture UIDs are allowed before uninstalling the fixtures and the debug/test APKs. Do not reset the entire Android firewall chain or delete an ownership journal to make a failure disappear; that can remove another app's policy or discard the information needed to restore Hail's own rules. Retain the failing report and collect a fresh diagnostic before making another test attempt.

## CI use

The existing `test-device-actions.sh` invocation on API 36 calls:

```bash
bash .github/scripts/test-firewall-engine.sh \
  --ci-log app/build/outputs/androidTest-results/connected/fixtures/runner.txt \
  --report app/build/outputs/androidTest-results/connected/fixtures/firewall-engine
```

This uses the default 11-case CI profile and checks the already executed tests instead of running them twice. Only the explicit physical-device runner selects the 10-case `physical-device` profile; a 10-case log cannot pass the default CI checker. The resulting report is included in the existing `android-test-report` artifact. There is no additional job name: `verify` remains the required release gate, and all earlier CI gates remain in place.
