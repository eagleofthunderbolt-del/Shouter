import unittest
from hei_contracts import validate_handoff, validate_verdict


class ContractTests(unittest.TestCase):
    def setUp(self):
        self.sha = "a" * 40
        self.handoff = {
            "task_id": "TASK-1", "from_role": "IMPLEMENTER", "to_role": "REVIEWER",
            "artifact": {"repository": "owner/repo", "commit": self.sha,
                         "base_commit": "b" * 40, "changed_files": ["src/app.py"]},
            "requirements_ref": "requirements.md@abc123",
            "acceptance_criteria": ["Expected behavior is met"],
            "test_command": "python -m unittest", "environment": "Python 3.12, Ubuntu",
            "expected_output": "All tests pass", "actual_output": "All tests pass",
            "known_limitations": [], "next_action": "Review exact commit",
        }
        self.verdict = {
            "verdict": "PASS", "task_id": "TASK-1", "artifact": {"commit": self.sha},
            "review_mode": "IDENTITY_EXPOSED_INDEPENDENT", "findings": [],
            "tests": [{"command": "python -m unittest", "environment": "Python 3.12, Ubuntu",
                       "exit_code": 0, "output": "All tests pass"}],
            "limitations": [], "rationale": "Criteria and independent test evidence passed.",
            "next_action": "Continue within authorized scope",
        }

    def test_valid_handoff(self):
        self.assertEqual(validate_handoff(self.handoff), [])

    def test_handoff_rejects_short_sha(self):
        self.handoff["artifact"]["commit"] = "abc"
        self.assertTrue(any("full 40-character" in e for e in validate_handoff(self.handoff)))

    def test_handoff_rejects_wrong_role(self):
        self.handoff["to_role"] = "IMPLEMENTER"
        self.assertTrue(any("to_role" in e for e in validate_handoff(self.handoff)))

    def test_valid_pass_verdict(self):
        self.assertEqual(validate_verdict(self.verdict), [])

    def test_pass_requires_successful_tests(self):
        self.verdict["tests"][0]["exit_code"] = 1
        self.assertTrue(any("exit_code 0" in e for e in validate_verdict(self.verdict)))

    def test_fail_requires_finding(self):
        self.verdict["verdict"] = "FAIL"
        self.assertTrue(any("at least one" in e for e in validate_verdict(self.verdict)))

    def test_blocked_requires_limitation(self):
        self.verdict["verdict"] = "BLOCKED"
        self.assertTrue(any("limitation or blocker" in e for e in validate_verdict(self.verdict)))

    def test_review_mode_is_explicit(self):
        self.verdict["review_mode"] = "BLIND_BUT_NOT_REALLY"
        self.assertTrue(any("review_mode" in e for e in validate_verdict(self.verdict)))


if __name__ == "__main__":
    unittest.main()
