# Owner-map row compatibility after Hail 1.13.12

Reported operation: ENABLE / SHIZUKU / FAILED / manual intent off / no ownership or recovery records reported / automatic protection present or pending / SNAPSHOT_MAP_FORMAT and SNAPSHOT_MAP_ROW.

The report localizes the refusal to owner-map row structure (not necessarily flags). The exact ASUS row is unavailable. AOSP's standard Java dump emits a decimal UID and a space-separated match description; native code can omit zero-match descriptions. Alternate forms below are compatibility hypotheses, not observations from the user's phone.

- Accept anchored decimal UID rows, colon/pipe-separated rows and explicitly labeled UID rows. Permit a single explicit column header before actual rows; a header alone does not prove an empty map. Unknown lines are never skipped.
- With a complete, successful, well-framed map on Android 15+, verify both chain 9 and chain 12 for every alternate, bare-UID or numeric row via the existing authorized read-only getter. Reject malformed/overflowing UIDs and bitmaps, duplicate UIDs, transport errors, repeated headers and missing or mismatched terminators before any getter calls.
- Cross-check explicit decimal/hexadecimal rule bitmaps against documented AOSP bits 11 and 13 and both getters; reject contradictory explicit NO_MATCH or named deny evidence. Never reinterpret a failed read as ALLOW. No pre-35 fallback.
- Existing Shizuku compatibility capture uses the new host parser on a typed format refusal even when an old helper is retained for automatic protection. No helper protocol change, restart, journal deletion, or firewall mutation is introduced.
- Export fixed row-shape categories only: SNAPSHOT_ROW_UID_SYNTAX, SNAPSHOT_ROW_EMPTY_PAYLOAD, SNAPSHOT_ROW_HEADER, SNAPSHOT_ROW_BITMAP and SNAPSHOT_ROW_READBACK_REQUIRED. Never export raw UIDs or lines.
- Add unit tests and exercise synthetic row layouts with actual Shizuku getters in the existing device scenario. Physical ASUS reproduction remains unverified.

References: https://android.googlesource.com/platform/packages/modules/Connectivity/+/d43a4fdbfdc175a070b3688f7dbbfc52a33a7a88/service/src/com/android/server/BpfNetMaps.java and https://android.googlesource.com/platform/packages/modules/Connectivity/+/6f99275476ad24afcc679aae83958c906f92ced9/bpf/progs/netd.h.
