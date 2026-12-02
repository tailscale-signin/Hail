# Owner-map section boundaries (build 52)

The build-51 report adds SNAPSHOT_UID_SHAPE_MAP_HEADER. This identifies a map-header-shaped line inside the previous owner-map parse window, not an invalid numeric UID and not missing Shizuku authorization. The exact ASUS header remains unavailable.

AOSP BpfDump prints a named map heading and indents its entries with a space. AOSP BpfNetMaps documents separate owner, permission, ingress-discard, local-network and other maps:
- https://android.googlesource.com/platform/frameworks/libs/net/+/a9f72028e7e51f3808108e08611dc785beafccb3/common/device/com/android/net/module/util/BpfDump.java
- https://android.googlesource.com/platform/packages/modules/Connectivity/+/d43a4fdbfdc175a070b3688f7dbbfc52a33a7a88/service/src/com/android/server/BpfNetMaps.java
- https://android.googlesource.com/platform/system/netd/+/769f37ca8375312f4a4488d58d7144af1bb0822e/server/TrafficController.cpp

Keep the canonical same-prefix permission boundary. Accept documented non-owner sibling headings at the owner heading's indentation after at least one strictly nested UID row. An unfamiliar peer is provisional: it requires another recognized sibling at the same level, and cannot look like another owner/firewall/rule/deny map. Reject nested or mixed-prefix boundaries, duplicate owner maps, missing corroboration and dump errors. Alternative framing never substitutes a package inventory or drops unresolved UID rows. Exact rule readback and independent chain/ownership validation remain unchanged. New fixed categories distinguish missing framing from unsupported peer identity; no raw identifiers are exported.

These tests exercise explicit structural fixtures, including actual authorized Shizuku getters on emulator. They do not establish the exact physical ASUS format.
