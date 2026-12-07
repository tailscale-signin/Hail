# Tracker identification data

Hail's firewall source is GPLv3. Bundled SDK identification data has separate
licenses. No installed app list, package metadata or scan result leaves the device.

## Exodus Privacy

`src/main/assets/trackers.json` is a trimmed Exodus Privacy tracker database:
https://reports.exodus-privacy.eu.org/api/trackers

The database is licensed under the Open Database License (ODbL) 1.0:
https://opendatacommons.org/licenses/odbl/1-0/

Individual database contents are under the Database Contents License (DbCL) 1.0:
https://opendatacommons.org/licenses/dbcl/1-0/

Attribution: Tracker definitions are derived from the Exodus Privacy database,
licensed under ODbL 1.0. https://exodus-privacy.eu.org/

The trimmed asset retains tracker IDs, names, categories, websites and literal
code signatures; descriptions and documentation are omitted. Rebuild with
`python firewall/tools/refresh_trackers.py --dry-run` then review and run without
`--dry-run`. A saved API response can be supplied with `--input FILE` for an offline,
reproducible update. Metadata changes, including categories, are included in the diff.

## Blocker catalog supplement

`src/main/assets/tracker_components.json` contains a reviewed selection of SDK
identities and exact component names derived from Blocker catalog contributors:
https://github.com/lihenggui/blocker-catalog

Pinned catalog source commit: `958042cb5b5a8c53cd84cce6e98baf3aad308e76`.
Pinned published seed: `lihenggui/blocker` commit
`4b1854353f53ee4ce8b072cd3b51fbf3d5bb5581`.

The catalog's local material is Apache License 2.0. The full upstream license is
bundled in `src/main/assets/hail_firewall_licenses/BLOCKER-CATALOG-APACHE-2.0.txt`.
Linked Exodus material retains the ODbL/DbCL terms above. Contributor attribution,
source commits and source-file SHA-256 digests are preserved in the derived asset
and `BLOCKER-CATALOG-NOTICE.txt`.

Hail changed the data by selecting 15 reviewed push/messaging identities and 171
component names; retaining literal names; converting selected SDK signatures to
package boundaries; and explicitly linking four existing Exodus identities so
they are counted once. Eleven additional functional push identities are not
classified as trackers merely because they provide push messaging. Hail does not
import Blocker's blocking recommendations, descriptions, icons or executable code.

Reproduce with `python firewall/tools/refresh_tracker_components.py --check`.
To run offline, pass `--input-dir DIR` containing the pinned `rules.json` and
`components.jsonl`; the updater verifies their SHA-256 digests before use. Updating
the source pin, selected definitions or classifications requires a reviewed diff.

## Offline runtime and interpretation

The two assets feed one shared scanner. Hail never calls the Exodus or Blocker
API at runtime and does not download definitions on devices. Scans identify
packaged classes and declared manifest components. They do not establish actual
network traffic, execution, maliciousness, or whether a library is used. Category
counts overlap; the same SDK can be analytics, advertising and tracking.

Hail is not affiliated with or endorsed by Exodus Privacy or Blocker.
