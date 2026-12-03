#!/usr/bin/env python3
"""
Automated Android TV Manifest & Policy Compatibility Gate.
Enforces V1.2 Android TV requirements:
1. LEANBACK_LAUNCHER and HOME+DEFAULT intent-filters present.
2. android.hardware.touchscreen required="false" and android.software.leanback required="false".
3. Landscape screenOrientation & tv_banner configured.
4. <queries><intent> declares ACTION_MAIN without <category> children.
5. Offline & safety compliance: NO INTERNET, NO QUERY_ALL_PACKAGES, NO USE_EXACT_ALARM, NO WRITE_SETTINGS.
"""

from __future__ import annotations

import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def check_manifest(manifest_path: Path) -> None:
    if not manifest_path.exists():
        raise SystemExit(f"[FAIL] Manifest not found: {manifest_path}")

    tree = ET.parse(manifest_path)
    root = tree.getroot()
    errors: list[str] = []

    # 1. Check uses-feature for TV compatibility
    features = {
        el.attrib.get(f"{ANDROID_NS}name"): el.attrib.get(f"{ANDROID_NS}required")
        for el in root.findall("uses-feature")
    }
    if features.get("android.hardware.touchscreen") != "false":
        errors.append('Missing <uses-feature android:name="android.hardware.touchscreen" android:required="false" />')
    if features.get("android.software.leanback") != "false":
        errors.append('Missing <uses-feature android:name="android.software.leanback" android:required="false" />')

    # 2. Check forbidden permissions (offline-first & platform safety)
    permissions = {
        el.attrib.get(f"{ANDROID_NS}name")
        for el in root.findall("uses-permission")
    }
    forbidden = {
        "android.permission.INTERNET": "V1.2 must remain 100% offline (no INTERNET permission)",
        "android.permission.QUERY_ALL_PACKAGES": "Use minimal <queries> instead of QUERY_ALL_PACKAGES",
        "android.permission.USE_EXACT_ALARM": "Do not bypass SCHEDULE_EXACT_ALARM special access via USE_EXACT_ALARM",
        "android.permission.WRITE_SETTINGS": "V1.2 disables brightness=0 / SCREEN_OFF_TIMEOUT mutation by default",
    }
    for perm, reason in forbidden.items():
        if perm in permissions:
            errors.append(f"Forbidden permission {perm}: {reason}")

    required_perms = [
        "android.permission.SCHEDULE_EXACT_ALARM",
        "android.permission.RECEIVE_BOOT_COMPLETED",
    ]
    for perm in required_perms:
        if perm not in permissions:
            errors.append(f"Missing required permission: {perm}")

    # 3. Check <queries><intent> rules (Android 11+ Package Visibility)
    queries = root.find("queries")
    if queries is None:
        errors.append("Missing <queries> declaration for Android 11+ Leanback app discovery")
    else:
        found_main_intent = False
        for intent in queries.findall("intent"):
            actions = [a.attrib.get(f"{ANDROID_NS}name") for a in intent.findall("action")]
            if "android.intent.action.MAIN" in actions:
                found_main_intent = True
                if intent.findall("category"):
                    errors.append("<queries><intent> must NOT declare <category> children; filter Leanback category at runtime")
        if not found_main_intent:
            errors.append("<queries> must declare an <intent> with android.intent.action.MAIN")

    # 4. Check Application banner & MainActivity intent-filters
    app = root.find("application")
    if app is None:
        errors.append("Missing <application> element")
    else:
        if not app.attrib.get(f"{ANDROID_NS}banner"):
            errors.append("Missing android:banner on <application> (required by Android TV Leanback Launcher)")

        has_leanback = False
        has_home = False
        has_landscape_tv_activity = False

        for act in app.findall("activity"):
            orientation = act.attrib.get(f"{ANDROID_NS}screenOrientation")
            for flt in act.findall("intent-filter"):
                actions = {a.attrib.get(f"{ANDROID_NS}name") for a in flt.findall("action")}
                cats = {c.attrib.get(f"{ANDROID_NS}name") for c in flt.findall("category")}
                if "android.intent.action.MAIN" in actions and "android.intent.category.LEANBACK_LAUNCHER" in cats:
                    has_leanback = True
                    if orientation in ("landscape", "sensorLandscape", "userLandscape"):
                        has_landscape_tv_activity = True
                if (
                    "android.intent.action.MAIN" in actions
                    and "android.intent.category.HOME" in cats
                    and "android.intent.category.DEFAULT" in cats
                ):
                    has_home = True

        if not has_leanback:
            errors.append("No Activity declares MAIN + LEANBACK_LAUNCHER intent-filter")
        if not has_landscape_tv_activity:
            errors.append("Leanback TV Activity must enforce landscape orientation")
        if not has_home:
            errors.append("No Activity declares MAIN + HOME + DEFAULT intent-filter")

    if errors:
        for e in errors:
            print(f"[FAIL] {e}", file=sys.stderr)
        raise SystemExit(1)

    print("[PASS] Android TV Manifest & Policy compatibility check passed.")


if __name__ == "__main__":
    default_path = Path(__file__).resolve().parent.parent / "app" / "src" / "main" / "AndroidManifest.xml"
    target = Path(sys.argv[1]) if len(sys.argv) > 1 else default_path
    check_manifest(target)
