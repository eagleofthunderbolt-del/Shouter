"""Fail-closed validator for immutable HEI memory snapshots."""
from __future__ import annotations

import hashlib
import json
from datetime import datetime, timezone
from pathlib import Path, PurePosixPath

REQUIRED_FILES = {"decisions.md", "state.md", "failed.md"}
VALID, INVALID, UNAVAILABLE, STALE, INDETERMINATE = (
    "VALID", "INVALID", "UNAVAILABLE", "STALE", "INDETERMINATE"
)

class GateResult:
    def __init__(self, status: str, reasons: list[str], snapshot_id: str | None = None,
                 commit_sha: str | None = None):
        self.status, self.reasons = status, reasons
        self.snapshot_id, self.commit_sha = snapshot_id, commit_sha
    def as_dict(self):
        return {"status":self.status,"reasons":self.reasons,
                "snapshot_id":self.snapshot_id,"commit_sha":self.commit_sha,
                "action_allowed":self.status == VALID}

def _parse_time(value: str) -> datetime:
    parsed = datetime.fromisoformat(value.replace("Z","+00:00"))
    if parsed.tzinfo is None:
        raise ValueError("timestamp must include timezone offset")
    return parsed.astimezone(timezone.utc)

def validate_snapshot(snapshot_dir: str | Path, *, expected_commit: str,
                      max_age_seconds: int, now: datetime | None = None) -> GateResult:
    root = Path(snapshot_dir).resolve()
    manifest_path = root / "manifest.json"
    if not root.exists() or not manifest_path.is_file():
        return GateResult(UNAVAILABLE,["snapshot or manifest unavailable"])
    try:
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, UnicodeError):
        return GateResult(UNAVAILABLE,["manifest could not be read"])
    except json.JSONDecodeError:
        return GateResult(INVALID,["manifest is malformed"])
    reasons: list[str] = []
    commit = manifest.get("commit_sha")
    if not isinstance(commit,str) or commit != expected_commit:
        reasons.append("commit SHA does not match the authoritative expected commit")
    tree = manifest.get("tree_sha")
    if not isinstance(tree,str) or not tree:
        reasons.append("tree SHA missing")
    files = manifest.get("files")
    if not isinstance(files,list):
        reasons.append("files must be an array")
        files = []
    listed = set()
    for entry in files:
        if not isinstance(entry,dict):
            reasons.append("invalid file manifest entry")
            continue
        rel = entry.get("path")
        if not isinstance(rel,str) or not rel or PurePosixPath(rel).is_absolute() or ".." in PurePosixPath(rel).parts:
            reasons.append("unsafe or invalid manifest path")
            continue
        listed.add(rel)
        target = (root / rel).resolve()
        if root not in target.parents:
            reasons.append(f"path escapes snapshot root: {rel}")
            continue
        if not target.is_file():
            reasons.append(f"required source missing: {rel}")
            continue
        data = target.read_bytes()
        digest = hashlib.sha256(data).hexdigest()
        if digest != entry.get("sha256"):
            reasons.append(f"hash mismatch: {rel}")
        if entry.get("size") != len(data):
            reasons.append(f"size mismatch: {rel}")
    missing = REQUIRED_FILES - listed
    if missing:
        reasons.append("required files absent from manifest: " + ", ".join(sorted(missing)))
    try:
        generated = _parse_time(manifest["generated_at"])
        current = (now or datetime.now(timezone.utc)).astimezone(timezone.utc)
        age = (current-generated).total_seconds()
        if age < -300:
            reasons.append("manifest generation time is implausibly in the future")
        elif age > max_age_seconds:
            return GateResult(STALE,["snapshot exceeds configured freshness window"],manifest.get("snapshot_id"),commit)
    except (KeyError, TypeError, ValueError):
        reasons.append("generated_at is missing or invalid")
    if reasons:
        return GateResult(INVALID,reasons,manifest.get("snapshot_id"),commit)
    return GateResult(VALID,[],manifest.get("snapshot_id"),commit)

def create_manifest(snapshot_dir: str | Path, *, commit_sha: str, tree_sha: str,
                    paths: list[str], snapshot_id: str) -> dict:
    root = Path(snapshot_dir).resolve()
    entries=[]
    for rel in sorted(paths):
        path=(root/rel).resolve()
        if root not in path.parents or not path.is_file():
            raise ValueError(f"invalid snapshot file: {rel}")
        data=path.read_bytes()
        entries.append({"path":rel,"sha256":hashlib.sha256(data).hexdigest(),"size":len(data)})
    manifest={"manifest_version":"1.0","snapshot_id":snapshot_id,
              "commit_sha":commit_sha,"tree_sha":tree_sha,
              "generated_at":datetime.now(timezone.utc).isoformat(),"files":entries}
    (root/"manifest.json").write_text(json.dumps(manifest,indent=2,sort_keys=True)+"\n",encoding="utf-8")
    return manifest
