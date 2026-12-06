# ShizuWall integration provenance

Hail's Firewall feature incorporates the application source and resources from
[ShizuWall by Ahmet Can Arslan and its contributors](https://github.com/ahmetcanarslan/shizuwall).

| Item | Pinned source |
| --- | --- |
| Upstream repository | `https://github.com/ahmetcanarslan/shizuwall` |
| Imported revision | `f58ce539cfe7c05a2ef8e6dff1cab4c41fb8a97d` |
| Revision date | 2026-11-28 |
| Latest upstream stable release at import | v4.7.2, published 2026-11-21 |
| Hail integration date | 2026-11-28 (America/Toronto) |
| Hail base release | v1.13.9 |
| Code license | GNU GPL version 3, preserved in [LICENSE.md](LICENSE.md) |
| Tracker data | ODbL 1.0 / DbCL 1.0; see [TRACKER_DATA_LICENSE.md](TRACKER_DATA_LICENSE.md) |
| Bundled Ndot font | SIL OFL 1.1; exact embedded copyright/license in [FONT_LICENSE.txt](FONT_LICENSE.txt) |

The imported revision is seven commits after v4.7.2. It includes upstream's
monochrome option, dark-only AMOLED behavior, Hybrid screen-lock and foreground
fixes, and pausing Wireless debugging status polling in the background.

## Modifications made for Hail

Modified on 2026-11-28: the upstream application is an Android library hosted in
Hail's Firewall tab. Hail retains its application ID, signing identity, existing
app-freezing functions and Android 6.0 minimum install level. Firewall entry
points require Android 11 or later. Hail has no VPN backend or tunnel service;
privileged UID rule backends require Android 13 or later and supported, observable
network-policy APIs. Firewall activities, services, receivers,
resources and preferences have their own namespace; standalone launcher branding
and the upstream APK updater are adapted to the host application.

The Shizuku, root and LADB backends, modes, app list and details, tracker scan, profiles,
widgets, Quick Settings tiles, floating control, setup flows and settings are
retained. Foreground exceptions use confirmed foreground observations and
bounded privileged-helper leases. UID changes are verified and journaled so
disabling Firewall can restore the previously observed rules.

External automation is now explicitly enabled by the user and authenticated with
a private per-install key. Internal command receivers are not exported. Reset
and JSON backup/import are restricted to Firewall's stores and exclude live rule
state and credentials. The complete feature inventory and operating limits are
documented in [the integration inventory](../docs/firewall-feature-parity.md).

## Distribution and attribution

Keep the upstream copyright notices and this modification notice with the
source. Distribute the GPLv3 license and provide the complete corresponding
source for the distributed Hail version, including this module, AIDL files,
daemon source, build scripts and any further patches. A link to a different,
unmodified upstream revision is not the corresponding source for Hail's APK.
The project source is maintained at https://github.com/tailscale-signin/Hail.

The tracker database is derived from Exodus Privacy. Hail does not claim
ownership of the definitions or endorsement by Exodus Privacy. The original
trimmed database is preserved; its separate ODbL/DbCL terms and attribution
remain in the source and in the application's Firewall license viewer. The
offline transformation/update script is in
[tools/refresh_trackers.py](tools/refresh_trackers.py); only its bundled asset
path was adapted for the library. The app itself does not call the Exodus API.

The unchanged `ndot.ttf` font is stored losslessly as `src/main/font-source/ndot.ttf.gz`.
`ExpandBundledFontTask` restores its exact 11,727,056 bytes during the build and
checks SHA-256 `b7d1d16fed94c9704432772df79b54492e15f77e65c3173322af8c088e5125e9`.
The font contains the following attribution:

> Copyright Nothing Japanese Font Project 2024  
> Ndot by Nothing  
> Ndot Cyrillic by endless_empathy  
> MisakiGothic by Num Kadoma  
> Misekibitmap by ItMarki  
> QuanPixel by DWNfonts

Its license was extracted verbatim from the font's embedded name metadata.
Keep that notice and the SIL Open Font License with redistributed copies; font
derivatives remain subject to the OFL's naming and redistribution conditions.

The source license, tracker notice, font notice and upstream provenance are
also packaged as offline assets in `src/main/assets/hail_firewall_licenses/`
and accessible from **Firewall → Settings → Firewall licenses**. The module's
ordinary dependency licenses continue to apply to AndroidX, Material,
coroutines, Shizuku and other dependencies.
