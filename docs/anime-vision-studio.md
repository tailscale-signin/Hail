# AniMe Vision Studio

Available only from the existing ASUS ROG tab on ASUS manufacturer builds. The 27×25 logical preview is artwork, not the actual LED layout. ASUS's importer determines physical pixel mapping, brightness, timing and supported colors.

## Working creator
- Nine deterministic, seamless procedural effects; adjustable 10/20/25/50 FPS source GIF, 1–4 cycles and grayscale brightness.
- 266×247 GIF89a, one- to four-second infinite loop, 16 grayscale values. Built-in bounded literal LZW writer; output under conservative 10 MB budget.
- User-selected Storage Access Framework document; no storage permissions. Import manually through native AniMe Vision. No automatic transfer claim.
- Preview runs while resumed and expanded, pauses during export, throttles under moderate thermal/power saver if adaptive, always pauses at severe thermal state.
- No background renderer or hardware writes.

## Shizuku hardware discovery
Ten fixed, read-only probes enumerate candidate Binder services, HALs, LED/ASUS nodes and system packages. Existing bounded Shizuku client provides timeouts, output limits and connection fencing. The report can be copied locally. Missing output is not proof of absent hardware.

## Qualification boundary
The physical AniMe Vision protocol is not verified for AI2501. No persistent privileged playback service is launched until a real driver is qualified. Candidate names do not establish permission or a usable interface. Do not guess binder transaction numbers, disable SELinux, modify firmware, or write undocumented sysfs nodes. Future direct-driver work needs firmware-specific mapping, frame delivery/brightness protocol, exclusive ownership, rate limits, thermal policy, disconnect recovery and restoration of the original native display state. GIF import remains the fallback.

## Device acceptance
1. Confirm only ASUS phones expose the tab and that the six destinations render correctly in portrait and landscape.
2. Preview each effect, background the app, expand/collapse the section, enable power saver and verify preview stops/throttles.
3. Export every FPS preset, verify native import on AI2501, record actual playback speed, mapping and import size constraints.
4. Authorize shell Shizuku, scan, review output; revoke authorization or restart Shizuku during scan and verify stale results are rejected.
5. Verify native display behavior remains unchanged by the scan and preview.

## Custom artwork and project editing

Tap the logical grid to paint 16 brightness levels, erase, mirror horizontally, undo up to 32 edits, invert or clear. Import a static image using Android's document picker (8 MB encoded input limit, bounded decode). Animated inputs contribute only a single decoded frame; full animation transcoding is not implemented. The import scales to the logical grid and converts to grayscale with transparent pixels treated as black. Select procedural, overlay or custom pulse mode. Save/load one local project, including duration, source FPS, artwork and effect settings. No storage permissions or network transfer.

The discovery report additionally includes SELinux mode and directory permission metadata. These are observations only: file mode bits do not demonstrate SELinux authorization, and the scanner does not change policy or test writes.

## Hardware evidence and renderer measurement

The read-only inventory now includes vendor device node names and vendor manifest filenames. Native-state comparison captures only bounded numeric rear-display-related settings before, during and after a manual native change. Filtering occurs inside the privileged shell; unrelated settings are not returned to the app. Identity changes invalidate comparison. No correlation enables writes.

The local benchmark measures frame generation throughput, p95 generation time and consecutive duplicate frame percentage, with cancellation and severe thermal protection. It does not benchmark physical LEDs or privileged transport.

## Driver-neutral playback simulation

The local playback transport contract opens a bounded session, schedules monotonic frame slots, drops stale slots, deduplicates adjacent frames, verifies sequence acknowledgements and terminates on delivery failure instead of retrying an uncertain frame. Cleanup is attempted even after cancellation; a separate status records whether cleanup was confirmed. The UI offers a five-second loopback test with counts of acknowledged, duplicate and skipped frames. It stops on backgrounding, cancellation or severe thermal state. Loopback is entirely local; it does not use Shizuku or control physical LEDs. No real transport is registered. A future native driver must supply its own bounded calls, verified ownership/restoration and identity fencing before admission.
