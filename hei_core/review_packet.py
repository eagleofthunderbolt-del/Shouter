"""Build frozen review packets and verify their Stage 2 release preconditions.

This is packet preparation, not a guarantee of anonymity, access isolation,
or tamper-proof storage. Those controls must be enforced by the hosting platform.
"""
from __future__ import annotations

import hashlib
import json
import shutil
import uuid
import os
from datetime import datetime, timezone
from pathlib import Path, PurePosixPath

EXCLUDED_DIRS = {".git", ".hg", ".svn", ".idea", ".vscode", "__pycache__", ".pytest_cache",
                 ".gradle", "build", "dist", "target"}
EXCLUDED_FILES = {".DS_Store", "Thumbs.db"}


class IdentityLeakError(ValueError):
    pass


def _safe_packet_path(value: object) -> PurePosixPath | None:
    if not isinstance(value, str) or not value or "\\" in value:
        return None
    path = PurePosixPath(value)
    if path.is_absolute() or path.as_posix() != value or any(p in {"", ".", ".."} for p in path.parts):
        return None
    return path


def _artifact_inventory(artifact: Path) -> tuple[set[str], bool]:
    found: set[str] = set()
    invalid = False
    for current, dirs, files in os.walk(artifact, topdown=True, followlinks=False):
        current_path = Path(current)
        kept = []
        for name in dirs:
            child = current_path / name
            if child.is_symlink():
                invalid = True
            else:
                kept.append(name)
        dirs[:] = kept
        for name in files:
            child = current_path / name
            if child.is_symlink() or not child.is_file():
                invalid = True
            else:
                found.add(child.relative_to(artifact).as_posix())
    return found, invalid


def build_packet(source_dir: str | Path, output_dir: str | Path, *,
                 identity_markers: list[str] | None = None,
                 technical_context: dict | None = None) -> dict:
    supplied_source = Path(source_dir).expanduser()
    if supplied_source.is_symlink():
        raise ValueError("source directory must not be a symbolic link")
    source = supplied_source.resolve()
    output = Path(output_dir).expanduser().resolve()
    if not source.is_dir() or source == output or source in output.parents:
        raise ValueError("source must be a directory and output must not be inside source")
    if output.exists():
        raise FileExistsError("packet output already exists; frozen packets are never overwritten")
    output.mkdir(parents=True)
    artifact = output / "artifact"
    artifact.mkdir()
    markers = [m.encode("utf-8").lower() for m in (identity_markers or []) if m]
    files = []
    try:
        for path in sorted(source.rglob("*")):
            if any(part in EXCLUDED_DIRS for part in path.relative_to(source).parts):
                continue
            if path.name in EXCLUDED_FILES:
                continue
            if path.is_symlink():
                raise ValueError(f"symbolic links are not allowed in review packets: {path.relative_to(source)}")
            if not path.is_file():
                continue
            rel = path.relative_to(source)
            data = path.read_bytes()
            if any(marker in data.lower() for marker in markers):
                raise IdentityLeakError(f"identity marker found in {rel}")
            dest = artifact / rel
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(data)
            files.append({"path": rel.as_posix(),
                          "sha256": hashlib.sha256(data).hexdigest(),
                          "size": len(data)})
        if not files:
            raise ValueError("review packet must contain at least one artifact file")
        manifest = {
            "packet_id": str(uuid.uuid4()), "packet_version": 1,
            "artifact_digest": hashlib.sha256(json.dumps(files, sort_keys=True).encode()).hexdigest(),
            "file_manifest": files, "created_at": datetime.now(timezone.utc).isoformat(),
            "technical_context": technical_context or {},
            "limitations": ["heuristic marker scan cannot prove anonymity",
                            "access isolation must be enforced by the hosting platform",
                            "source code may reveal identity through style or distinctive patterns"]
        }
        (output / "manifest.json").write_text(
            json.dumps(manifest, indent=2, sort_keys=True) + "\n", encoding="utf-8"
        )
        return manifest
    except Exception:
        shutil.rmtree(output, ignore_errors=True)
        raise


def seal_stage1(packet_dir: str | Path, report: dict) -> Path:
    supplied_root = Path(packet_dir).expanduser()
    if supplied_root.is_symlink():
        raise ValueError("packet directory must not be a symbolic link")
    root = supplied_root.resolve()
    manifest = root / "manifest.json"
    if not root.is_dir() or manifest.is_symlink() or not manifest.is_file():
        raise FileNotFoundError("regular packet manifest missing")
    seal = root / "stage1.sealed.json"
    payload = {"sealed_at": datetime.now(timezone.utc).isoformat(),
               "packet_manifest_sha256": hashlib.sha256(manifest.read_bytes()).hexdigest(),
               "report": report}
    with seal.open("x", encoding="utf-8") as handle:
        json.dump(payload, handle, indent=2, sort_keys=True)
        handle.write("\n")
    return seal


def stage2_release_allowed(packet_dir: str | Path) -> bool:
    supplied_root = Path(packet_dir).expanduser()
    if supplied_root.is_symlink():
        return False
    root = supplied_root.resolve()
    seal = root / "stage1.sealed.json"
    manifest = root / "manifest.json"
    artifact_path = root / "artifact"
    if (not root.is_dir() or seal.is_symlink() or manifest.is_symlink()
            or artifact_path.is_symlink() or not seal.is_file()
            or not manifest.is_file() or not artifact_path.is_dir()):
        return False
    try:
        manifest_bytes = manifest.read_bytes()
        payload = json.loads(seal.read_text(encoding="utf-8"))
        if not isinstance(payload, dict) or not isinstance(payload.get("report"), dict):
            return False
        if payload.get("packet_manifest_sha256") != hashlib.sha256(manifest_bytes).hexdigest():
            return False
        packet = json.loads(manifest_bytes)
        if not isinstance(packet, dict):
            return False
        files = packet.get("file_manifest")
        if not isinstance(files, list) or not files:
            return False
        expected_digest = hashlib.sha256(
            json.dumps(files, sort_keys=True).encode()
        ).hexdigest()
        if packet.get("artifact_digest") != expected_digest:
            return False

        expected_paths: set[str] = set()
        for entry in files:
            if not isinstance(entry, dict):
                return False
            rel = entry.get("path")
            safe_path = _safe_packet_path(rel)
            if safe_path is None or rel in expected_paths:
                return False
            expected_paths.add(rel)
            digest = entry.get("sha256")
            size = entry.get("size")
            if (not isinstance(digest, str) or len(digest) != 64
                    or any(ch not in "0123456789abcdef" for ch in digest)
                    or not isinstance(size, int) or isinstance(size, bool) or size < 0):
                return False
            target = artifact_path.joinpath(*safe_path.parts)
            cursor = artifact_path
            for part in safe_path.parts:
                cursor = cursor / part
                if cursor.is_symlink():
                    return False
            try:
                target.resolve(strict=True).relative_to(artifact_path.resolve(strict=True))
            except (OSError, ValueError):
                return False
            if not target.is_file():
                return False
            data = target.read_bytes()
            if len(data) != size or hashlib.sha256(data).hexdigest() != digest:
                return False

        actual_paths, invalid_entries = _artifact_inventory(artifact_path)
        if invalid_entries or actual_paths != expected_paths:
            return False
        return True
    except (OSError, ValueError, KeyError, TypeError, json.JSONDecodeError):
        return False
