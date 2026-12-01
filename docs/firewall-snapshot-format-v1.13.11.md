# Hail 1.13.11 device-reported snapshot format failure

User report: ENABLE / SHIZUKU / FAILED / manual intent off / no ownership or recovery records reported / automatic protection present or pending / SNAPSHOT_MAP_FORMAT.

The report establishes a parser-stage refusal, but does not identify the exact rejected row or prove the cause is a particular ASUS firmware flag. The parser previously rejected any occurrence of "unknown", including the AOSP Java formatter's documented residual bitmap `UNKNOWN_MATCH(n)`, and native unknown summaries can discard recognized flags. Android source references: https://android.googlesource.com/platform/prebuilts/fullsdk/sources/+/refs/heads/androidx-tvprovider-release/android-35/android/net/BpfNetMapsConstants.java and https://android.googlesource.com/platform/prebuilts/fullsdk/sources/+/dc3f885ebe8ddc75bd9cf2d567eef4d1ed433a09/android-35/android/net/BpfNetMapsUtils.java.

Compatibility treatment:
- Accept only valid, nonoverlapping residual bitmaps outside the AOSP known mask. Preserve recognized denies; reject zero, overlapping, duplicate, oversized or contradictory masks.
- On API 35+, unfamiliar well-formed named OEM flags or native unknown summaries require successful privileged readback of both target chains for every ambiguous UID. Known deny/readback disagreement, malformed framing, permission/read failure, repeated UID or missing terminator fails closed. No fallback for older APIs that would recurse through snapshot-based metered readback.
- Existing Shizuku helpers may remain alive across app updates due to pending automatic protection. If such a helper returns the snapshot format category, the app uses an authorized, bounded, read-only dumpsys subprocess and the updated local parser, using the same helper for rule getters. No helper restart or ownership/journal deletion is necessary. No raw snapshot is exported. If an old helper refuses a core UID readback, that ambiguity remains a safe failure.
- Keep existing chain readback, ownership checks, mutation validation, and journal-before-write. Diagnostic exports use fixed subcategories only. Root/LADB old helper lifecycle behavior remains unchanged; physical ASUS reproduction and exact failing format are still unverified.

Tests cover documented residual masks, unknown OEM flag readback, contradictory/missing results, native summaries, malformed framing, no pre-35 fallback and preservation of foreign denies. Full Android CI and device testing are required before publication.
