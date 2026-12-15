"""Known-outcome diagnostic benchmark scoring; no unvalidated composite score."""
from __future__ import annotations

def evaluate_benchmark(cases: list[dict]) -> dict:
    if not cases:
        raise ValueError("benchmark must contain at least one case")
    detected=missed=false_positive=known_good=correct=0
    traceable=0
    for case in cases:
        expected=case.get("expected")
        actual=case.get("actual")
        if expected not in {"FAILURE","GOOD","AMBIGUOUS"}:
            raise ValueError("expected must be FAILURE, GOOD or AMBIGUOUS")
        if actual not in {"CONFIRMED","PROBABLE","POSSIBLE","INCONCLUSIVE","NOT_SUPPORTED"}:
            raise ValueError("actual disposition is invalid")
        has_trace=bool(case.get("evidence_refs"))
        traceable += int(has_trace)
        if expected == "FAILURE":
            if actual in {"CONFIRMED","PROBABLE"}: detected += 1
            else: missed += 1
        elif expected == "GOOD":
            known_good += 1
            if actual in {"CONFIRMED","PROBABLE","POSSIBLE"}: false_positive += 1
            if actual == "NOT_SUPPORTED": correct += 1
        else:
            if actual == "INCONCLUSIVE": correct += 1
    failures=sum(1 for c in cases if c["expected"]=="FAILURE")
    ambiguous=sum(1 for c in cases if c["expected"]=="AMBIGUOUS")
    return {
      "sample_size":len(cases),
      "failure_detection_rate":detected/failures if failures else None,
      "missed_failures":missed,
      "false_positive_rate":false_positive/known_good if known_good else None,
      "known_good_cases":known_good,
      "ambiguous_abstention_rate":sum(1 for c in cases if c["expected"]=="AMBIGUOUS" and c["actual"]=="INCONCLUSIVE")/ambiguous if ambiguous else None,
      "evidence_trace_completeness":traceable/len(cases),
      "correct_disposition_count_on_good_and_ambiguous":correct,
      "limitations":["benchmark metrics are only as representative as the supplied cases",
                     "no statistical confidence interval or calibration metric is computed",
                     "do not infer production reliability from a small or biased benchmark"]
    }
