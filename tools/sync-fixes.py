#!/usr/bin/env python3
"""Validate, sync, and bundle Amphora maintained per-game fixes (fixes/*.json).

Usage:
  python3 tools/sync-fixes.py --check
  python3 tools/sync-fixes.py --sync
  python3 tools/sync-fixes.py --bundle out/v1.json [--updated-at 2026-12-10T06:00:00Z]
"""

from __future__ import annotations

import argparse
import datetime
import hashlib
import json
import re
import sys
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parent.parent
FIXES_DIR = REPO_ROOT / "fixes"
RECIPE_PATH = REPO_ROOT / "sdk/src/main/assets/amphora/recipe.json"
SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
ALLOWED_FIX_KEYS = {"match", "values", "reason", "source"}
ALLOWED_MATCH_KEYS = {"exeSha256", "exeName", "steamAppId"}


def validate_fix(path: Path, raw: Any) -> dict[str, Any]:
    if not isinstance(raw, dict):
        raise ValueError(f"{path}: root must be a JSON object")
    unknown = set(raw.keys()) - ALLOWED_FIX_KEYS
    if unknown:
        raise ValueError(f"{path}: unknown top-level keys: {sorted(unknown)}")

    match = raw.get("match")
    if not isinstance(match, dict):
        raise ValueError(f"{path}: 'match' must be a JSON object")
    unknown_match = set(match.keys()) - ALLOWED_MATCH_KEYS
    if unknown_match:
        raise ValueError(f"{path}: unknown match keys: {sorted(unknown_match)}")

    exe_sha = match.get("exeSha256")
    exe_name = match.get("exeName")
    app_id = match.get("steamAppId")
    if exe_sha is None and exe_name is None and app_id is None:
        raise ValueError(f"{path}: match must specify at least one of exeSha256, exeName, steamAppId")
    if exe_sha is not None:
        if not isinstance(exe_sha, str) or not SHA256_RE.match(exe_sha.lower()):
            raise ValueError(f"{path}: match.exeSha256 must be a 64-char hex SHA-256")
    if exe_name is not None:
        if not isinstance(exe_name, str) or not exe_name.strip():
            raise ValueError(f"{path}: match.exeName must be a non-empty string")
    if app_id is not None:
        if isinstance(app_id, bool) or not isinstance(app_id, int) or app_id <= 0:
            raise ValueError(f"{path}: match.steamAppId must be a positive integer")

    values = raw.get("values")
    if not isinstance(values, dict) or not values:
        raise ValueError(f"{path}: 'values' must be a non-empty object")
    for k, v in values.items():
        if not isinstance(k, str) or not k.strip():
            raise ValueError(f"{path}: setting id must be a non-empty string")
        if not isinstance(v, str):
            raise ValueError(f"{path}: setting value for '{k}' must be a string")

    reason = raw.get("reason")
    if not isinstance(reason, str) or not reason.strip():
        raise ValueError(f"{path}: 'reason' must be a non-empty string")

    source = raw.get("source")
    if not isinstance(source, str) or not source.strip():
        raise ValueError(f"{path}: 'source' must be a non-empty string (cite device/test verification)")

    normalized_match: dict[str, Any] = {}
    if exe_name is not None:
        normalized_match["exeName"] = exe_name
    if exe_sha is not None:
        normalized_match["exeSha256"] = exe_sha.lower()
    if app_id is not None:
        normalized_match["steamAppId"] = app_id

    return {
        "match": normalized_match,
        "values": dict(values),
        "reason": reason.strip(),
        "source": source.strip(),
    }


def load_fixes(fixes_dir: Path) -> list[dict[str, Any]]:
    if not fixes_dir.is_dir():
        raise ValueError(f"fixes directory not found: {fixes_dir}")
    paths = sorted(p for p in fixes_dir.glob("*.json") if p.is_file())
    fixes: list[dict[str, Any]] = []
    seen_matches: dict[str, Path] = {}
    for path in paths:
        raw = json.loads(path.read_text(encoding="utf-8"))
        fix = validate_fix(path, raw)
        key = json.dumps(fix["match"], sort_keys=True)
        if key in seen_matches:
            raise ValueError(f"{path}: duplicate match target also defined in {seen_matches[key]}")
        seen_matches[key] = path
        fixes.append(fix)
    return fixes


def main() -> int:
    parser = argparse.ArgumentParser(description="Validate, sync, and bundle Amphora per-game fixes.")
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--check", action="store_true", help="Verify fixes/*.json and recipe.json are valid and in sync.")
    group.add_argument("--sync", action="store_true", help="Write fixes/*.json into sdk/src/main/assets/amphora/recipe.json.")
    group.add_argument("--bundle", type=Path, help="Emit a canonical v1.json OTA bundle ready for Ed25519 signing.")
    parser.add_argument("--updated-at", default=None, help="ISO-8601 UTC timestamp for --bundle (default: current UTC time).")
    args = parser.parse_args()

    fixes = load_fixes(FIXES_DIR)

    if args.check:
        recipe = json.loads(RECIPE_PATH.read_text(encoding="utf-8"))
        recipe_fixes = recipe.get("fixes", [])
        if recipe_fixes != fixes:
            print(
                "ERROR: sdk/src/main/assets/amphora/recipe.json fixes differ from fixes/*.json.\n"
                "Run: python3 tools/sync-fixes.py --sync",
                file=sys.stderr,
            )
            return 1
        print(f"OK: {len(fixes)} per-game fix(es) validated and in sync with recipe.json")
        return 0

    if args.sync:
        recipe = json.loads(RECIPE_PATH.read_text(encoding="utf-8"))
        recipe["fixes"] = fixes
        RECIPE_PATH.write_text(json.dumps(recipe, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        print(f"Synced {len(fixes)} per-game fix(es) into {RECIPE_PATH}")
        return 0

    updated_at = args.updated_at or datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    bundle = {
        "format": 1,
        "updatedAt": updated_at,
        "fixes": fixes,
    }
    payload = (json.dumps(bundle, indent=2, ensure_ascii=False) + "\n").encode("utf-8")
    args.bundle.parent.mkdir(parents=True, exist_ok=True)
    args.bundle.write_bytes(payload)
    digest = hashlib.sha256(payload).hexdigest()
    print(f"Wrote {args.bundle} ({len(payload)} bytes, sha256={digest}, fixes={len(fixes)}, updatedAt={updated_at})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
