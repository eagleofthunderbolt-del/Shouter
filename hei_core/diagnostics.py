"""Known-outcome diagnostic benchmark metrics, without an unvalidated composite score."""
from __future__ import annotations

EXPECTED = {"FAILURE", "GOOD", "AMBIGUOUS"}
DISPOSITIONS = {"CONFIRMED", "PROBABLE", "POSSIBLE", "INCONCLUSIVE", "NOT_SUPPORTED"}


def evaluate_benchmark(cases: list[dict]) -> dict:
    if not isinstance(cases, list) or not cases:
        raise ValueError("benchmark must be a non-empty list of cases")

    failures = known_good = ambiguous = 0
    confirmed_failures = probable_failures = possible_failures = 0
    missed_failures = false_positives = good_not_supported = good_inconclusive = 0
    ambiguous_abstentions = ambiguous_non_abstentions = 0
    traceable = 0

    for index, case in enumerate(cases):
        if not isinstance(case, dict):
            raise ValueError(f"case {index} must be an object")
        expected = case.get("expected")
        actual = case.get("actual")
        if expected not in EXPECTED:
            raise ValueError(f"case {index}: expected must be FAILURE, GOOD or AMBIGUOUS")
        if actual not in DISPOSITIONS:
            raise ValueError(f"case {index}: actual disposition is invalid")

        evidence_refs = case.get("evidence_refs", [])
        if (not isinstance(evidence_refs, list)
                or any(not isinstance(ref, str) or not ref.strip() for ref in evidence_refs)):
            raise ValueError(f"case {index}: evidence_refs must be a list of non-empty strings")
        traceable += int(bool(evidence_refs))

        if expected == "FAILURE":
            failures += 1
            if actual == "CONFIRMED":
                confirmed_failures += 1
            elif actual == "PROBABLE":
                probable_failures += 1
            elif actual == "POSSIBLE":
                possible_failures += 1
            else:
                missed_failures += 1
        elif expected == "GOOD":
            known_good += 1
            if actual in {"CONFIRMED", "PROBABLE", "POSSIBLE"}:
                false_positives += 1
            elif actual == "NOT_SUPPORTED":
                good_not_supported += 1
            elif actual == "INCONCLUSIVE":
                good_inconclusive += 1
        else:
            ambiguous += 1
            if actual == "INCONCLUSIVE":
                ambiguous_abstentions += 1
            else:
                ambiguous_non_abstentions += 1

    detected = confirmed_failures + probable_failures
    return {
        "sample_size": len(cases),
        "failure_cases": failures,
        "confirmed_failure_detection_rate": confirmed_failures / failures if failures else None,
        "probable_failure_detection_rate": probable_failures / failures if failures else None,
        "failure_detection_rate": detected / failures if failures else None,
        "possible_failure_count_not_counted_as_detected": possible_failures,
        "missed_failures": missed_failures,
        "known_good_cases": known_good,
        "false_positive_rate": false_positives / known_good if known_good else None,
        "known_good_not_supported_rate": good_not_supported / known_good if known_good else None,
        "known_good_inconclusive_count": good_inconclusive,
        "ambiguous_cases": ambiguous,
        "ambiguous_abstention_rate": (
            ambiguous_abstentions / ambiguous if ambiguous else None
        ),
        "ambiguous_non_abstention_count": ambiguous_non_abstentions,
        "evidence_trace_completeness": traceable / len(cases),
        "limitations": [
            "metrics depend on the validity and representativeness of supplied known-outcome cases",
            "confirmed and probable dispositions are reported separately; the combined detection rate counts both",
            "possible dispositions are not counted as detected failures",
            "no statistical confidence interval, calibration metric or production reliability estimate is computed",
            "evidence reference presence does not establish evidence authenticity or sufficiency",
        ],
    }
