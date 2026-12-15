import json
from datetime import datetime, timezone, timedelta

import pytest

from hei_core.memory_gate import create_manifest, validate_snapshot


def prepare(root):
    for name in ("decisions.md", "state.md", "failed.md"):
        (root / name).write_text("# " + name + "\n", encoding="utf-8")
    return create_manifest(
        root, commit_sha="a" * 40,
        paths=["decisions.md", "state.md", "failed.md"], snapshot_id="s1"
    )


def validate(root, **kwargs):
    manifest = json.loads((root / "manifest.json").read_text())
    return validate_snapshot(
        root, expected_commit=kwargs.get("expected_commit", "a" * 40),
        expected_tree_sha=kwargs.get("expected_tree_sha", manifest["tree_sha"]),
        max_age_seconds=kwargs.get("max_age_seconds", 600),
    )


def test_valid_snapshot_reconstructs_git_tree(tmp_path):
    manifest = prepare(tmp_path)
    assert validate(tmp_path).status == "VALID"
    assert manifest["tree_sha"]


def test_tampering_invalidates_snapshot(tmp_path):
    prepare(tmp_path)
    (tmp_path / "state.md").write_text("tampered")
    assert validate(tmp_path).status == "INVALID"


def test_missing_snapshot_is_unavailable(tmp_path):
    assert validate_snapshot(
        tmp_path, expected_commit="a" * 40, expected_tree_sha="b" * 40,
        max_age_seconds=600
    ).status == "UNAVAILABLE"


def test_stale_snapshot(tmp_path):
    prepare(tmp_path)
    manifest = json.loads((tmp_path / "manifest.json").read_text())
    manifest["generated_at"] = (
        datetime.now(timezone.utc) - timedelta(days=2)
    ).isoformat()
    (tmp_path / "manifest.json").write_text(json.dumps(manifest))
    assert validate(tmp_path, max_age_seconds=10).status == "STALE"


def test_wrong_authoritative_tree_is_rejected(tmp_path):
    prepare(tmp_path)
    assert validate(tmp_path, expected_tree_sha="b" * 40).status == "INVALID"


def test_unlisted_file_is_rejected(tmp_path):
    prepare(tmp_path)
    (tmp_path / "unlisted.md").write_text("not in manifest")
    result = validate(tmp_path)
    assert result.status == "INVALID"
    assert any("unlisted snapshot files" in reason for reason in result.reasons)


def test_duplicate_manifest_path_is_rejected(tmp_path):
    prepare(tmp_path)
    manifest_path = tmp_path / "manifest.json"
    manifest = json.loads(manifest_path.read_text())
    manifest["files"].append(dict(manifest["files"][0]))
    manifest_path.write_text(json.dumps(manifest))
    assert validate(tmp_path).status == "INVALID"


def test_symlinked_snapshot_file_is_rejected(tmp_path):
    prepare(tmp_path)
    target = tmp_path / "decisions.md"
    target.unlink()
    outside = tmp_path.parent / "outside-memory.md"
    outside.write_text("external")
    target.symlink_to(outside)
    assert validate(tmp_path).status == "INVALID"


def test_create_manifest_rejects_duplicate_and_unsafe_paths(tmp_path):
    for name in ("decisions.md", "state.md", "failed.md"):
        (tmp_path / name).write_text(name)
    with pytest.raises(ValueError, match="duplicate"):
        create_manifest(tmp_path, commit_sha="a" * 40,
                        paths=["decisions.md", "state.md", "state.md", "failed.md"],
                        snapshot_id="dup")
    with pytest.raises(ValueError, match="invalid or duplicate"):
        create_manifest(tmp_path, commit_sha="a" * 40,
                        paths=["decisions.md", "state.md", "failed.md", "../outside"],
                        snapshot_id="unsafe")

def test_manifest_creation_rejects_unlisted_snapshot_files(tmp_path):
    for name in ("decisions.md", "state.md", "failed.md"):
        (tmp_path / name).write_text(name)
    (tmp_path / "extra.md").write_text("extra")
    with pytest.raises(ValueError, match="exactly match"):
        create_manifest(tmp_path, commit_sha="a" * 40,
                        paths=["decisions.md", "state.md", "failed.md"],
                        snapshot_id="s1")


def test_manifest_creation_does_not_overwrite_existing_manifest(tmp_path):
    prepare(tmp_path)
    with pytest.raises(FileExistsError):
        create_manifest(tmp_path, commit_sha="a" * 40,
                        paths=["decisions.md", "state.md", "failed.md"],
                        snapshot_id="s2")
