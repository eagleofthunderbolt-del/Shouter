"""Fail-closed validator for immutable HEI memory snapshots."""
from __future__ import annotations

import hashlib
import json
import os
import re
import stat
from datetime import datetime, timezone
from pathlib import Path, PurePosixPath

REQUIRED_FILES = {"decisions.md", "state.md", "failed.md"}
VALID, INVALID, UNAVAILABLE, STALE, INDETERMINATE = (
    "VALID", "INVALID", "UNAVAILABLE", "STALE", "INDETERMINATE"
)


class GateResult:
    def __init__(self, status: str, reasons: list[str], snapshot_id: str | None = None,
                 commit_sha: str | None = None, tree_sha: str | None = None):
        self.status, self.reasons = status, reasons
        self.snapshot_id, self.commit_sha, self.tree_sha = snapshot_id, commit_sha, tree_sha

    def as_dict(self):
        return {"status": self.status, "reasons": self.reasons,
                "snapshot_id": self.snapshot_id, "commit_sha": self.commit_sha,
                "tree_sha": self.tree_sha, "action_allowed": self.status == VALID}


def _parse_time(value: str) -> datetime:
    parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    if parsed.tzinfo is None:
        raise ValueError("timestamp must include timezone offset")
    return parsed.astimezone(timezone.utc)


def _safe_relative_path(value: object) -> PurePosixPath | None:
    if not isinstance(value, str) or not value or "\\" in value:
        return None
    path = PurePosixPath(value)
    if path.is_absolute() or any(part in {"", ".", ".."} for part in path.parts):
        return None
    if path.as_posix() != value:
        return None
    return path


def _git_object_sha(kind: bytes, payload: bytes) -> bytes:
    header = kind + b" " + str(len(payload)).encode("ascii") + b"\0"
    return hashlib.sha1(header + payload).digest()


def _git_tree_sha(entries: list[dict]) -> str:
    """Reconstruct a Git tree SHA from a complete flat file manifest."""
    root: dict = {}
    for entry in entries:
        path = _safe_relative_path(entry["path"])
        if path is None:
            raise ValueError("unsafe path")
        node = root
        for part in path.parts[:-1]:
            node = node.setdefault(part, {})
            if not isinstance(node, dict):
                raise ValueError("file/directory path collision")
        name = path.parts[-1]
        if name in node:
            raise ValueError("duplicate path or file/directory path collision")
        node[name] = (entry["mode"], bytes.fromhex(entry["git_blob_sha"]))

    def tree_digest(node: dict) -> bytes:
        rows = []
        for name, value in node.items():
            name_bytes = name.encode("utf-8")
            if isinstance(value, dict):
                mode, object_sha = b"40000", tree_digest(value)
                sort_name = name_bytes + b"/"
            else:
                mode_text, object_sha = value
                mode = mode_text.encode("ascii")
                sort_name = name_bytes
            rows.append((sort_name, mode + b" " + name_bytes + b"\0" + object_sha))
        payload = b"".join(row for _, row in sorted(rows, key=lambda item: item[0]))
        return _git_object_sha(b"tree", payload)

    return tree_digest(root).hex()


def _snapshot_inventory(root: Path) -> tuple[set[str], list[str]]:
    found: set[str] = set()
    errors: list[str] = []
    for current, dirs, files in os.walk(root, topdown=True, followlinks=False):
        current_path = Path(current)
        kept_dirs = []
        for name in dirs:
            path = current_path / name
            if path.is_symlink():
                errors.append(f"symbolic link is not allowed: {path.relative_to(root).as_posix()}")
            else:
                kept_dirs.append(name)
        dirs[:] = kept_dirs
        for name in files:
            path = current_path / name
            rel = path.relative_to(root).as_posix()
            if rel == "manifest.json":
                if path.is_symlink():
                    errors.append("manifest.json must not be a symbolic link")
                continue
            if path.is_symlink() or not path.is_file():
                errors.append(f"non-regular file is not allowed: {rel}")
                continue
            found.add(rel)
    return found, errors


def validate_snapshot(snapshot_dir: str | Path, *, expected_commit: str,
                      expected_tree_sha: str, max_age_seconds: int,
                      now: datetime | None = None) -> GateResult:
    supplied_root = Path(snapshot_dir).expanduser()
    if supplied_root.is_symlink():
        return GateResult(INVALID, ["snapshot root must not be a symbolic link"])
    root = supplied_root.resolve()
    manifest_path = root / "manifest.json"
    if not root.is_dir() or not manifest_path.is_file() or manifest_path.is_symlink():
        return GateResult(UNAVAILABLE, ["snapshot or regular manifest unavailable"])
    if max_age_seconds <= 0:
        return GateResult(INVALID, ["max_age_seconds must be positive"])
    try:
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, UnicodeError):
        return GateResult(UNAVAILABLE, ["manifest could not be read"])
    except json.JSONDecodeError:
        return GateResult(INVALID, ["manifest is malformed"])
    if not isinstance(manifest, dict):
        return GateResult(INVALID, ["manifest root must be an object"])

    reasons: list[str] = []
    commit = manifest.get("commit_sha")
    tree = manifest.get("tree_sha")
    if (not isinstance(expected_commit, str) or not re.fullmatch(r"[0-9a-f]{40}", expected_commit)
            or not isinstance(commit, str) or not re.fullmatch(r"[0-9a-f]{40}", commit)
            or commit != expected_commit):
        reasons.append("commit SHA does not match the independently supplied authoritative commit")
    if (not isinstance(expected_tree_sha, str) or not re.fullmatch(r"[0-9a-f]{40}", expected_tree_sha)
            or not isinstance(tree, str) or not re.fullmatch(r"[0-9a-f]{40}", tree)
            or tree != expected_tree_sha):
        reasons.append("tree SHA does not match the independently supplied authoritative tree")
    if manifest.get("manifest_version") != "2.0":
        reasons.append("unsupported memory manifest version")

    files = manifest.get("files")
    if not isinstance(files, list):
        reasons.append("files must be an array")
        files = []
    listed: set[str] = set()
    normalized_entries: list[dict] = []
    for entry in files:
        if not isinstance(entry, dict):
            reasons.append("invalid file manifest entry")
            continue
        rel = entry.get("path")
        safe_path = _safe_relative_path(rel)
        if safe_path is None:
            reasons.append("unsafe or invalid manifest path")
            continue
        if rel in listed:
            reasons.append(f"duplicate manifest path: {rel}")
            continue
        listed.add(rel)
        target = root.joinpath(*safe_path.parts)
        cursor = root
        has_symlink = False
        for part in safe_path.parts:
            cursor = cursor / part
            if cursor.is_symlink():
                has_symlink = True
                break
        if has_symlink:
            reasons.append(f"symbolic link is not allowed: {rel}")
            continue
        try:
            resolved = target.resolve(strict=True)
            resolved.relative_to(root)
        except (OSError, ValueError):
            reasons.append(f"unsafe or missing source: {rel}")
            continue
        if not resolved.is_file():
            reasons.append(f"required source is not a regular file: {rel}")
            continue
        data = resolved.read_bytes()
        digest = hashlib.sha256(data).hexdigest()
        if digest != entry.get("sha256"):
            reasons.append(f"SHA-256 mismatch: {rel}")
        if entry.get("size") != len(data):
            reasons.append(f"size mismatch: {rel}")
        blob_sha = _git_object_sha(b"blob", data).hex()
        if blob_sha != entry.get("git_blob_sha"):
            reasons.append(f"Git blob SHA mismatch: {rel}")
        mode = entry.get("mode")
        if mode not in {"100644", "100755"}:
            reasons.append(f"unsupported Git file mode: {rel}")
            continue
        normalized_entries.append({"path": rel, "mode": mode, "git_blob_sha": blob_sha})

    missing = REQUIRED_FILES - listed
    if missing:
        reasons.append("required files absent from manifest: " + ", ".join(sorted(missing)))
    actual_files, inventory_errors = _snapshot_inventory(root)
    reasons.extend(inventory_errors)
    unlisted = actual_files - listed
    absent = listed - actual_files
    if unlisted:
        reasons.append("unlisted snapshot files: " + ", ".join(sorted(unlisted)))
    if absent:
        reasons.append("manifest entries absent from snapshot: " + ", ".join(sorted(absent)))
    if len(normalized_entries) == len(files) and not any(
        reason.startswith(("unsafe", "duplicate", "invalid file")) for reason in reasons
    ):
        try:
            calculated_tree = _git_tree_sha(normalized_entries)
            if calculated_tree != tree:
                reasons.append("reconstructed Git tree SHA does not match manifest tree SHA")
        except (KeyError, TypeError, ValueError, UnicodeError):
            reasons.append("Git tree could not be reconstructed from the file manifest")

    try:
        generated = _parse_time(manifest["generated_at"])
        current = (now or datetime.now(timezone.utc)).astimezone(timezone.utc)
        age = (current - generated).total_seconds()
        if age < -300:
            reasons.append("manifest generation time is implausibly in the future")
        elif age > max_age_seconds:
            return GateResult(STALE, ["snapshot exceeds configured freshness window"],
                              manifest.get("snapshot_id"), commit, tree)
    except (KeyError, TypeError, ValueError):
        reasons.append("generated_at is missing or invalid")

    if reasons:
        return GateResult(INVALID, reasons, manifest.get("snapshot_id"), commit, tree)
    return GateResult(VALID, [], manifest.get("snapshot_id"), commit, tree)


def create_manifest(snapshot_dir: str | Path, *, commit_sha: str,
                    paths: list[str], snapshot_id: str) -> dict:
    supplied_root = Path(snapshot_dir).expanduser()
    if supplied_root.is_symlink():
        raise ValueError("snapshot root must not be a symbolic link")
    root = supplied_root.resolve()
    if not root.is_dir():
        raise ValueError("snapshot root must be a directory")
    manifest_path = root / "manifest.json"
    if manifest_path.exists() or manifest_path.is_symlink():
        raise FileExistsError("snapshot manifest already exists and must not be overwritten")
    if not isinstance(commit_sha, str) or not commit_sha:
        raise ValueError("commit_sha must be a non-empty trusted identifier")
    entries = []
    seen = set()
    for rel in sorted(paths):
        safe_path = _safe_relative_path(rel)
        if safe_path is None or rel in seen:
            raise ValueError(f"invalid or duplicate snapshot file: {rel}")
        seen.add(rel)
        path = root.joinpath(*safe_path.parts)
        cursor = root
        for part in safe_path.parts:
            cursor = cursor / part
            if cursor.is_symlink():
                raise ValueError(f"symbolic links are not allowed: {rel}")
        if not path.is_file():
            raise ValueError(f"invalid snapshot file: {rel}")
        data = path.read_bytes()
        mode = "100755" if path.stat().st_mode & stat.S_IXUSR else "100644"
        entries.append({"path": rel, "sha256": hashlib.sha256(data).hexdigest(),
                        "git_blob_sha": _git_object_sha(b"blob", data).hex(),
                        "size": len(data), "mode": mode})
    if not REQUIRED_FILES.issubset(seen):
        raise ValueError("snapshot must include decisions.md, state.md and failed.md")
    actual_files, inventory_errors = _snapshot_inventory(root)
    if inventory_errors or actual_files != seen:
        raise ValueError("manifest paths must exactly match all regular snapshot files")
    tree_sha = _git_tree_sha(entries)
    manifest = {"manifest_version": "2.0", "snapshot_id": snapshot_id,
                "commit_sha": commit_sha, "tree_sha": tree_sha,
                "generated_at": datetime.now(timezone.utc).isoformat(), "files": entries}
    (root / "manifest.json").write_text(
        json.dumps(manifest, indent=2, sort_keys=True) + "\n", encoding="utf-8"
    )
    return manifest
