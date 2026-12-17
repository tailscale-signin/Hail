# ASUS ROG control centre

The navigation destination is inserted only for ASUS manufacturer builds. The red label is not a hardware support claim. Existing app freezing and firewall destinations remain available on all supported Android devices.

- The existing AI2501 charging qualification, range automation, charge-once, restart recovery and thermal safety policy are reused unchanged. No electrical bypass claim is made from a setting write or battery current alone.
- Other ASUS models get read-only diagnostics and native settings links. The charging backend retains its AI2501/owner-user restriction.
- Live diagnostics sample only while the tab is resumed. Battery history is bounded to 30 in-memory samples; CPU and GPU frequency are shown only when readable by the app. Signed battery current is not charger input current.
- ASUS utility shortcuts are best effort; no undocumented activities or arbitrary privileged commands are invoked.
- Direct X Mode, refresh rate automation, per-app profiles, CPU/GPU tuning, AirTrigger, AniMe Vision, RGB and cooler control need independently qualified vendor interfaces. Native settings access is not equivalent to direct automation.
- Quick Settings and legacy notification intents redirect into the tab through MainActivity, respecting biometric login; the tile is disabled on non-ASUS devices after app startup.

## Device acceptance checklist

1. ROG Phone 9 Pro and Zenfone: sixth destination displays red label in portrait and landscape; all five standard destinations remain selectable. Test large font and compact width.
2. Non-ASUS device: five standard destinations only, charging preference absent, charging tile disabled; restored/deep-linked ASUS destination cannot expose controls.
3. Rotate and navigate away while monitoring; verify samples stop outside the resumed tab and no duplicate charging service starts.
4. Verify qualification on actual AI2501 firmware with native OFF/ON/OFF and readback, then enable range, unplug, and disable; ensure restoration and external override detection.
5. Verify missing package, unreadable sysfs, Shizuku revocation, and older Android APIs remain safe and report unavailable; no unsafe hardware write occurs.
6. With biometric login active, open Quick Settings tile/charging notification and confirm authentication before tab content.

## Read-only interface discovery

From ASUS ROG, capture the original state, change one native setting manually, capture again, restore the native setting and capture a third time. The scanner reads only fixed numeric settings and fixed sysfs paths. It rejects incomplete results, duplicate values and changed connection identities. It does not enumerate unrelated settings or grant write privileges. Candidate correlations are exportable locally for review. Missing values do not mean the hardware is absent. Dynamic GPU clock telemetry is never treated as a control candidate.

Live diagnostics also display supported refresh modes, battery voltage and reported remaining charge where available. Charging policy is at the top of the ASUS screen; editable thresholds survive view recreation.
