"""Build immutable review packets without Git history or common IDE metadata.

This is packet preparation, not a guarantee of anonymity or access isolation.
The caller must provide a separate Reviewer workspace and enforce permissions.
"""
from __future__ import annotations

import hashlib
import json
import shutil
import uuid
from datetime import datetime, timezone
from pathlib import Path

EXCLUDED_DIRS={".git",".hg",".svn",".idea",".vscode","__pycache__",".pytest_cache",
               ".gradle","build","dist","target"}
EXCLUDED_FILES={".DS_Store","Thumbs.db"}

class IdentityLeakError(ValueError):
    pass

def build_packet(source_dir: str | Path, output_dir: str | Path, *,
                 identity_markers: list[str] | None = None,
                 technical_context: dict | None = None) -> dict:
    source=Path(source_dir).resolve()
    output=Path(output_dir).resolve()
    if not source.is_dir() or source == output or source in output.parents:
        raise ValueError("source must be a directory and output must not be inside source")
    if output.exists():
        raise FileExistsError("packet output already exists; frozen packets are never overwritten")
    output.mkdir(parents=True)
    artifact=output/"artifact"
    artifact.mkdir()
    markers=[m.encode("utf-8").lower() for m in (identity_markers or []) if m]
    files=[]
    for path in sorted(source.rglob("*")):
        if any(part in EXCLUDED_DIRS for part in path.relative_to(source).parts):
            continue
        if path.name in EXCLUDED_FILES:
            continue
        if path.is_symlink():
            shutil.rmtree(output)
            raise ValueError(f"symbolic links are not allowed in review packets: {path.relative_to(source)}")
        if not path.is_file():
            continue
        rel=path.relative_to(source)
        data=path.read_bytes()
        lower=data.lower()
        leaked=[m.decode("utf-8","ignore") for m in markers if m in lower]
        if leaked:
            shutil.rmtree(output)
            raise IdentityLeakError(f"identity marker found in {rel}")
        dest=artifact/rel
        dest.parent.mkdir(parents=True,exist_ok=True)
        dest.write_bytes(data)
        files.append({"path":rel.as_posix(),"sha256":hashlib.sha256(data).hexdigest(),"size":len(data)})
    manifest={
      "packet_id":str(uuid.uuid4()),"packet_version":1,
      "artifact_digest":hashlib.sha256(json.dumps(files,sort_keys=True).encode()).hexdigest(),
      "file_manifest":files,"created_at":datetime.now(timezone.utc).isoformat(),
      "technical_context":technical_context or {},
      "limitations":["heuristic marker scan cannot prove anonymity",
                     "access isolation must be enforced by the hosting platform",
                     "source code may reveal identity through style or distinctive patterns"]
    }
    (output/"manifest.json").write_text(json.dumps(manifest,indent=2,sort_keys=True)+"\n",encoding="utf-8")
    return manifest

def seal_stage1(packet_dir: str | Path, report: dict) -> Path:
    root=Path(packet_dir).resolve()
    manifest=root/"manifest.json"
    if not manifest.is_file():
        raise FileNotFoundError("packet manifest missing")
    seal=root/"stage1.sealed.json"
    payload={"sealed_at":datetime.now(timezone.utc).isoformat(),
             "packet_manifest_sha256":hashlib.sha256(manifest.read_bytes()).hexdigest(),
             "report":report}
    with seal.open("x",encoding="utf-8") as handle:
        json.dump(payload,handle,indent=2,sort_keys=True)
        handle.write("\n")
    return seal

def stage2_release_allowed(packet_dir: str | Path) -> bool:
    root=Path(packet_dir).resolve()
    seal=root/"stage1.sealed.json"
    manifest=root/"manifest.json"
    if not seal.is_file() or not manifest.is_file():
        return False
    try:
        manifest_bytes=manifest.read_bytes()
        payload=json.loads(seal.read_text(encoding="utf-8"))
        if payload["packet_manifest_sha256"] != hashlib.sha256(manifest_bytes).hexdigest():
            return False
        packet=json.loads(manifest_bytes)
        files=packet["file_manifest"]
        if not isinstance(files,list):
            return False
        expected_digest=hashlib.sha256(
            json.dumps(files,sort_keys=True).encode()
        ).hexdigest()
        if packet.get("artifact_digest") != expected_digest:
            return False
        artifact=(root/"artifact").resolve()
        for entry in files:
            if not isinstance(entry,dict):
                return False
            rel=entry.get("path")
            if not isinstance(rel,str) or not rel or Path(rel).is_absolute() or ".." in Path(rel).parts:
                return False
            target=(artifact/rel).resolve()
            if artifact not in target.parents or target.is_symlink() or not target.is_file():
                return False
            data=target.read_bytes()
            if len(data) != entry.get("size"):
                return False
            if hashlib.sha256(data).hexdigest() != entry.get("sha256"):
                return False
        return True
    except (OSError,ValueError,KeyError,TypeError):
        return False
