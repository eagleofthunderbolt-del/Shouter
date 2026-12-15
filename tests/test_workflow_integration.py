from hei_core.event_store import EventStore


def test_task_lifecycle_and_event_history_integrate(tmp_path):
    store = EventStore(tmp_path / "hei-integration.db")
    store.create_task(
        task_id="trial-1",
        title="Bounded HEI integration trial",
        objective="Exercise the reference task lifecycle and event history",
        agent_agreements=["implementer-app", "reviewer-app"],
        eligibility_passed=True,
        actor_id="owner",
    )

    store.claim_task(task_id="trial-1", agent_id="implementer-app", role="Implementer")
    store.claim_task(task_id="trial-1", agent_id="reviewer-app", role="Reviewer")

    transitions = [
        ("PRIORITIZATION_PENDING", "Implementer"),
        ("PRIORITIZED", "Implementer"),
        ("READY", "Owner"),
        ("IN_PROGRESS", "Implementer"),
        ("IMPLEMENTATION_COMPLETE", "Implementer"),
        ("STAGE1_PENDING", "System"),
        ("STAGE1_RECORDED", "Reviewer"),
        ("STAGE2_PENDING", "System"),
        ("REVIEW_DECIDED", "Reviewer"),
        ("COMPLETED", "Owner"),
    ]
    version = 1
    for state, role in transitions:
        task = store.transition(
            task_id="trial-1",
            expected_version=version,
            to_state=state,
            actor_id=role.lower(),
            actor_role=role,
            reason=f"integration trial transition to {state}",
            evidence_refs=[f"trial-1:{state}"],
        )
        version += 1
        assert task["status"] == state
        assert task["state_version"] == version

    store.release_claim("trial-1", "implementer-app")
    store.release_claim("trial-1", "reviewer-app")

    final_task = store.get_task("trial-1")
    events = store.list_events("trial-1")
    event_types = [event["event_type"] for event in events]

    assert final_task["status"] == "COMPLETED"
    assert final_task["state_version"] == 11
    assert event_types[0] == "TaskQualified"
    assert event_types.count("TaskTransitioned") == 10
    assert event_types.count("TaskClaimed") == 2
    assert event_types.count("TaskClaimReleased") == 2
    assert [event["sequence"] for event in events] == sorted(
        event["sequence"] for event in events
    )
    released = [event for event in events if event["event_type"] == "TaskClaimReleased"]
    assert {event["actor_role"] for event in released} == {"Implementer", "Reviewer"}
