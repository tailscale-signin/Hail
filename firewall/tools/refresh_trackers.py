import argparse
import hashlib
import json
import os
import sys
import urllib.request

API = "https://reports.exodus-privacy.eu.org/api/trackers"
# Hail integration, 2026-11-28: locate the asset relative to this library.
ASSET = os.path.normpath(os.path.join(os.path.dirname(__file__), "..", "src", "main", "assets", "trackers.json"))


def split_signature(raw):
    return sorted({s.strip().strip(".") for s in (raw or "").split("|") if len(s.strip().strip(".")) > 3})


def fetch():
    with urllib.request.urlopen(API, timeout=60) as response:
        if response.status != 200:
            sys.exit("HTTP %s from %s" % (response.status, API))
        return json.load(response)["trackers"]


def trim(raw_trackers):
    out = []
    for entry in raw_trackers.values():
        signatures = split_signature(entry.get("code_signature"))
        if not signatures:
            continue
        out.append({
            "id": entry["id"],
            "name": entry["name"],
            "categories": entry.get("categories") or [],
            "website": entry.get("website") or "",
            "signatures": signatures,
        })
    out.sort(key=lambda t: t["id"])
    return out


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--dry-run", action="store_true", help="report changes without writing")
    parser.add_argument("--input", help="saved Exodus API response for a reproducible offline update")
    args = parser.parse_args()

    if not os.path.isfile(ASSET):
        sys.exit("run me from the repo root (missing %s)" % ASSET)

    with open(ASSET, encoding="utf-8") as f:
        old = {t["id"]: t for t in json.load(f)["trackers"]}

    if args.input:
        with open(args.input, encoding="utf-8") as source:
            raw = json.load(source)["trackers"]
    else:
        raw = fetch()
    new_list = trim(raw)
    if not new_list:
        sys.exit("Refusing to replace the bundled catalog with an empty response")
    new = {t["id"]: t for t in new_list}

    added = [new[i]["name"] for i in sorted(set(new) - set(old))]
    removed = [old[i]["name"] for i in sorted(set(old) - set(new))]
    changed = [new[i]["name"] for i in sorted(set(old) & set(new))
               if old[i] != new[i]]

    print("upstream: %d definitions (was %d)" % (len(new), len(old)))
    for label, names in (("added", added), ("removed", removed), ("metadata or signatures changed", changed)):
        print("  %s: %s" % (label, ", ".join(names) if names else "none"))

    if args.dry_run:
        print("dry run, nothing written")
        return
    if not (added or removed or changed):
        print("no changes")
        return

    payload = {
        "version": 1,
        "source": API,
        "source_sha256": hashlib.sha256(json.dumps(raw, sort_keys=True, ensure_ascii=False,
                                                  separators=(",", ":")).encode()).hexdigest(),
        "license": "ODbL-1.0",
        "license_url": "https://opendatacommons.org/licenses/odbl/1-0/",
        "attribution": "Tracker definitions derived from the Exodus Privacy database, "
                       "licensed under ODbL v1.0. https://exodus-privacy.eu.org/",
        "trackers": new_list,
    }
    with open(ASSET, "w", encoding="utf-8") as f:
        json.dump(payload, f, ensure_ascii=False, separators=(",", ":"))
    print("wrote %s" % ASSET)


if __name__ == "__main__":
    main()
