#!/usr/bin/env python3
"""Validate partner-integration fixtures against the JSON Schemas in schemas/.

Usage (from this directory):
    python validate_fixtures.py

Requires: pip install jsonschema  (tested with jsonschema 4.26, draft 2020-12)

The manifest is the single source of truth: every fixture is expected to be
valid or invalid against the schema it names. The `errorCode` in the manifest
is the business error taxonomy code (docs/architecture/PARTNER_INTEGRATION.md
section 5) that the M1+ implementation must return for that fixture; schema
validation only checks valid/invalid here.

Also fails if a JSON file under fixtures/valid or fixtures/invalid is not
listed in the manifest, or if a listed fixture is missing.
"""

from __future__ import annotations

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
FIXTURES = ROOT / "fixtures"


def load(path: Path):
    with path.open(encoding="utf-8") as handle:
        return json.load(handle)


def main() -> int:
    try:
        from jsonschema import Draft202012Validator
        from referencing import Registry, Resource
        from referencing.jsonschema import DRAFT202012
    except ImportError as exc:  # pragma: no cover - environment guidance
        print(f"Missing dependency: {exc}. Install with: pip install jsonschema", file=sys.stderr)
        return 2

    manifest = load(FIXTURES / "manifest.json")
    schemas = {}
    registry = Registry()
    for key, relative in manifest["schemas"].items():
        schema = load(ROOT / relative)
        schemas[key] = schema
        registry = registry.with_resource(
            schema["$id"],
            Resource.from_contents(schema, default_specification=DRAFT202012),
        )

    listed = set()
    failures = []
    rows = []
    for entry in manifest["fixtures"]:
        rel = entry["file"]
        listed.add(rel)
        fixture_path = FIXTURES / rel
        if not fixture_path.is_file():
            failures.append(f"missing fixture: {rel}")
            continue
        if entry["schema"] not in schemas:
            failures.append(f"{rel}: unknown schema key {entry['schema']!r}")
            continue
        validator = Draft202012Validator(
            schemas[entry["schema"]],
            registry=registry,
            format_checker=Draft202012Validator.FORMAT_CHECKER,
        )
        errors = sorted(validator.iter_errors(load(fixture_path)), key=lambda e: list(e.path))
        is_valid = not errors
        expected_valid = bool(entry["valid"])
        ok = is_valid == expected_valid
        rows.append((rel, entry["schema"], expected_valid, is_valid, entry.get("errorCode"), ok))
        if not ok:
            detail = "; ".join(
                f"{'/'.join(str(p) for p in e.path) or '<root>'}: {e.message}" for e in errors
            ) or "accepted but expected rejection"
            failures.append(f"{rel}: expected valid={expected_valid}, got valid={is_valid} ({detail})")

    on_disk = {
        p.relative_to(FIXTURES).as_posix()
        for p in FIXTURES.rglob("*.json")
        if p.name != "manifest.json"
    }
    for unlisted in sorted(on_disk - listed):
        failures.append(f"fixture not listed in manifest.json: {unlisted}")

    width = max(len(r[0]) for r in rows) if rows else 0
    for rel, schema_key, expected, actual, code, ok in rows:
        status = "PASS" if ok else "FAIL"
        print(
            f"{status}  {rel.ljust(width)}  schema={schema_key:<20}  "
            f"expected={'valid' if expected else 'invalid'}  "
            f"actual={'valid' if actual else 'invalid'}  code={code or '-'}"
        )

    if failures:
        print("\nFAILURES:", file=sys.stderr)
        for failure in failures:
            print(f"  - {failure}", file=sys.stderr)
        return 1

    print(f"\n{len(rows)} fixtures validated, {len(on_disk)} files on disk, 0 failures.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
