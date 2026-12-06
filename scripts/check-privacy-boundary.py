#!/usr/bin/env python3
"""Regression guard for Hail's permission and no-VPN boundaries.

Checks production manifests, known mutation APIs/commands and the removed raw
terminal route. Pass --manifest for each built merged manifest to cover libraries.
This intentionally preserves typed freeze/firewall operations and Hail's existing
self-only freeze permission grant. It is a review guard, not a shell sandbox.
"""

from __future__ import annotations

import argparse
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET


ANDROID = "{http://schemas.android.com/apk/res/android}"
TOOLS = "{http://schemas.android.com/tools}"
DENIED_PERMISSIONS = frozenset({
    "android.permission.GRANT_RUNTIME_PERMISSIONS",
    "android.permission.REVOKE_RUNTIME_PERMISSIONS",
    "android.permission.ADJUST_RUNTIME_PERMISSIONS_POLICY",
    "android.permission.MANAGE_APP_OPS_MODES",
    "android.permission.MANAGE_APP_OPS_RESTRICTIONS",
    "android.permission.WRITE_SECURE_SETTINGS",
    "android.permission.MANAGE_ROLE_HOLDERS",
    "android.permission.MANAGE_DEVICE_POLICY_RUNTIME_PERMISSIONS",
})

# Preserve strings: mutation method names passed through reflection count too.
TOKENS = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*[\s\S]*?\*/')
SELF_GRANT = re.compile(
    r'fun\s+grantSelfFreezePermission\s*\(\s*\)\s*=\s*execSU\s*\(\s*'
    r'"pm grant \$userArg \$\{app\.packageName\} android\.permission\.CHANGE_COMPONENT_ENABLED_STATE"'
    r'\s*\)\.first\s*==\s*0'
)
FORBIDDEN_SOURCE = (
    ("VPN connection API", re.compile(r'\bandroid\s*\.\s*net\s*\.\s*(?:VpnService|VpnManager|Ikev2VpnProfile)\b|'
        r'\b(?:prepareVpn|establishVpn|startVpnProfile|startProvisionedVpnProfileSession)\s*\(')),
    ("permission setter", re.compile(
        r'\b(?:grantRuntimePermission|revokeRuntimePermission|setPermissionGrantState|'
        r'setPermissionPolicy|grantPermission|revokePermission|setAppRestricted|'
        r'setNotificationListenerAccessGranted|setNotificationAssistantAccessGranted)\b')),
    ("app-op mutation", re.compile(
        r'\bsetUidMode\b|["\']setMode["\']|\b(?:appOps|appOpsManager)\s*\.\s*setMode\s*\(')),
    ("permission shell mutation", re.compile(
        r'\b(?:pm|cmd\s+package)\s+(?:grant|revoke|reset-permissions|set-permission-flags|clear-permission-flags)\b')),
    ("app-op shell mutation", re.compile(r'\b(?:cmd\s+)?appops\s+(?:set|reset)\b')),
    ("protected settings write", re.compile(
        r'\bSettings\s*\.\s*(?:Secure|Global)\s*\.\s*put\w*\s*\(|'
        r'\bsettings\s+(?:put|delete|reset)\s+(?:secure|global)\b')),
    ("notification access mutation", re.compile(
        r'\bcmd\s+notification\s+(?:allow_listener|disallow_listener|allow_assistant|disallow_assistant)\b')),
    ("raw terminal route", re.compile(r'\b(?:AppManager|HShell|HShizuku)\s*\.\s*execute\s*\(')),
)
PRIVILEGED_PRIVACY_DEPENDENCIES = re.compile(
    r'\b(?:HShell|HShizuku|ShizukuCommandClient|ShizukuBinderWrapper|SystemServiceHelper|'
    r'ProcessBuilder|RootShellExecutor|DaemonShellExecutor)\b|\bRuntime\s*\.\s*getRuntime\s*\('
)


def without_comments(source: str) -> str:
    def replace(match: re.Match[str]) -> str:
        value = match.group()
        if value.startswith(("//", "/*")):
            return re.sub(r"[^\n]", " ", value)
        return value
    return TOKENS.sub(replace, source)


def check_manifest(path: Path) -> list[str]:
    try:
        manifest = ET.parse(path).getroot()
    except (OSError, ET.ParseError) as error:
        return [f"{path}: could not inspect manifest: {error}"]
    failures = []
    for item in manifest:
        if item.tag.startswith("uses-permission"):
            # A source manifest can deliberately remove a dependency's permission.
            if item.get(TOOLS + "node") == "remove":
                continue
            permission = item.get(ANDROID + "name")
            if permission in DENIED_PERMISSIONS:
                failures.append(f"{path}: forbidden requested authority {permission}")
    for service in manifest.findall("application/service"):
        if service.get(TOOLS + "node") == "remove":
            continue
        if service.get(ANDROID + "permission") == "android.permission.BIND_VPN_SERVICE" or any(
            action.get(ANDROID + "name") == "android.net.VpnService"
            for action in service.findall("intent-filter/action")
        ):
            failures.append(f"{path}: VPN service declaration is not allowed")
    return failures


def check_source(path: Path, relative: Path) -> list[str]:
    source = without_comments(path.read_text(encoding="utf-8"))
    # This exact no-argument operation can authorize only Hail's freeze mechanism.
    # Any widened package, permission or API falls back into the rejection rules.
    if relative.as_posix() == "app/src/main/kotlin/com/aistra/hail/utils/HShell.kt":
        source = SELF_GRANT.sub(lambda match: "\n" * match.group().count("\n"), source)
    failures = []
    for reason, pattern in FORBIDDEN_SOURCE:
        for match in pattern.finditer(source):
            line = source.count("\n", 0, match.start()) + 1
            failures.append(f"{relative}:{line}: {reason}: {match.group()}")
    if path.name in {"AppManager.kt", "HShell.kt", "HShizuku.kt"}:
        if re.search(r'\bfun\s+execute\s*\(', source):
            failures.append(f"{relative}: raw command wrapper must not return")
    if "/privacy/" in relative.as_posix():
        if PRIVILEGED_PRIVACY_DEPENDENCIES.search(source):
            failures.append(f"{relative}: privacy code must use typed enforcement APIs, not privileged command bridges")
    if "/ui/" in relative.as_posix() and re.search(
        r'\bShizukuCommandClient\s*\.\s*execute\s*\(|\bProcessBuilder\s*\(', source
    ):
        failures.append(f"{relative}: UI must not execute arbitrary privileged commands")
    return failures


def audit(root: Path, extra_manifests: list[Path] | None = None) -> list[str]:
    failures = []
    for module in ("app", "firewall"):
        main = root / module / "src" / "main"
        failures.extend(check_manifest(main / "AndroidManifest.xml"))
        for path in sorted(main.rglob("*")):
            if path.suffix in {".kt", ".java"}:
                failures.extend(check_source(path, path.relative_to(root)))
        # Flavor/build-type manifests can introduce permissions after main merges.
        for path in sorted((root / module / "src").glob("*/AndroidManifest.xml")):
            if path.parent.name not in {"main", "test", "androidTest"}:
                failures.extend(check_manifest(path))
    for path in extra_manifests or []:
        failures.extend(check_manifest(path))
    for path in sorted((root / "app/src/main/res").glob("menu*/*.xml")):
        if "@+id/action_terminal" in path.read_text(encoding="utf-8"):
            failures.append(f"{path.relative_to(root)}: raw terminal menu must not return")
    return failures


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--manifest", type=Path, action="append", default=[],
                        help="Built merged manifest to inspect (repeatable)")
    args = parser.parse_args()
    failures = audit(args.root, args.manifest)
    if failures:
        print("Privacy permission boundary FAILED:", file=sys.stderr)
        for failure in failures:
            print(f"  {failure}", file=sys.stderr)
        return 1
    print("Privacy boundary passed: no forbidden requested authority, mutation API, VPN service/API, or raw terminal route.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
