# AGENTS.md

Guidance for AI coding agents and reviewers in the tailscale-signin Hail Android fork. Read the README and relevant build configuration, source, tests and CI workflows before making changes. Preserve existing package identity, user data and distribution/signing compatibility. Follow existing code style and use the repository's Gradle wrapper and applicable CI commands; verify the actual task names from the project configuration.

## Pull request review guidelines

These instructions apply to human and automated reviewers, including Codex. Review the actual PR diff against its current base, follow affected call sites and tests, and prioritize actionable regressions introduced by the change. Preserve established behavior unless the requested change explicitly supersedes it.

- **P0/P1 first:** flag exploitable security/privacy defects, data loss, unsafe device state, crashes or unusable core flows, and release-gate bypasses; also report concrete lower-priority regressions when review scope permits. Avoid speculative or style-only findings.
- Cite the affected changed file and line, triggering conditions, user-visible impact, severity, and a targeted fix or regression test. Distinguish observed evidence from inference; don't claim tests passed unless executed or independently verified. Report unreviewed scope and missing evidence, not false assurances.
- **Concurrent workers:** inspect the active PR's latest head/base and recent commits; check for lost implementations, reverted fixes, stale generated files, duplicate/conflicting owners and accidentally removed tests. Use isolated worktrees/branches for edits, fetch before integration, preserve other workers' changes, and never force-push or reset a shared branch. If head/base moves, refresh the diff and invalidate stale readiness evidence. Coordinate integration with one designated merge/release owner.
- **Android stability/performance:** check lifecycle and process death, cancellation, thread safety, main-thread I/O, ANRs, memory/native-resource leaks, unbounded queues/retries, startup, UI jank, battery/thermal regressions, permissions, OS/device variations, accessibility and storage migrations. Require representative regression tests and label device-only or performance claims unverified until measured.
- **Privacy/security:** inspect credential storage and redaction, logs/diagnostic exports, network trust, authorization and least privilege, intent/IPC boundaries, dependency/artifact integrity, injection and untrusted inputs. Do not expose secrets in review comments. Never weaken permission, authentication, signing or security gates to get a green build.
- **CI/release truth:** verify the exact current head and base, live branch/ruleset requirements, applicable check inventory (including pagination), and real conclusions; missing, pending, skipped, cancelled, stale or unknown required checks are not green. Do not weaken tests, hide failures, bypass required gates, or claim success from a partial run. A mergeable PR is not a verified release. Only an authorized coordinator may merge the expected head and publish after independent resulting-main checks and signed artifact/version/provenance verification. Do not infer publication from a workflow start or tag alone. Keep reviews read-only unless separately asked to implement fixes.

### Hail: high-risk review areas

- **Freeze/unfreeze and backend correctness:** verify disable, hide, suspend, force-stop and restore against observed Android package state for the correct user/profile. Distinguish requested, accepted, observed, failed and unsupported states. Preserve app data, safe defaults, exemptions and reversibility; prevent unintended freezing of critical packages or Hail itself. Check bulk actions, shortcuts, schedules, reboot, cancellation, timeouts, partial failures and repeated operations.
- **Shizuku/root/device-owner capabilities:** verify backend readiness, permissions, service death/reconnect, user/profile boundaries and graceful fallback. Never silently escalate privileges, assume inaccessible vendor interfaces work, or report unsupported operations as successful.
- **ASUS/ROG features:** check device capability detection, non-ASUS UI behavior, X Mode/Dynamic/Ultra Durable, FPS and per-app power controls, charge thresholds/pass-through and vendor service/sysfs availability. Validate read-back, previous-state restoration, timed expiry, reboot/service-loss recovery and conflict with system settings. Distinguish desired versus effective state.
- **Firewall/network:** verify per-app Wi-Fi/cellular controls, vendor Mobile Manager capability and permission checks, VPN coexistence, accurate unsupported-state reporting and safe rollback. Do not falsely represent blocked traffic or imply Hail provides VPN enforcement when it does not. Avoid leaving devices unexpectedly offline.
- **UI and lifecycle:** check managed/frozen/active counts, persistent notifications, status indicators, accessibility, background restrictions, Android version/ROM variations, preferences, migration and package change handling; ensure UI never promises unverified state.
- **Compatibility and publication:** preserve backend/API compatibility, APK identity, version progression, signing certificate continuity and verified upgrade path for this fork. Never substitute an unrelated upstream signing key or expose signing secrets. Require applicable Android checks and explicit physical-device limitations before release. Windows Gateway and AI plugins are GPT Mobile AI concerns, not Hail requirements unless an actual Hail change introduces them.

## Implementation and acceptance protocol

These requirements apply to coding agents as well as reviewers.

1. Before editing, record the task scope, current remote head/base, affected feature owners, existing tests and acceptance criteria. Read applicable nested instructions. Use a separate worktree or branch for overlapping work; coordinate ownership before editing shared files.
2. Preserve unrelated implementations and user data. Trace changed behavior from UI/configuration through persistence, dispatch, backend and result handling. Add a regression test that fails before the fix where practical; never delete or weaken assertions to hide a failure.
3. Maintain a task ledger mapping each requirement to changed paths, tests, observed results and outstanding limitations. Distinguish implemented, tested, integrated, merged, published and installed. A commit or successful build alone is not completion.
4. Fetch before integration and push; reconcile concurrent changes without force or destructive reset. Keep long-running qualification candidates frozen until their checks settle; batch incoming changes between runs. Requalify any changed candidate and coordinate with the designated release owner.
5. Use bounded recovery for transient failures, preserve completed work and report precise blockers for unavailable capabilities. Respect cancellation and authorization; never blindly replay an uncertain mutation.
6. Record exact revision, test commands, exit results, skips and relevant artifact identities. Compare performance against equivalent baseline workloads; report unmeasured device behavior explicitly. Never fabricate evidence.
7. Before merge, inspect all applicable required checks and live rules against the current head/base. Before publication, verify resulting-main checks, version progression, artifact hashes, signing continuity and actual release assets. Do not bypass existing gates.
8. Prefer existing CI and regression harnesses. If a safeguard lacks executable coverage, add a targeted check with a negative control when modifying that subsystem; document remaining gaps. Instructions alone are not an automated enforcement mechanism.

### Device-state acceptance
- Test single and bulk battery-saver selection, Ultra Durable activation on supported ASUS devices, idle frame-rate behavior, and restoration on exit, cancellation, reboot or service loss.
- Verify effective state through supported read-back; never claim a vendor operation succeeded solely from command acceptance. Cover Shizuku/root/backend loss, unsupported devices, firewall rollback and safe package exemptions.
- Preserve signing identity and upgrade compatibility; do not publish a documentation-only change as a new binary release unless requested.

