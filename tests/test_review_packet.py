import json

import pytest

from hei_core.review_packet import (
    build_packet, IdentityLeakError, seal_stage1, stage2_release_allowed
)


def test_packet_excludes_git_and_seals_stage1(tmp_path):
    src = tmp_path / "src"
    src.mkdir()
    (src / ".git").mkdir()
    (src / ".git" / "config").write_text("identity")
    (src / "main.py").write_text("print('hello')")
    out = tmp_path / "packet"
    build_packet(src, out)
    assert not (out / "artifact" / ".git").exists()
    assert not stage2_release_allowed(out)
    seal_stage1(out, {"findings": []})
    assert stage2_release_allowed(out)


def test_identity_marker_blocks_packet_and_cleans_partial_output(tmp_path):
    src = tmp_path / "src"
    src.mkdir()
    (src / "main.py").write_text("# author: agent-alpha")
    with pytest.raises(IdentityLeakError):
        build_packet(src, tmp_path / "packet", identity_markers=["agent-alpha"])
    assert not (tmp_path / "packet").exists()


def test_frozen_packet_cannot_be_overwritten(tmp_path):
    src = tmp_path / "src"
    src.mkdir()
    (src / "x").write_text("x")
    out = tmp_path / "packet"
    build_packet(src, out)
    with pytest.raises(FileExistsError):
        build_packet(src, out)


def test_artifact_tampering_blocks_stage2(tmp_path):
    src = tmp_path / "src"
    src.mkdir()
    (src / "main.py").write_text("print('original')")
    out = tmp_path / "packet"
    build_packet(src, out)
    seal_stage1(out, {"findings": []})
    (out / "artifact" / "main.py").write_text("print('tampered')")
    assert not stage2_release_allowed(out)


def test_symlink_is_rejected_from_review_packet(tmp_path):
    src = tmp_path / "src"
    src.mkdir()
    outside = tmp_path / "outside.txt"
    outside.write_text("external")
    (src / "leak.txt").symlink_to(outside)
    with pytest.raises(ValueError, match="symbolic links"):
        build_packet(src, tmp_path / "packet")
    assert not (tmp_path / "packet").exists()


def test_unlisted_artifact_file_blocks_stage2(tmp_path):
    src = tmp_path / "src"
    src.mkdir()
    (src / "main.py").write_text("print('hello')")
    out = tmp_path / "packet"
    build_packet(src, out)
    seal_stage1(out, {"findings": []})
    (out / "artifact" / "hidden.txt").write_text("not reviewed")
    assert not stage2_release_allowed(out)


def test_symlink_inside_artifact_blocks_stage2(tmp_path):
    src = tmp_path / "src"
    src.mkdir()
    (src / "main.py").write_text("print('hello')")
    out = tmp_path / "packet"
    build_packet(src, out)
    seal_stage1(out, {"findings": []})
    outside = tmp_path / "outside.txt"
    outside.write_text("external")
    (out / "artifact" / "leak.txt").symlink_to(outside)
    assert not stage2_release_allowed(out)


def test_symlinked_manifest_or_seal_blocks_stage2(tmp_path):
    src = tmp_path / "src"
    src.mkdir()
    (src / "main.py").write_text("print('hello')")
    out = tmp_path / "packet"
    build_packet(src, out)
    seal_stage1(out, {"findings": []})
    (out / "manifest-copy.json").write_bytes((out / "manifest.json").read_bytes())
    (out / "manifest.json").unlink()
    (out / "manifest.json").symlink_to(out / "manifest-copy.json")
    assert not stage2_release_allowed(out)


def test_empty_source_cannot_create_review_packet(tmp_path):
    src = tmp_path / "src"
    src.mkdir()
    with pytest.raises(ValueError, match="at least one"):
        build_packet(src, tmp_path / "packet")
    assert not (tmp_path / "packet").exists()
