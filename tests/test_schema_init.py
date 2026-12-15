from hei_core.event_store import EventStore


def test_active_claims_schema_initializes_with_timestamp_column(tmp_path):
    store = EventStore(tmp_path / "hei.db")
    with store._connect() as db:
        columns = {
            row["name"] for row in db.execute("PRAGMA table_info(active_claims)")
        }
    assert {"task_id", "agent_id", "role", "claimed_at"} <= columns
