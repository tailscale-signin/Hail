#!/usr/bin/env python3
"""Rebuild Hail's small, reviewed Blocker identification supplement; never runs on devices."""
import argparse
import hashlib
import json
import pathlib
import re
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[1]
SOURCE_COMMIT = "958042cb5b5a8c53cd84cce6e98baf3aad308e76"
SEED_COMMIT = "4b1854353f53ee4ce8b072cd3b51fbf3d5bb5581"
BASE = f"https://raw.githubusercontent.com/lihenggui/blocker/{SEED_COMMIT}/core/data/src/main/assets/catalog/"
CHECKSUMS = {
    "rules.json": "9d0864a0c7fc11cde76a53cd9b797f5cc3d4eb16f56d12186cd74252e12cc1de",
    "components.jsonl": "90c74890652e0c2c849ff21086d5bef152354d2fd7f540ead3634a3d6700c461",
}
# Reviewed push/messaging identities, independent of upstream blocking advice.
# Existing Exodus identities are merged, never counted a second time.
RULES = {6: None, 7: None, 9: None, 15: 343, 20: None, 28: None, 31: None,
         33: None, 34: None, 36: None, 70: 39, 212: 193, 241: 223, 499: None}
LITERAL = re.compile(r"[A-Za-z_$][A-Za-z0-9_$]*(?:\.[A-Za-z_$][A-Za-z0-9_$]*)+")


def read(name, directory):
    if directory:
        data = (directory / name).read_bytes()
    else:
        with urllib.request.urlopen(BASE + name, timeout=45) as response:
            data = response.read(12_000_001)
    if len(data) > 12_000_000 or hashlib.sha256(data).hexdigest() != CHECKSUMS[name]:
        raise ValueError(f"Pinned {name} checksum mismatch; review and pin a new catalog before updating")
    return data


def build(rules_bytes, components_bytes):
    rules = {rule["id"]: rule for rule in json.loads(rules_bytes)["rules"]}
    components = [json.loads(line) for line in components_bytes.decode().splitlines() if line.strip()]
    output = []
    for rule_id, exodus_id in RULES.items():
        rule = rules[rule_id]
        signatures = sorted({keyword.rstrip(".") for keyword in rule.get("keywords", [])
                             if LITERAL.fullmatch(keyword.rstrip("."))})
        selected = [component for component in components if component.get("sdkRuleId") == rule_id]
        if rule_id == 15:
            # Jiguang also supplies unrelated SDKs: retain only the known JPush identity.
            signatures = ["cn.jpush.android"]
            selected = [item for item in selected if item["name"].startswith("cn.jpush.android.")]
        item = {
            "id": 1_000_000 + rule_id, "name": rule["i18n"]["en"]["name"],
            "categories": ["Push"], "is_tracker": False,
            "website": rule.get("website", ""), "signatures": signatures,
            "component_signatures": sorted({component["name"] for component in selected}),
            "source_rule_id": rule_id,
            "contributors": sorted(set(rule.get("contributors", [])) |
                                   {item.get("contributor", "") for item in selected} - {""}),
        }
        if exodus_id is not None:
            item["exodus_id"] = exodus_id
        output.append(item)
    # A component-only identity is useful even without a Blocker SDK-rule association.
    firebase = [item for item in components if item["name"].startswith("com.google.firebase.messaging.")]
    output.append({
        "id": 2_000_001, "name": "Firebase Cloud Messaging", "categories": ["Push"],
        "is_tracker": False, "website": "https://firebase.google.com/docs/cloud-messaging",
        "signatures": [], "component_signatures": sorted({item["name"] for item in firebase}),
        "contributors": sorted({item.get("contributor", "") for item in firebase} - {""}),
    })
    return {
        "version": 1, "source_name": "Blocker catalog",
        "source": "https://github.com/lihenggui/blocker-catalog", "source_commit": SOURCE_COMMIT,
        "seed_commit": SEED_COMMIT, "license": "Apache-2.0; ODbL-1.0 for linked Exodus data",
        "license_file": "hail_firewall_licenses/BLOCKER-CATALOG-APACHE-2.0.txt",
        "attribution": "Derived from Blocker catalog contributors; see BLOCKER-CATALOG-NOTICE.txt.",
        "modifications": "Selected push identities and exact component names; literal signature conversion; explicit Exodus links; no blocking recommendations, descriptions, icons, or runtime downloads.",
        "source_sha256": CHECKSUMS, "trackers": output,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input-dir", type=pathlib.Path, help="offline directory with pinned rules.json and components.jsonl")
    parser.add_argument("--check", action="store_true", help="fail if the checked-in asset differs")
    parser.add_argument("--output", type=pathlib.Path, default=ROOT / "src/main/assets/tracker_components.json")
    args = parser.parse_args()
    payload = build(read("rules.json", args.input_dir), read("components.jsonl", args.input_dir))
    rendered = json.dumps(payload, ensure_ascii=False, indent=2) + "\n"
    if args.check:
        if args.output.read_text(encoding="utf-8") != rendered:
            raise SystemExit("Tracker component asset differs; run the updater and review the diff")
    else:
        args.output.write_text(rendered, encoding="utf-8")
    print(f"Verified {len(payload['trackers'])} reviewed identities and {sum(len(x['component_signatures']) for x in payload['trackers'])} component names")


if __name__ == "__main__":
    main()
