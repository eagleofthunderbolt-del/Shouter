import pytest

from hei_core.diagnostics import evaluate_benchmark


def test_benchmark_reports_separate_metrics():
    result = evaluate_benchmark([
        {"expected": "FAILURE", "actual": "CONFIRMED", "evidence_refs": ["log:1"]},
        {"expected": "FAILURE", "actual": "PROBABLE", "evidence_refs": []},
        {"expected": "FAILURE", "actual": "POSSIBLE", "evidence_refs": ["log:2"]},
        {"expected": "FAILURE", "actual": "INCONCLUSIVE", "evidence_refs": []},
        {"expected": "GOOD", "actual": "NOT_SUPPORTED", "evidence_refs": ["log:3"]},
        {"expected": "GOOD", "actual": "POSSIBLE", "evidence_refs": ["log:4"]},
        {"expected": "GOOD", "actual": "INCONCLUSIVE", "evidence_refs": []},
        {"expected": "AMBIGUOUS", "actual": "INCONCLUSIVE", "evidence_refs": ["log:5"]},
        {"expected": "AMBIGUOUS", "actual": "CONFIRMED", "evidence_refs": ["log:6"]},
    ])
    assert result["failure_detection_rate"] == 0.5
    assert result["confirmed_failure_detection_rate"] == 0.25
    assert result["probable_failure_detection_rate"] == 0.25
    assert result["possible_failure_count_not_counted_as_detected"] == 1
    assert result["missed_failures"] == 1
    assert result["false_positive_rate"] == 1 / 3
    assert result["known_good_not_supported_rate"] == 1 / 3
    assert result["known_good_inconclusive_count"] == 1
    assert result["ambiguous_abstention_rate"] == 0.5
    assert result["ambiguous_non_abstention_count"] == 1
    assert result["evidence_trace_completeness"] == 6 / 9


def test_benchmark_rejects_empty_or_non_list_input():
    for cases in ([], {}, None):
        with pytest.raises(ValueError):
            evaluate_benchmark(cases)


def test_benchmark_rejects_invalid_case_and_evidence_refs():
    with pytest.raises(ValueError, match="object"):
        evaluate_benchmark(["not a case"])
    with pytest.raises(ValueError, match="evidence_refs"):
        evaluate_benchmark([
            {"expected": "GOOD", "actual": "NOT_SUPPORTED", "evidence_refs": "log:1"}
        ])
    with pytest.raises(ValueError, match="evidence_refs"):
        evaluate_benchmark([
            {"expected": "GOOD", "actual": "NOT_SUPPORTED", "evidence_refs": [""]}
        ])
