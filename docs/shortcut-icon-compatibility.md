# Shortcut icons and launcher compatibility

## Observed Android 16 failure

During verification with official Nova 8.0.18, Android's shortcut service threw a null-record exception from `ShortcutService.removeNonKeyFields` while Nova was accepting a shortcut. Nova terminated, and Hail preserved the confirmed progress and paused. The two attempts of [verification run 79](https://github.com/tailscale-signin/Hail/actions/runs/46185391327) stopped after 73 and 163 confirmed shortcuts; the second crossed positions 114, 115 and 116 normally.

The matching Android 16 source creates a temporary dynamic record during pin acceptance, marks it pinned, removes the temporary dynamic state, and obtains that record again for notification. The failing notification receives a null result from that internal lookup. The candidate tested in run 79 did not supply the null list or remove those batch shortcuts.

The source also contains an asynchronous bitmap saver that changes flags on the same shortcut object without the shortcut-service lock. This is a plausible lost-update cause, not proof of the precise interleaving in either captured run. Adding delays or repeating a rejected approval would not establish that the operation is safe: Android can have consumed the request before reporting its exception.

## Hail's icon delivery

On Android 11 / API 30 and newer, Hail renders the same bounded icon as before, writes a complete PNG into its private `files/shortcut-icons` directory, and publishes a content URI. Android's URI branch records the URI and returns before the asynchronous bitmap saver. Android 10 and older retain the existing bitmap representation.

Files use the SHA-256 of their rendered content as their name, so identical images share one immutable file. Writes are atomic and verified before a URI is returned. Each image is at most 256 pixels per edge and 512 KiB; the directory has a 256 MiB budget. Existing files are not evicted to admit a new image, because a launcher may still reference them. A rendering or storage failure on API 30+ uses Hail's packaged resource icon, avoiding a bitmap fallback through the same framework path.

The provider is not exported. Its XML exposes only the icon directory, and it accepts only canonical PNG paths. It rejects writes, deletion and other mutations. Android grants launchers read access to individual stored shortcut icons; Hail does not grant access to its preferences, databases or other files. Reading an icon does not depend on Hail's application singleton, icon-pack initialization or a live UI.

This changes icon transport, not shortcut identity. App, tag and action IDs, arguments and the private launch activity stay intact. The foreground repair marker is advanced so existing icons can migrate on upgrade. A storage fallback or a target APK still missing during restoration leaves repair retryable.

## Publishing an icon the launcher can display

The first URI candidate in [verification run 81](https://github.com/tailscale-signin/Hail/actions/runs/46190601706) completed all 284 pins on both Nova and Launcher3, and its repeat runs made no additional requests. Its 40-test Android 16 suite also verified the stored PNG pixels and launcher read grants. However, the native Home screenshots showed blank placeholder icons. This candidate was therefore ineligible for release.

The framework distinguishes an existing shortcut record from a new, pending approval object. For a new object, the preview helper accepts bitmap and resource icons but returns no drawable for a raw URI icon. Launcher3 queues that same pending object before acceptance and may defer creating its workspace row until Home resumes. A later, immediate icon update can arrive before that row exists, so an arbitrary delay or a successful pin callback does not establish that the installed image is correct.

For a new URI shortcut, Hail first publishes its final ID as one temporary dynamic record, then requests the pin. Android's existing-record branch preserves the URI-icon flag in the launcher's copy. Both the approval preview and the queued Home item can then read the stored icon by package and ID. Removing the temporary dynamic membership after acceptance retains the pinned record and its icon.

The staging transaction is serialized with Hail's other dynamic-shortcut writers. If the activity's shortcut slots are full, Hail prepares a restorable snapshot of one known Hail app or action shortcut, including its rendered icon, before temporarily freeing its slot. It preserves the other shortcuts and restores the displaced item's identity and metadata during cleanup. If no slot can be reserved safely, the request fails before discarding an unknown or immutable shortcut.

A private atomic journal survives process interruption and is excluded from backup. Cleanup verifies the native pin or a dismissed request, removes only temporary membership, and restores the displaced shortcut before clearing the journal. Callback tokens prevent a late approval from cleaning a newer transaction. A launcher reading an icon may start Hail's process, so provider/application startup alone never cancels a live pin request. Foreground recovery also distinguishes an active batch from a dismissed or interrupted request.

Changes to recent shortcuts or their action menu made during approval enter a separate durable queue. They replay in the original order after the reserved slot is restored, so cleanup does not silently discard a settings change. Incomplete restoration or replay remains recoverable on a later foreground visit.

The release checks require actual Home-screen image colors on both launchers, as well as native IDs, exact stored pixels, read-only URI grants, completion counts and duplicate prevention. Metadata-only success cannot pass these gates.

The Android 10 compatibility check verifies distinctive expected pixels in the real Launcher3 workspace icon. Android 10's shell does not request `ACCESS_SHORTCUTS`, so adopting shell permissions cannot authorize a test running as Hail to inspect stored icons through `LauncherApps`. Android 11's shell requests that permission; its check additionally decodes the stored URI icon, compares the exact published pixels, and verifies the real launcher's read-only grant. Both versions still require a successful native pin, the private launch destination and arguments, and an interactive Home item.

## Restoration and compatibility scope

Android's shortcut backup strips icon metadata, including bitmap, resource and URI icons. Hail's application files remain excluded from automatic backup. Its existing foreground repair reconstructs icon files and updates the surviving native records after restoration. Hail cannot reconstruct a record or desktop position already discarded by Android or Nova without the necessary original backup.

The public `ShortcutInfo.Builder.setIcon` documentation still describes URI icons as unsupported. The API 30 and API 36 platform implementations and the exact AndroidX Core 1.19.1 dependency support the URI path described here. Hail limits the change to API 30+ and requires real pin-and-icon checks at the Android 10/11 boundary plus the complete Android 16 Nova and Launcher3 batches. It does not claim to repair the Android framework itself or guarantee every OEM launcher implementation.

## Primary implementation references

- [Android 10 launcher shortcut inspection permissions](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-10.0.0_r1/services/core/java/com/android/server/pm/LauncherAppsService.java)
- [Android 10 shell permissions](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-10.0.0_r1/packages/Shell/AndroidManifest.xml)
- [Android 11 shell permissions](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-11.0.0_r1/packages/Shell/AndroidManifest.xml)
- [Android 11 shortcut service: URI icon handling](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-11.0.0_r1/services/core/java/com/android/server/pm/ShortcutService.java)
- [Android 16 shortcut service: URI handling, grants and the failed notification](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/services/core/java/com/android/server/pm/ShortcutService.java)
- [Android 16 pin acceptance](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/services/core/java/com/android/server/pm/ShortcutRequestPinProcessor.java)
- [Android 16 bitmap saver](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/services/core/java/com/android/server/pm/ShortcutBitmapSaver.java)
- [Android 16 launcher icon loading](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/core/java/android/content/pm/LauncherApps.java)
- [Android 16 shortcut backup serialization](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/services/core/java/com/android/server/pm/ShortcutPackage.java)
- [Launcher3 approval and queued shortcut object](https://android.googlesource.com/platform/packages/apps/Launcher3/+/master/src/com/android/launcher3/dragndrop/AddItemActivity.java)
- [Launcher3 deferred install queue](https://android.googlesource.com/platform/packages/apps/Launcher3/+/53cadeca3b/src/com/android/launcher3/model/ItemInstallQueue.java)
- [Launcher3 updates to existing workspace items](https://android.googlesource.com/platform/packages/apps/Launcher3/+/refs/heads/main/src/com/android/launcher3/model/ShortcutsChangedTask.java)
- [Exact AndroidX Core 1.19.1 sources](https://dl.google.com/dl/android/maven2/androidx/core/core/1.19.1/core-1.19.1-sources.jar)
- [FileProvider configuration and scoped grants](https://developer.android.com/reference/androidx/core/content/FileProvider)
- [Public ShortcutInfo.Builder icon reference](https://developer.android.com/reference/android/content/pm/ShortcutInfo.Builder#setIcon(android.graphics.drawable.Icon))

Reviewed for Hail 1.13.9 on 2026-11-28.
