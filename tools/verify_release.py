#!/usr/bin/env python3
"""Automated release verification gate for BioKey.

Checks:
  1. --check-strings: Base values/strings.xml (and any locale files if present) has valid XML,
     no unescaped ASCII apostrophes, and valid printf format specifiers.
  2. --check-manifest: Source AndroidManifest.xml never requests forbidden permissions
     (INTERNET, BIND_NOTIFICATION_LISTENER_SERVICE, SCHEDULE_EXACT_ALARM).
  3. --apk <path>: Inspects a built release APK (permissions via aapt2 if available, signature via
     apksigner if available, and optional R8 mapping file via --mapping).
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RES_DIR = ROOT / "app" / "src" / "main" / "res"
BASE_STRINGS = RES_DIR / "values" / "strings.xml"
MANIFEST = ROOT / "app" / "src" / "main" / "AndroidManifest.xml"
LOCALES_CONFIG = RES_DIR / "xml" / "locales_config.xml"

FORBIDDEN_PERMISSIONS = (
    "android.permission.INTERNET",
    "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
    "android.permission.SCHEDULE_EXACT_ALARM",
    "android.permission.USE_EXACT_ALARM",
)

FORMAT_SPEC_RE = re.compile(r"%(?:(\d+)\$)?([-#+ 0,(<]*)(\d+)?(\.\d+)?([a-zA-Z%])")
UNESCAPED_APOS_RE = re.compile(r"(?<!\\)'")


def extract_placeholders(text: str) -> list[str]:
    specs = []
    for m in FORMAT_SPEC_RE.finditer(text or ""):
        if m.group(5) == "%":
            continue
        specs.append(m.group(0))
    return sorted(specs)


def parse_strings(path: Path) -> tuple[dict[str, str], dict[str, dict[str, str]], dict[str, list[str]], list[str]]:
    errors: list[str] = []
    try:
        tree = ET.parse(path)
    except ET.ParseError as exc:
        return {}, {}, {}, [f"{path}: XML parse error: {exc}"]
    root = tree.getroot()
    strings: dict[str, str] = {}
    plurals: dict[str, dict[str, str]] = {}
    arrays: dict[str, list[str]] = {}

    for elem in root:
        tag = elem.tag
        name = elem.attrib.get("name", "")
        translatable = elem.attrib.get("translatable", "true").lower() != "false"
        if not translatable:
            continue
        if tag == "string":
            text = "".join(elem.itertext())
            strings[name] = text
            if UNESCAPED_APOS_RE.search(text):
                errors.append(f"{path}: <string name=\"{name}\"> has unescaped ASCII apostrophe")
        elif tag == "plurals":
            items: dict[str, str] = {}
            for item in elem.findall("item"):
                qty = item.attrib.get("quantity", "")
                text = "".join(item.itertext())
                items[qty] = text
                if UNESCAPED_APOS_RE.search(text):
                    errors.append(f"{path}: <plurals name=\"{name}\" quantity=\"{qty}\"> has unescaped ASCII apostrophe")
            plurals[name] = items
        elif tag == "string-array":
            items_list: list[str] = []
            for item in elem.findall("item"):
                text = "".join(item.itertext())
                items_list.append(text)
                if UNESCAPED_APOS_RE.search(text):
                    errors.append(f"{path}: <string-array name=\"{name}\"> item has unescaped ASCII apostrophe")
            arrays[name] = items_list
    return strings, plurals, arrays, errors


def check_i18n() -> list[str]:
    errors: list[str] = []
    if not BASE_STRINGS.exists():
        return [f"Missing base strings file: {BASE_STRINGS}"]
    base_s, base_p, base_a, base_errs = parse_strings(BASE_STRINGS)
    errors.extend(base_errs)

    expected_locales: list[str] = []
    if LOCALES_CONFIG.exists():
        try:
            loc_root = ET.parse(LOCALES_CONFIG).getroot()
            for loc in loc_root.findall("locale"):
                for k, v in loc.attrib.items():
                    if k.endswith("name") and v != "en":
                        expected_locales.append(v)
        except ET.ParseError as exc:
            errors.append(f"{LOCALES_CONFIG}: XML parse error: {exc}")

    locale_dirs = sorted(p for p in RES_DIR.glob("values-*") if (p / "strings.xml").exists())
    found_locales = {p.name.removeprefix("values-") for p in locale_dirs}
    for loc in expected_locales:
        if loc not in found_locales:
            errors.append(f"Declared locale '{loc}' in locales_config.xml has no res/values-{loc}/strings.xml")

    for loc_dir in locale_dirs:
        path = loc_dir / "strings.xml"
        loc_s, loc_p, loc_a, loc_errs = parse_strings(path)
        errors.extend(loc_errs)

        missing_s = sorted(set(base_s) - set(loc_s))
        extra_s = sorted(set(loc_s) - set(base_s))
        if missing_s:
            errors.append(f"{path}: missing {len(missing_s)} <string> keys (first 5: {missing_s[:5]})")
        if extra_s:
            errors.append(f"{path}: extra {len(extra_s)} <string> keys (first 5: {extra_s[:5]})")
        for key in sorted(set(base_s) & set(loc_s)):
            b_ph = extract_placeholders(base_s[key])
            l_ph = extract_placeholders(loc_s[key])
            if b_ph != l_ph:
                errors.append(f"{path}: <string name=\"{key}\"> placeholder mismatch: base={b_ph} vs locale={l_ph}")

        missing_p = sorted(set(base_p) - set(loc_p))
        extra_p = sorted(set(loc_p) - set(base_p))
        if missing_p:
            errors.append(f"{path}: missing {len(missing_p)} <plurals> keys: {missing_p}")
        if extra_p:
            errors.append(f"{path}: extra {len(extra_p)} <plurals> keys: {extra_p}")
        for key in sorted(set(base_p) & set(loc_p)):
            if "other" not in loc_p[key]:
                errors.append(f"{path}: <plurals name=\"{key}\"> missing 'other' quantity")
            b_ph = extract_placeholders(base_p[key].get("other", ""))
            for qty, text in loc_p[key].items():
                l_ph = extract_placeholders(text)
                # Some languages (e.g. Arabic one/two/zero) may omit numeric %1$d when grammar expresses count in words;
                # require every placeholder in the locale to be valid in base and 'other' to match exactly.
                if qty == "other" and l_ph != b_ph:
                    errors.append(f"{path}: <plurals name=\"{key}\" quantity=\"other\"> placeholder mismatch: base={b_ph} vs locale={l_ph}")
                elif not set(l_ph).issubset(set(b_ph)):
                    errors.append(f"{path}: <plurals name=\"{key}\" quantity=\"{qty}\"> unknown placeholder: base={b_ph} vs locale={l_ph}")

        missing_a = sorted(set(base_a) - set(loc_a))
        extra_a = sorted(set(loc_a) - set(base_a))
        if missing_a:
            errors.append(f"{path}: missing <string-array> keys: {missing_a}")
        if extra_a:
            errors.append(f"{path}: extra <string-array> keys: {extra_a}")
        for key in sorted(set(base_a) & set(loc_a)):
            if len(base_a[key]) != len(loc_a[key]):
                errors.append(f"{path}: <string-array name=\"{key}\"> length mismatch: base={len(base_a[key])} vs locale={len(loc_a[key])}")

    if not errors:
        extra = f" across {len(locale_dirs)} extra locales" if locale_dirs else ""
        print(f"strings OK: {len(base_s)} strings, {len(base_p)} plurals, {len(base_a)} arrays verified{extra}")
    return errors


def check_manifest() -> list[str]:
    errors: list[str] = []
    if not MANIFEST.exists():
        return [f"Missing manifest: {MANIFEST}"]
    content = MANIFEST.read_text(encoding="utf-8")
    for perm in FORBIDDEN_PERMISSIONS:
        if perm in content:
            errors.append(f"{MANIFEST}: forbidden permission present: {perm}")
    if not errors:
        print("manifest OK: zero forbidden permissions")
    return errors


def find_sdk_tool(name: str) -> str | None:
    found = shutil.which(name)
    if found:
        return found
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        local_props = ROOT / "local.properties"
        if local_props.exists():
            for line in local_props.read_text(encoding="utf-8", errors="ignore").splitlines():
                if line.startswith("sdk.dir="):
                    sdk = line.split("=", 1)[1].replace("\\\\", "\\").replace("\\:", ":")
                    break
    if sdk:
        bt_dir = Path(sdk) / "build-tools"
        if bt_dir.exists():
            versions = sorted(bt_dir.iterdir(), reverse=True)
            for v in versions:
                for suffix in ("", ".exe", ".bat"):
                    cand = v / f"{name}{suffix}"
                    if cand.exists():
                        return str(cand)
    return None


def check_apk(apk_path: Path, mapping_path: Path | None) -> list[str]:
    errors: list[str] = []
    if not apk_path.exists():
        return [f"APK not found: {apk_path}"]
    if apk_path.stat().st_size == 0:
        return [f"APK is empty: {apk_path}"]

    aapt2 = find_sdk_tool("aapt2")
    if aapt2:
        proc = subprocess.run([aapt2, "dump", "permissions", str(apk_path)], capture_output=True, text=True)
        if proc.returncode != 0:
            errors.append(f"aapt2 dump permissions failed: {proc.stderr.strip()}")
        else:
            for perm in FORBIDDEN_PERMISSIONS:
                if perm in proc.stdout:
                    errors.append(f"APK requests forbidden permission: {perm}")
            print(f"APK permissions OK ({apk_path.name})")
    else:
        print("aapt2 not found; skipped APK permission dump")

    apksigner = find_sdk_tool("apksigner")
    if apksigner:
        proc = subprocess.run([apksigner, "verify", "--print-certs", str(apk_path)], capture_output=True, text=True)
        if proc.returncode != 0:
            errors.append(f"apksigner verify failed: {proc.stderr.strip()}")
        else:
            sha_lines = [ln.strip() for ln in proc.stdout.splitlines() if "SHA-256" in ln]
            print(f"APK signature OK: {sha_lines[0] if sha_lines else 'verified'}")
    else:
        print("apksigner not found; skipped signature check")

    if mapping_path is not None:
        if not mapping_path.exists() or mapping_path.stat().st_size == 0:
            errors.append(f"Missing or empty R8 mapping file: {mapping_path}")
        else:
            print(f"R8 mapping OK ({mapping_path.stat().st_size} bytes)")
    return errors


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify BioKey release invariants (strings, manifest, APK).")
    parser.add_argument("--check-strings", "--check-i18n", dest="check_strings", action="store_true", help="Validate strings.xml escaping and formatting")
    parser.add_argument("--check-manifest", action="store_true", help="Verify zero forbidden permissions in AndroidManifest.xml")
    parser.add_argument("--apk", type=Path, help="Verify a built APK (permissions & signature)")
    parser.add_argument("--mapping", type=Path, help="Verify R8 mapping.txt exists alongside --apk")
    args = parser.parse_args()

    if not (args.check_strings or args.check_manifest or args.apk):
        args.check_strings = True
        args.check_manifest = True

    all_errors: list[str] = []
    if args.check_strings:
        all_errors.extend(check_i18n())
    if args.check_manifest:
        all_errors.extend(check_manifest())
    if args.apk:
        all_errors.extend(check_apk(args.apk, args.mapping))

    if all_errors:
        for err in all_errors:
            print(f"FAIL: {err}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
