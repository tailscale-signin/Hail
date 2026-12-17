# Offline app privacy labels

Hail identifies known packaged tracker and SDK code without root, Shizuku, a VPN, a DNS tunnel, network monitoring or uploading an app inventory. Apps and Firewall use the same scanner, catalog, cache and detail panel. Existing freeze-risk guidance and firewall controls remain independent.

## Lists and details

Both lists show a compact themed privacy label below each app name. It reports the distinct known SDK total and matching categories: Tracking, Analytics, Advertising, Profiling, Location, Crash reporting and Push. Categories come from catalog evidence. One library can belong to several categories, so category counts must not be added together. Push-only support libraries are not automatically classified as trackers.

Tap a label for the detected SDK names, catalog purposes, definition source and matched class/component evidence. The panel includes the scan time, APK version, catalog revision, update changes, a per-app exception for automatic rules and links to existing freeze/firewall controls where those controls are available.

The read-only inspector lists declared activities, services, receivers and providers, exported/enabled status, component protection permissions, declared boot receivers, requested permissions and known grant states. It supports search and component-type filters. A declared background service or boot receiver does not prove that the component is running. An exported component may require a permission. Cross-user grant states that Android does not expose are shown as unavailable.

In either list, filter by category, known trackers, any known SDK, complete scans with no known trackers, incomplete/unscanned apps, or SDK changes after an update. Sort by distinct tracker count. Select the filtered apps for the existing bulk firewall or freeze workflow. Selection preserves existing app safety checks, rule modes, profile identities and unrelated selected apps.

Privacy-label settings control label visibility, visible categories and automatic scanning. Hiding labels does not silently turn off a separately enabled automatic rule. Manual scan actions work when automatic scanning is disabled.

Privacy-label settings also supports a user-selected, publisher-signed catalog import. The current installed Hail APK signer keys are the trust anchors; there is no automatic download endpoint or certificate import. Verification, revision/size/schema bounds, atomic recovery and publisher tooling are documented in [signed-tracker-catalogs.md](signed-tracker-catalogs.md). Catalog changes clear stale labels and never masquerade as SDK additions caused by an APK update.

## Scan meaning and limits

| Result | Meaning |
| --- | --- |
| Not scanned | No current result is available. |
| Known SDK/category labels | One or more catalog signatures matched packaged class definitions or manifest components. |
| Partial scan | Some relevant APK, DEX or manifest data could not be read or exceeded a bounded limit. Positive matches remain useful; additional libraries may be present. |
| Scan unavailable | The requested installation could not be inspected. |
| No known trackers | A complete scan found no matching tracker definitions. This is not a security rating or a guarantee of no tracking. |

Static matches establish packaged code presence. They do not establish SDK initialization, permission use, data collection, network activity, advertising display or malicious behavior. Unknown, obfuscated, native or dynamically downloaded libraries can evade the catalog. A missing profile installation never falls back to the owner user's result.

## Shared engine and update history

The bundled Exodus definitions and selected, attributed Blocker component definitions feed one compiled literal-signature index. Explicit shared IDs merge overlapping definitions, and matched IDs are counted once. The Blocker supplement also supplies support SDK categories such as Push without inventing tracker classifications.

The scanner examines defined DEX classes and manifest component names in base and split APKs. DEX readers validate table offsets and lengths; APK/entry counts, per-entry bytes and total bytes have fixed limits. Malformed, unsupported, inaccessible or oversized relevant data cannot become a clean result. The scanner never loads the inspected application's code.

One process-wide queue serializes scans and prioritizes visible app requests. Lists observe the same result flow and update privacy labels without rebinding icons or altering controls. Automatic work starts after the host's first usable frame and uses deferrable local WorkManager jobs for install/update events and inventory refreshes. Freeze/thaw and component-switch events do not trigger DEX rescans; opening details refreshes component and grant state while reusing unchanged APK matches. There is no permanent scanner service or idle polling loop.

Cache identities include the Android user, package, installed version/installation identity, every base/split APK inventory and the SHA-256 catalog stamp. Unchanged APKs reuse their result. Package replacement invalidates the active result while retaining the last complete scan. Added/removed SDK comparisons are shown only across complete scans using the same catalog revision, so a changed signature database is not misreported as an app change. A real uninstall discards that installation's history.

Catalog updates ship with Hail releases. All scan results, history and exclusions stay on the device. SDK website links are opened only when requested from the detail panel.

## Optional automatic firewall selection

Automatic selection is off by default. When enabled, choose which catalog categories qualify. Existing installations form the baseline; subsequently installed or updated matching apps can be added to an already enabled block-list firewall. Automatic scanning must also be enabled.

The rule checks complete scan evidence and current consent, exclusions, policy mode, verified installation UID and APK identity immediately before merging a selection. Event checkpoints use installation identity independently of catalog revisions, and older workers cannot overwrite a newer installation's checkpoint. If a profile's installation time is unavailable, its first complete scan establishes a baseline and a later verified APK change can qualify. The rule skips Hail, Shizuku, system apps/system UIDs, unknown identities, shared UIDs, Whitelist, Focus Tracker and pending profile changes. It never enables the global firewall. An explicit Off accepted while scanning or queuing wins. An app skipped while Off is not later selected simply because the firewall is turned on again.

Automatic additions use the existing firewall operation queue and retain its requested/pending/verified status. They inherit the user's existing rule mode and scope. Exceptions prevent future automatic selection; they do not remove a manually configured firewall rule. Firewall enforcement still requires Hail's existing supported Android version and backend. The offline labels and read-only inspection do not require that backend.

## Verification

JVM tests cover signature/category merging, malformed and truncated DEX/manifest data, cache/history behavior, filtering, explicit Off and exceptions, policy-mode restrictions, UID exclusions and concurrent selection merging. The Android device gate additionally installs inert SDK-shaped fixture APKs, verifies DEX and manifest detection, checks permission grant state without mutation, updates the fixture from Analytics to Advertising, verifies added/removed history and rejects an inaccessible profile. Apps and Firewall row tests check that privacy payloads preserve freeze-risk labels, selection, theme colors and expanded firewall controls.

The existing permission-boundary, freeze, firewall, migration, widget and launcher gates remain required for release.
