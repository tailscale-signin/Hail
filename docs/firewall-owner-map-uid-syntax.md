# Hail owner-map UID syntax follow-up (1.13.14)

Reported: ENABLE / SHIZUKU / FAILED / automatic protection present or pending / SNAPSHOT_MAP_FORMAT, SNAPSHOT_MAP_ROW, SNAPSHOT_ROW_UID_SYNTAX on build 50.

This narrows the refusal to the row-key grammar; the actual OEM text is still unknown. AOSP's Java owner map uses a decimal UID followed by match names and an optional interface index:
https://android.googlesource.com/platform/packages/modules/Connectivity/+/9456c35580503eb74c7643d98b2dbf919845dd13/service/src/com/android/server/BpfNetMaps.java
AOSP BpfDump emits deletion and dump errors explicitly:
https://android.googlesource.com/platform/frameworks/libs/net/+/a9f72028e7e51f3808108e08611dc785beafccb3/common/device/com/android/net/module/util/BpfDump.java

Do not equate an unrecognized row with no deny rule. Do not enumerate installed packages as a substitute for a complete map (core, other-user and stale foreign UIDs can be absent from that list).

Changes: recognize explicitly delimited key/value, bracketed and hexadecimal numeric UID rows, with exact two-field numeric value records and horizontal Unicode spacing. This is compatibility coverage, not an observed ASUS format. Alternate rows require both authorized deny-chain getters on Android 15+ after full framing/uniqueness validation; explicit bitmaps must agree with both results. Unknown syntax still fails closed, now with one fixed prefix-shape code instead of any raw row, UID, package, or interface identifier. Existing automatic protection and helper lifetime policy are unchanged.

Obtain an actual redacted capture before attributing the failure to a particular OEM syntax. The Windows read-only collector can acquire the owner-map row structure without mutating the device. No physical device reproduction is claimed.
