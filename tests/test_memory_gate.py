import json
from datetime import datetime,timezone,timedelta
from hei_core.memory_gate import create_manifest,validate_snapshot

def prepare(root):
    for name in ("decisions.md","state.md","failed.md"):
        (root/name).write_text("# "+name+"\n",encoding="utf-8")
    create_manifest(root,commit_sha="abc123",tree_sha="tree123",
                    paths=["decisions.md","state.md","failed.md"],snapshot_id="s1")

def test_valid_snapshot(tmp_path):
    prepare(tmp_path)
    assert validate_snapshot(tmp_path,expected_commit="abc123",max_age_seconds=600).status=="VALID"

def test_tampering_invalidates_snapshot(tmp_path):
    prepare(tmp_path)
    (tmp_path/"state.md").write_text("tampered")
    assert validate_snapshot(tmp_path,expected_commit="abc123",max_age_seconds=600).status=="INVALID"

def test_missing_file_unavailable(tmp_path):
    assert validate_snapshot(tmp_path,expected_commit="abc123",max_age_seconds=600).status=="UNAVAILABLE"

def test_stale_snapshot(tmp_path):
    prepare(tmp_path)
    manifest=json.loads((tmp_path/"manifest.json").read_text())
    manifest["generated_at"]=(datetime.now(timezone.utc)-timedelta(days=2)).isoformat()
    (tmp_path/"manifest.json").write_text(json.dumps(manifest))
    assert validate_snapshot(tmp_path,expected_commit="abc123",max_age_seconds=10).status=="STALE"
