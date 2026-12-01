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

## Second review increment
- Classify textual permission failures, timeout, missing service, read/size/process failures, malformed or incomplete maps and concurrent map changes. Refuse duplicate/mixed map sections, duplicate UID entries and unknown flags. Do not log raw dump contents. Preserve the 1 MiB bound and drain excess stdout rather than allowing a full pipe to block dumpsys.
- Cross-check the parsed chain state against the privileged getter before a chain claim or restoration; disagreement stops mutation and retains the journal.
- Distinguish Shizuku binding exceptions, timeout and invalidation. Never bypass recovery of a previous helper.
- AOSP references: https://android.googlesource.com/platform/packages/modules/Connectivity/+/refs/heads/main/service/src/com/android/server/ConnectivityService.java and https://android.googlesource.com/platform/frameworks/libs/net/+/a9f72028e7e51f3808108e08611dc785beafccb3/common/device/com/android/net/module/util/BpfDump.java. The ASUS firmware still needs a real diagnostic capture.
- Existing helper versions remain unchanged pending guarded upgrade testing. No automatic reinstall, root escalation or ownership reset is introduced.

## Third review increment — root helper integrity and uncertain completion
Root helper DEX selection is content-addressed, verified and atomically staged. The legacy cached DEX is not deleted; an existing live helper with a different artifact identity is not automatically terminated. Root command delivery or reply loss is an uncertain result, not permission to replay. Pending late replies are drained before another command; a partially written transport remains blocked. Subsequent batch mutations stop on uncertainty. Existing ownership records remain the authority for recovery. Regression tests cover identity, corruption, empty assets, timeout, late reply, partial write and explicit failure.

Shizuku migration remains deliberately separate: its version mismatch removes the previous server-side service record (see https://github.com/RikkaApps/Shizuku-API/blob/master/server-shared/src/main/java/rikka/shizuku/server/UserServiceManager.java). Do not increment the version until the prior live helper is safely inspected and lease recovery is confirmed. LADB reinstall is also not automatic. AOSP Java owner-map formatting was cross-checked against https://android.googlesource.com/platform/packages/modules/Connectivity/+/d43a4fdbfdc175a070b3688f7dbbfc52a33a7a88/service/src/com/android/server/BpfNetMaps.java.

## Fourth review increment — guarded Shizuku migration
Use Shizuku API 12+ non-creating peekUserService before binding. The live version is observed on API 13+, and unknown/API 12 or newer service revisions are retained, not blindly downgraded. The only automatic live replacement is the known build-46 helper (4607), on initial acquisition before any helper has been exposed to app callers, with no manual/automatic/pending recovery or active watcher, an exact OK from foreground lease restoration, successful watcher shutdown, and rechecked recovery state. All other live helpers remain available for restoration; after normal recovery and a fresh app process they can be reconsidered. New helpers use independent protocol revision 4708. Library metadata is aligned with build 47 without using it as a destructive service-version trigger. No forced removal, credential change, journal deletion, or backend switch. API 11 lacks the required non-creating probe and is rejected explicitly. The Shizuku source and API contract are documented at https://github.com/RikkaApps/Shizuku-API/blob/master/server-shared/src/main/java/rikka/shizuku/server/UserServiceManager.java and https://github.com/RikkaApps/Shizuku-API/blob/master/api/src/main/java/rikka/shizuku/Shizuku.java. Physical Shizuku migration and concurrent recovery remain acceptance tests; unit policy tests alone do not prove real Binder lifecycle behavior.
