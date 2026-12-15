from hei_core.diagnostics import evaluate_benchmark

def test_benchmark_reports_separate_metrics():
    result=evaluate_benchmark([
      {"expected":"FAILURE","actual":"CONFIRMED","evidence_refs":["log:1"]},
      {"expected":"FAILURE","actual":"INCONCLUSIVE","evidence_refs":[]},
      {"expected":"GOOD","actual":"NOT_SUPPORTED","evidence_refs":["log:2"]},
      {"expected":"GOOD","actual":"POSSIBLE","evidence_refs":["log:3"]},
      {"expected":"AMBIGUOUS","actual":"INCONCLUSIVE","evidence_refs":["log:4"]}
    ])
    assert result["failure_detection_rate"]==0.5
    assert result["false_positive_rate"]==0.5
    assert result["evidence_trace_completeness"]==0.8
