# ASUS AI2501 smart bypass charging (experimental)

Settings → Battery protection. Off by default. This is a local, opt-in, visible foreground monitor; it does not alter app freezing or firewall ownership.

## Qualification and constraints
- ASUS AI2501 family, owner Android user, Shizuku shell or root UID. No separate su, no SELinux changes, no raw PMIC writes.
- With a wired charger, 25–85% battery and 0–45°C reported temperature, turn the native ASUS bypass off, on, then off and capture each state. The allowlisted candidates are /sys/class/asuslib/bypass_stop_charging and system pass_through. An absent or unchanging candidate is not a capability. Sysfs must report writable. Qualification is bound to firmware fingerprint and Shizuku UID; changing either requires requalification. A correlated observation does not prove causality or a physical power path.
- Enable a range only after qualification. The first automated request has a fresh compare-and-set and readback. UI reports request/readback and current separately, never a verified electrical bypass. Unsupported firmware stays manual.
- Range mode charges to the upper threshold, requests bypass until the lower threshold, then releases. Always mode honors the lower floor. One-time full charge releases Hail ownership but does not override ASUS's own charging limit. Native changes pause automation. Existing external bypass is not owned by Hail.
- Durable intent before mutation, recovery before reactivation after a process restart, pending restoration if access is lost. A denied or uncertain write is never blindly replayed. If restoration cannot occur, use the native ASUS switch or reconnect the same authorized privilege. An OTA may make restoration impossible from Hail; use native settings. Android force-stop, service killing, restricted boot, and Shizuku not starting after reboot can interrupt monitoring; no guarantee of enforcement while the monitor cannot run. No wake lock or exact alarm; deep sleep may delay evaluation.
- Automatic control is experimental until verified on the actual firmware. No undocumented Binder service, accessibility auto-clicking, unrelated charge-stop node or speculative manufacturer support is enabled. Root-backed Shizuku is supported; standalone su is not implemented. The quick tile opens controls instead of directly mutating hardware.

## Physical qualification matrix (not executed)
1. Record exact model, firmware, privilege UID, charger, port, baseline battery current and native mode.
2. Capture native OFF/ON/OFF using both side and bottom USB-C separately. Check candidate readback, sustained external power and net battery current under idle and gaming loads. Use an external USB power meter if available; near-zero battery current alone is not proof.
3. Enable 40–60%, cross both thresholds, test reconnect and inadequate external power. Confirm ASUS thermal and charge-limit settings retain authority.
4. Test manual native override, Game Genie conflict, Shizuku death/reconnect, permission revocation, screen off, process kill, reboot, update and failed restore. Confirm no new enable on unknown state.
5. Test 100% once, cancellation, wireless exclusion, notification visibility and Android 16/37 foreground service restrictions.
6. Disable automation and verify native normal charging resumes; confirm no competing controller is left running.

References: ASUS official ROG Phone 9 Pro documentation; Shizuku API; QSC-Battery ASUS device reports; USB PD Battery Bypass project. These candidate interfaces are not verified on AI2501 by the cited community reports.

## Tests
ChargingPolicyTest covers pure threshold decisions and differential qualification. Device tests remain required; a passing JVM test or command readback is not physical qualification.
