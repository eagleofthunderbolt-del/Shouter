"""Small command-line entry points for HEI foundation checks."""
import argparse
import json
from .memory_gate import validate_snapshot


def main():
    parser = argparse.ArgumentParser(prog="hei")
    sub = parser.add_subparsers(dest="command", required=True)
    gate = sub.add_parser("validate-memory")
    gate.add_argument("snapshot_dir")
    gate.add_argument("--expected-commit", required=True)
    gate.add_argument("--expected-tree", required=True,
                      help="Trusted Git tree SHA obtained independently of the snapshot")
    gate.add_argument("--max-age-seconds", type=int, required=True)
    args = parser.parse_args()
    if args.command == "validate-memory":
        result = validate_snapshot(
            args.snapshot_dir,
            expected_commit=args.expected_commit,
            expected_tree_sha=args.expected_tree,
            max_age_seconds=args.max_age_seconds,
        )
        print(json.dumps(result.as_dict(), indent=2))
        raise SystemExit(0 if result.status == "VALID" else 2)
