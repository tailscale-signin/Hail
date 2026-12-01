# Firewall activation investigation — v1.13.10 / build 47

Baseline: 057249af8873bb121b6804c0854a5f5a8dc0787a. This review branch does not merge or publish a release.

## Confirmed failure propagation
- Backend exceptions, missing replies and malformed snapshots become distinct operation-local failures.
- Chain write acknowledgement preserves helper error text; routing and activation consume their own result instead of a shared error.
- Shizuku bind failures and pending prior-helper recovery are distinguished without weakening lease retirement.
- UID read and restore paths retain ownership checks and journal-before-mutation behavior.
- Existing Boolean/nullable compatibility wrappers remain; shared lastError is not used by the changed routing/activation or owned-rule paths.
- Unsupported/OEM-specific dump parsing is not relaxed. The device's exact runtime failure remains unknown.

## Device acceptance and deferred work
Host versionCode 47 but firewall BuildConfig VERSION_CODE 46. This is a possible stale-helper cause (Shizuku service version and root DEX stamp). Do not simply kill helpers or clear their state: first establish migration/foreground-lease restoration behavior, then derive helper artifact identity from its content and a synchronized build version. No helper version change is included in this branch.
On ASUS Android 16 verify authorized Shizuku bind, full owner map shape, chain 9 readback, rule application, shared UID denies, freeze protection, manual stop and safe recovery. Test negative permission, no helper, malformed map, foreign rules, failed write/readback, and prior helper lease recovery. VPN activation errors must come from its own executor. No unrestricted dumps or private journal export.
Run :firewall:testDebugUnitTest and existing ownership/instrumentation suites before merging. Physical-device verification is required. No device execution is claimed.
