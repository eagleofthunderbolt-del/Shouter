#!/usr/bin/env python3
"""Validate HEI's quote-based memory preflight against exact source snapshots."""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
from datetime import datetime
from pathlib import Path

REQUIRED_SOURCES = ("decisions", "state", "failed")
VALID_ROLES = {"IMPLEMENTER", "REVIEWER"}


class GateError(Exception):
    pass


def validate_manifest(manifest_path: Path, repo_root: Path) -> list[str]:
    try:
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise GateError(f"Cannot read valid JSON manifest: {exc}") from exc

    role = manifest.get("role")
    if role not in VALID_ROLES:
        raise GateError("role must be IMPLEMENTER or REVIEWER")
    if not isinstance(manifest.get("task_id"), str) or not manifest["task_id"].strip():
        raise GateError("task_id is required")
    retrieved_at = manifest.get("retrieved_at")
    if not isinstance(retrieved_at, str):
        raise GateError("retrieved_at must be an ISO-8601 timestamp")
    try:
        parsed_time = datetime.fromisoformat(retrieved_at.replace("Z", "+00:00"))
    except ValueError as exc:
        raise GateError("retrieved_at must be a valid ISO-8601 timestamp") from exc
    if parsed_time.tzinfo is None or parsed_time.utcoffset() is None:
        raise GateError("retrieved_at must include an explicit UTC offset")

    sources = manifest.get("sources")
    if not isinstance(sources, dict):
        raise GateError("sources object is required")

    verified = []
    for name in REQUIRED_SOURCES:
        record = sources.get(name)
        if not isinstance(record, dict):
            raise GateError(f"missing source record: {name}")
        rel = record.get("path")
        expected_hash = record.get("sha256")
        quote = record.get("quote")
        if not all(isinstance(v, str) and v.strip() for v in (rel, expected_hash, quote)):
            raise GateError(f"{name}: path, sha256, and quote are required")
        path = Path(rel)
        if path.is_absolute() or ".." in path.parts:
            raise GateError(f"{name}: source path must stay inside repository")
        source_path = (repo_root / path).resolve()
        root = repo_root.resolve()
        if root not in source_path.parents and source_path != root:
            raise GateError(f"{name}: source path escapes repository")
        try:
            content = source_path.read_text(encoding="utf-8")
        except OSError as exc:
            raise GateError(f"{name}: source unavailable: {rel}: {exc}") from exc
        actual_hash = hashlib.sha256(content.encode("utf-8")).hexdigest()
        if not re.fullmatch(r"[0-9a-f]{64}", expected_hash):
            raise GateError(f"{name}: sha256 must be 64 lowercase hex characters")
        if actual_hash != expected_hash:
            raise GateError(f"{name}: source snapshot hash mismatch; memory is stale")
        if quote not in content:
            raise GateError(f"{name}: quote does not exactly match source snapshot")
        verified.append(f"{name}:{rel}:{actual_hash}")
    return verified


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", nargs="?", default="memory-header.json")
    parser.add_argument("--root", default=".")
    args = parser.parse_args()
    try:
        verified = validate_manifest(Path(args.manifest), Path(args.root))
    except GateError as exc:
        print(f"MEMORY_GATE: BLOCKED: {exc}", file=sys.stderr)
        return 2
    print("MEMORY_GATE: VALID")
    for item in verified:
        print(f"VERIFIED: {item}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
