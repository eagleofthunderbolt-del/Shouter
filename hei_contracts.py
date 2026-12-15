"""Validation helpers for HEI's structured handoff and verdict records."""
from __future__ import annotations

import re
from typing import Any

SHA_RE = re.compile(r"^[0-9a-f]{40}$")
REVIEW_MODES = {"BLIND", "IDENTITY_EXPOSED_INDEPENDENT", "CONTEXT_CONTAMINATED"}
VERDICTS = {"PASS", "FAIL", "BLOCKED"}


def _nonempty(value: Any) -> bool:
    return isinstance(value, str) and bool(value.strip())


def validate_handoff(packet: dict[str, Any]) -> list[str]:
    errors: list[str] = []
    for field in ("task_id", "requirements_ref", "test_command", "environment",
                  "expected_output", "next_action"):
        if not _nonempty(packet.get(field)):
            errors.append(f"{field} is required")
    if packet.get("from_role") != "IMPLEMENTER":
        errors.append("from_role must be IMPLEMENTER")
    if packet.get("to_role") != "REVIEWER":
        errors.append("to_role must be REVIEWER")
    criteria = packet.get("acceptance_criteria")
    if not isinstance(criteria, list) or not criteria or not all(_nonempty(x) for x in criteria):
        errors.append("acceptance_criteria must be a non-empty list of strings")
    limitations = packet.get("known_limitations")
    if not isinstance(limitations, list) or not all(_nonempty(x) for x in limitations):
        errors.append("known_limitations must be a list of non-empty strings")
    artifact = packet.get("artifact")
    if not isinstance(artifact, dict):
        errors.append("artifact object is required")
    else:
        if not _nonempty(artifact.get("repository")):
            errors.append("artifact.repository is required")
        for field in ("commit", "base_commit"):
            if not isinstance(artifact.get(field), str) or not SHA_RE.fullmatch(artifact[field]):
                errors.append(f"artifact.{field} must be a full 40-character lowercase commit SHA")
        changed = artifact.get("changed_files")
        if not isinstance(changed, list) or not changed or not all(_nonempty(x) for x in changed):
            errors.append("artifact.changed_files must be a non-empty list of paths")
    actual = packet.get("actual_output")
    if not _nonempty(actual):
        errors.append("actual_output is required; use NOT_RUN when no test has run")
    return errors


def validate_verdict(record: dict[str, Any]) -> list[str]:
    errors: list[str] = []
    verdict = record.get("verdict")
    if verdict not in VERDICTS:
        errors.append("verdict must be PASS, FAIL, or BLOCKED")
    if not _nonempty(record.get("task_id")):
        errors.append("task_id is required")
    artifact = record.get("artifact")
    if not isinstance(artifact, dict) or not isinstance(artifact.get("commit"), str) or not SHA_RE.fullmatch(artifact["commit"]):
        errors.append("artifact.commit must be a full 40-character lowercase commit SHA")
    if record.get("review_mode") not in REVIEW_MODES:
        errors.append("review_mode must be BLIND, IDENTITY_EXPOSED_INDEPENDENT, or CONTEXT_CONTAMINATED")
    findings = record.get("findings")
    if not isinstance(findings, list):
        errors.append("findings must be a list")
        findings = []
    for index, finding in enumerate(findings):
        if not isinstance(finding, dict):
            errors.append(f"findings[{index}] must be an object")
            continue
        if not _nonempty(finding.get("file")):
            errors.append(f"findings[{index}].file is required")
        if not isinstance(finding.get("line"), int) or finding["line"] < 1:
            errors.append(f"findings[{index}].line must be a positive integer")
        for field in ("problem", "evidence"):
            if not _nonempty(finding.get(field)):
                errors.append(f"findings[{index}].{field} is required")
    tests = record.get("tests")
    if not isinstance(tests, list):
        errors.append("tests must be a list")
        tests = []
    for index, test in enumerate(tests):
        if not isinstance(test, dict):
            errors.append(f"tests[{index}] must be an object")
            continue
        for field in ("command", "environment", "output"):
            if not _nonempty(test.get(field)):
                errors.append(f"tests[{index}].{field} is required")
        if not isinstance(test.get("exit_code"), int):
            errors.append(f"tests[{index}].exit_code must be an integer")
    limitations = record.get("limitations")
    if not isinstance(limitations, list) or not all(_nonempty(x) for x in limitations):
        errors.append("limitations must be a list of non-empty strings")
        limitations = []
    if not _nonempty(record.get("rationale")):
        errors.append("rationale is required")
    if not _nonempty(record.get("next_action")):
        errors.append("next_action is required")
    if verdict == "FAIL" and not findings:
        errors.append("FAIL requires at least one evidence-backed finding")
    if verdict == "PASS":
        if findings:
            errors.append("PASS cannot contain unresolved findings")
        if not tests:
            errors.append("PASS requires independently executed test evidence")
        elif any(not isinstance(t, dict) or t.get("exit_code") != 0 for t in tests):
            errors.append("PASS requires every recorded test to have exit_code 0")
        if limitations:
            errors.append("PASS with declared limitations must be explicitly scoped; use BLOCKED if required verification is missing")
    if verdict == "BLOCKED" and not limitations:
        errors.append("BLOCKED requires at least one explicit limitation or blocker")
    return errors
