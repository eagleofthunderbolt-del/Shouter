import sqlite3
import threading
import pytest
from hei_core.event_store import EventStore, StateConflict, InvalidTransition

def test_task_requires_two_explicit_agents(tmp_path):
    store=EventStore(tmp_path/"hei.db")
    with pytest.raises(ValueError):
        store.create_task(task_id="t1",title="x",objective="y",
                          agent_agreements=["A"],eligibility_passed=True,actor_id="owner")

def test_compare_and_swap_rejects_stale_version(tmp_path):
    store=EventStore(tmp_path/"hei.db")
    store.create_task(task_id="t1",title="x",objective="y",
                      agent_agreements=["A","B"],eligibility_passed=True,actor_id="owner")
    store.transition(task_id="t1",expected_version=1,to_state="PRIORITIZATION_PENDING",
                     actor_id="A",actor_role="Implementer",reason="qualified")
    with pytest.raises(StateConflict):
        store.transition(task_id="t1",expected_version=1,to_state="PRIORITIZED",
                         actor_id="B",actor_role="Reviewer",reason="stale")

def test_invalid_transition_rejected(tmp_path):
    store=EventStore(tmp_path/"hei.db")
    store.create_task(task_id="t1",title="x",objective="y",
                      agent_agreements=["A","B"],eligibility_passed=True,actor_id="owner")
    with pytest.raises(InvalidTransition):
        store.transition(task_id="t1",expected_version=1,to_state="COMPLETED",
                         actor_id="A",actor_role="Implementer",reason="skip")

def test_only_one_concurrent_claim_wins(tmp_path):
    store=EventStore(tmp_path/"hei.db")
    store.create_task(task_id="t1",title="x",objective="y",
                      agent_agreements=["A","B"],eligibility_passed=True,actor_id="owner")
    outcomes=[]
    def claim(agent):
        try: outcomes.append(("ok",store.claim_task(task_id="t1",agent_id=agent,role="Implementer")))
        except StateConflict: outcomes.append(("conflict",agent))
    threads=[threading.Thread(target=claim,args=(a,)) for a in ("A","B")]
    [t.start() for t in threads]
    [t.join() for t in threads]
    assert sum(x[0]=="ok" for x in outcomes)==1
    assert sum(x[0]=="conflict" for x in outcomes)==1

def test_idempotent_event_append(tmp_path):
    store=EventStore(tmp_path/"hei.db")
    first=store.append_event(event_type="Note",entity_id="e",actor_id="A",
        actor_role="Implementer",payload={"x":1},idempotency_key="same")
    second=store.append_event(event_type="Note",entity_id="e",actor_id="A",
        actor_role="Implementer",payload={"x":1},idempotency_key="same")
    assert first["event_id"]==second["event_id"]
    assert len(store.list_events())==1

def test_implementer_and_reviewer_can_both_be_assigned(tmp_path):
    store=EventStore(tmp_path/"hei.db")
    store.create_task(task_id="t1",title="x",objective="y",
                      agent_agreements=["A","B"],eligibility_passed=True,actor_id="owner")
    store.claim_task(task_id="t1",agent_id="A",role="Implementer")
    store.claim_task(task_id="t1",agent_id="B",role="Reviewer")
    with pytest.raises(StateConflict):
        store.claim_task(task_id="t1",agent_id="C",role="Reviewer")


def test_same_agent_cannot_hold_both_roles_for_one_task(tmp_path):
    store = EventStore(tmp_path / "hei.db")
    store.create_task(task_id="t1", title="x", objective="y",
                      agent_agreements=["A", "B"], eligibility_passed=True,
                      actor_id="owner")
    store.claim_task(task_id="t1", agent_id="A", role="Implementer")
    with pytest.raises(StateConflict):
        store.claim_task(task_id="t1", agent_id="A", role="Reviewer")


def test_claim_rejects_unknown_task(tmp_path):
    store = EventStore(tmp_path / "hei.db")
    with pytest.raises(KeyError):
        store.claim_task(task_id="missing", agent_id="A", role="Implementer")


def test_event_idempotency_key_cannot_hide_a_different_event(tmp_path):
    store = EventStore(tmp_path / "hei.db")
    store.append_event(event_type="Note", entity_id="e", actor_id="A",
                       actor_role="Implementer", payload={"x": 1},
                       idempotency_key="same")
    with pytest.raises(StateConflict, match="different event"):
        store.append_event(event_type="Note", entity_id="e", actor_id="A",
                           actor_role="Implementer", payload={"x": 2},
                           idempotency_key="same")


def test_events_cannot_be_updated_or_deleted_through_sql(tmp_path):
    store = EventStore(tmp_path / "hei.db")
    store.append_event(event_type="Note", entity_id="e", actor_id="A",
                       actor_role="Implementer", payload={"x": 1})
    with store._connect() as db:
        with pytest.raises(sqlite3.IntegrityError, match="append-only"):
            db.execute("UPDATE events SET event_type='Changed'")
        with pytest.raises(Exception, match="append-only"):
            db.execute("DELETE FROM events")


def test_task_requires_nonempty_distinct_agent_identities(tmp_path):
    store = EventStore(tmp_path / "hei.db")
    with pytest.raises(ValueError):
        store.create_task(task_id="t1", title="x", objective="y",
                          agent_agreements=["A", " "], eligibility_passed=True,
                          actor_id="owner")
