"""Transactional local event store and task lifecycle reference implementation.

SQLite provides atomicity for a single database file. This module does not
claim distributed consensus or safe multi-host operation over arbitrary
network filesystems. Deploy a transactional database service for that use.
"""
from __future__ import annotations

import json
import sqlite3
import uuid
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

TASK_STATES = {
    "CANDIDATE", "QUALIFICATION_PENDING", "QUALIFIED",
    "PRIORITIZATION_PENDING", "PRIORITIZED", "READY", "IN_PROGRESS",
    "IMPLEMENTATION_COMPLETE", "STAGE1_PENDING", "STAGE1_RECORDED",
    "STAGE2_PENDING", "REVIEW_DECIDED", "COMPLETED",
    "REJECTED_CANDIDATE", "BLOCKED", "DEFERRED", "CANCELLED", "REOPENED",
}
TRANSITIONS = {
    "CANDIDATE": {"QUALIFICATION_PENDING", "REJECTED_CANDIDATE", "DEFERRED"},
    "QUALIFICATION_PENDING": {"QUALIFIED", "REJECTED_CANDIDATE", "BLOCKED"},
    "QUALIFIED": {"PRIORITIZATION_PENDING", "DEFERRED"},
    "PRIORITIZATION_PENDING": {"PRIORITIZED", "DEFERRED", "BLOCKED"},
    "PRIORITIZED": {"READY", "DEFERRED", "BLOCKED"},
    "READY": {"IN_PROGRESS", "CANCELLED", "BLOCKED"},
    "IN_PROGRESS": {"IMPLEMENTATION_COMPLETE", "BLOCKED", "CANCELLED"},
    "IMPLEMENTATION_COMPLETE": {"STAGE1_PENDING", "REOPENED"},
    "STAGE1_PENDING": {"STAGE1_RECORDED", "BLOCKED"},
    "STAGE1_RECORDED": {"STAGE2_PENDING"},
    "STAGE2_PENDING": {"REVIEW_DECIDED", "BLOCKED"},
    "REVIEW_DECIDED": {"COMPLETED", "REOPENED"},
    "COMPLETED": {"REOPENED"},
    "BLOCKED": {"READY", "IN_PROGRESS", "CANCELLED"},
    "DEFERRED": {"READY", "CANCELLED"},
    "REOPENED": {"IN_PROGRESS", "CANCELLED"},
    "REJECTED_CANDIDATE": set(), "CANCELLED": set(),
}

def now_iso() -> str:
    return datetime.now(timezone.utc).isoformat()

class StateConflict(RuntimeError):
    pass

class InvalidTransition(ValueError):
    pass

class EventStore:
    """Append-only events, CAS task transitions, and atomic task claims."""

    def __init__(self, path: str | Path):
        self.path = str(path)
        Path(self.path).parent.mkdir(parents=True, exist_ok=True)
        with self._connect() as db:
            db.executescript("""
            CREATE TABLE IF NOT EXISTS events (
              sequence INTEGER PRIMARY KEY AUTOINCREMENT,
              event_id TEXT NOT NULL UNIQUE,
              event_type TEXT NOT NULL,
              entity_id TEXT NOT NULL,
              task_id TEXT,
              actor_id TEXT NOT NULL,
              actor_role TEXT NOT NULL,
              occurred_at TEXT NOT NULL,
              recorded_at TEXT NOT NULL,
              correlation_id TEXT NOT NULL,
              causation_id TEXT,
              payload_json TEXT NOT NULL,
              idempotency_key TEXT UNIQUE
            );
            CREATE TABLE IF NOT EXISTS tasks (
              task_id TEXT PRIMARY KEY,
              title TEXT NOT NULL,
              status TEXT NOT NULL,
              state_version INTEGER NOT NULL,
              payload_json TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS active_claims (
              task_id TEXT NOT NULL,
              agent_id TEXT NOT NULL,
              role TEXT NOT NULL,
              claimed_at TEXT NOT NULL,
              PRIMARY KEY(task_id, role)
            );
            """)

    def _connect(self):
        db = sqlite3.connect(self.path, timeout=15, isolation_level=None)
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA foreign_keys=ON")
        db.execute("PRAGMA busy_timeout=15000")
        return db

    def append_event(self, *, event_type: str, entity_id: str, actor_id: str,
                     actor_role: str, payload: dict[str, Any],
                     task_id: str | None = None, occurred_at: str | None = None,
                     correlation_id: str | None = None,
                     causation_id: str | None = None,
                     idempotency_key: str | None = None) -> dict[str, Any]:
        event_id = str(uuid.uuid4())
        with self._connect() as db:
            db.execute("BEGIN IMMEDIATE")
            if idempotency_key:
                existing = db.execute(
                    "SELECT * FROM events WHERE idempotency_key=?", (idempotency_key,)
                ).fetchone()
                if existing:
                    db.execute("COMMIT")
                    return dict(existing)
            db.execute("""
              INSERT INTO events(event_id,event_type,entity_id,task_id,actor_id,
                actor_role,occurred_at,recorded_at,correlation_id,causation_id,
                payload_json,idempotency_key)
              VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
            """, (event_id,event_type,entity_id,task_id,actor_id,actor_role,
                  occurred_at or now_iso(),now_iso(),correlation_id or str(uuid.uuid4()),
                  causation_id,json.dumps(payload,sort_keys=True),idempotency_key))
            row = db.execute("SELECT * FROM events WHERE event_id=?", (event_id,)).fetchone()
            db.execute("COMMIT")
            return dict(row)

    def create_task(self, *, task_id: str, title: str, objective: str,
                    agent_agreements: list[str], eligibility_passed: bool,
                    actor_id: str) -> dict[str, Any]:
        if len(set(agent_agreements)) < 2:
            raise ValueError("Qualification requires explicit agreement from two distinct agents")
        if not eligibility_passed:
            raise ValueError("Authorization, safety and dependency gates must pass first")
        payload = {"objective": objective, "agent_agreements": sorted(set(agent_agreements))}
        with self._connect() as db:
            db.execute("BEGIN IMMEDIATE")
            db.execute("INSERT INTO tasks VALUES(?,?,?,?,?)",
                       (task_id,title,"QUALIFIED",1,json.dumps(payload,sort_keys=True)))
            self._insert_event(db,"TaskQualified",task_id,task_id,actor_id,"Owner",
                               {"status":"QUALIFIED",**payload},None)
            db.execute("COMMIT")
        return self.get_task(task_id)

    def transition(self, *, task_id: str, expected_version: int, to_state: str,
                   actor_id: str, actor_role: str, reason: str,
                   evidence_refs: list[str] | None = None) -> dict[str, Any]:
        if to_state not in TASK_STATES:
            raise InvalidTransition(f"Unknown state: {to_state}")
        with self._connect() as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute("SELECT * FROM tasks WHERE task_id=?", (task_id,)).fetchone()
            if row is None:
                db.execute("ROLLBACK")
                raise KeyError(task_id)
            if row["state_version"] != expected_version:
                db.execute("ROLLBACK")
                raise StateConflict(f"Expected version {expected_version}; current version {row['state_version']}")
            if to_state not in TRANSITIONS.get(row["status"], set()):
                db.execute("ROLLBACK")
                raise InvalidTransition(f"{row['status']} -> {to_state} is not allowed")
            version = expected_version + 1
            db.execute("UPDATE tasks SET status=?,state_version=? WHERE task_id=?",
                       (to_state,version,task_id))
            self._insert_event(db,"TaskTransitioned",task_id,task_id,actor_id,actor_role,
                               {"from_state":row["status"],"to_state":to_state,
                                "state_version":version,"reason":reason,
                                "evidence_refs":evidence_refs or []},None)
            db.execute("COMMIT")
        return self.get_task(task_id)

    def claim_task(self, *, task_id: str, agent_id: str, role: str) -> dict[str, str]:
        if role not in {"Implementer","Reviewer"}:
            raise ValueError("role must be Implementer or Reviewer")
        with self._connect() as db:
            db.execute("BEGIN IMMEDIATE")
            conflicting_role = db.execute(
                "SELECT role FROM active_claims WHERE task_id=? AND agent_id=? AND role<>?",
                (task_id,agent_id,role),
            ).fetchone()
            if conflicting_role:
                db.execute("ROLLBACK")
                raise StateConflict(
                    "The same agent cannot hold both Implementer and Reviewer roles for one task"
                )
            try:
                db.execute("INSERT INTO active_claims VALUES(?,?,?,?)",
                           (task_id,agent_id,role,now_iso()))
            except sqlite3.IntegrityError as exc:
                db.execute("ROLLBACK")
                raise StateConflict("Task already has an active claim") from exc
            self._insert_event(db,"TaskClaimed",task_id,task_id,agent_id,role,
                               {"agent_id":agent_id,"role":role},None)
            db.execute("COMMIT")
        return {"task_id":task_id,"agent_id":agent_id,"role":role}

    def release_claim(self, task_id: str, agent_id: str) -> None:
        with self._connect() as db:
            db.execute("BEGIN IMMEDIATE")
            cur = db.execute("DELETE FROM active_claims WHERE task_id=? AND agent_id=?",
                             (task_id,agent_id))
            if cur.rowcount != 1:
                db.execute("ROLLBACK")
                raise StateConflict("No matching active claim")
            self._insert_event(db,"TaskClaimReleased",task_id,task_id,agent_id,"System",{},None)
            db.execute("COMMIT")

    def get_task(self, task_id: str) -> dict[str, Any]:
        with self._connect() as db:
            row = db.execute("SELECT * FROM tasks WHERE task_id=?", (task_id,)).fetchone()
            if row is None:
                raise KeyError(task_id)
            result = dict(row)
            result["payload"] = json.loads(result.pop("payload_json"))
            return result

    @staticmethod
    def _insert_event(db, event_type, entity_id, task_id, actor_id, actor_role,
                      payload, idempotency_key):
        db.execute("""
          INSERT INTO events(event_id,event_type,entity_id,task_id,actor_id,actor_role,
            occurred_at,recorded_at,correlation_id,causation_id,payload_json,idempotency_key)
          VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
        """, (str(uuid.uuid4()),event_type,entity_id,task_id,actor_id,actor_role,
              now_iso(),now_iso(),str(uuid.uuid4()),None,
              json.dumps(payload,sort_keys=True),idempotency_key))

    def list_events(self, task_id: str | None = None) -> list[dict[str, Any]]:
        with self._connect() as db:
            if task_id:
                rows = db.execute("SELECT * FROM events WHERE task_id=? ORDER BY sequence",
                                  (task_id,)).fetchall()
            else:
                rows = db.execute("SELECT * FROM events ORDER BY sequence").fetchall()
            return [dict(row) for row in rows]
