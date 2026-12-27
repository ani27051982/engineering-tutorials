"""Idempotency keys for ``POST /reservations``: one booking per key, the same answer on every retry.

Clients retry: a mobile app on a train, a browser with a double click, an
online travel agency whose own request to the hotel timed out. Without a
key, each retry is a second booking (two rooms held, maybe two charges).
With ``Idempotency-Key``, the server stores the first answer and replays it.

The record goes through two states in a small sqlite3 table, separate from
the inventory shards (the key belongs to the client's request, which can
name any hotel):

* ``in_progress``: claimed by the first request, with a **lease**; a copy
  that arrives meanwhile gets 409 ``in_progress`` (retry shortly), and if the
  first request crashed, the lease runs out and the next copy takes over
  (with a ``claim`` of its own, so the old request, if it was only slow, can
  no longer write or delete the record).
* ``done``: the status and body to replay, with the request's fingerprint.
  The same key with another body is a client bug: 422, never a booking.

Definitive answers are stored (201 confirmed, 409 sold out, 402 declined);
retryable ones (503 payment unavailable) delete the record so a retry can
run again. Finished keys are deleted after a day (:meth:`purge`, called by the
maintenance loop). The inventory shard adds a second guard,
``UNIQUE (guest_id, idem_key)`` on reservations, so even two copies that
both got past this table cannot hold two rooms (see
:meth:`hotel.inventory.InventoryStore.hold`).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import sqlite3
import threading
import uuid

SCHEMA = """
CREATE TABLE IF NOT EXISTS idempotency_keys (
    scope        TEXT NOT NULL,
    idem_key     TEXT NOT NULL,
    fingerprint  TEXT NOT NULL,
    state        TEXT NOT NULL CHECK (state IN ('in_progress', 'done')),
    status       INTEGER,
    response     TEXT,
    locked_until REAL,
    claim        TEXT NOT NULL,
    created_at   REAL NOT NULL,
    PRIMARY KEY (scope, idem_key)
) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS idempotency_by_age ON idempotency_keys (created_at);
"""


class IdempotencyStore:
    """Claim, finish, replay or abandon idempotency keys (one sqlite3 database, thread-safe)."""

    def __init__(self, path: str = ":memory:", lease_s: float = 30.0) -> None:
        """``lease_s``: how long a claimed key blocks copies before another request may take it over."""
        self.conn = sqlite3.connect(path, isolation_level=None, check_same_thread=False)
        self.conn.row_factory = sqlite3.Row
        self.conn.executescript(SCHEMA)
        self.lease_s = lease_s
        self.lock = threading.Lock()
        self.takeovers = 0

    def begin(self, scope: str, key: str, fp: str, now: float) -> tuple[str, dict | None]:
        """Claim ``(scope, key)``: returns ``("new" | "replay" | "mismatch" | "in_progress", record)``.

        The record of ``new`` holds the ``claim`` to give to :meth:`finish` or :meth:`abandon`.
        """
        claim = uuid.uuid4().hex
        with self.lock:
            self.conn.execute("BEGIN IMMEDIATE")
            try:
                row = self.conn.execute("SELECT * FROM idempotency_keys WHERE scope = ? AND idem_key = ?",
                                        (scope, key)).fetchone()
                if row is None:
                    self.conn.execute("INSERT INTO idempotency_keys (scope, idem_key, fingerprint, state, "
                                      "locked_until, claim, created_at) VALUES (?, ?, ?, 'in_progress', ?, ?, ?)",
                                      (scope, key, fp, now + self.lease_s, claim, now))
                    out = ("new", {"claim": claim})
                elif row["fingerprint"] != fp:
                    out = ("mismatch", dict(row))
                elif row["state"] == "done":
                    out = ("replay", {"status": row["status"], "body": json.loads(row["response"])})
                elif row["locked_until"] is not None and row["locked_until"] > now:
                    out = ("in_progress", dict(row))
                else:
                    self.conn.execute("UPDATE idempotency_keys SET locked_until = ?, claim = ? "
                                      "WHERE scope = ? AND idem_key = ?", (now + self.lease_s, claim, scope, key))
                    self.takeovers += 1
                    out = ("new", {"claim": claim})
                self.conn.execute("COMMIT")
                return out
            except BaseException:
                self.conn.execute("ROLLBACK")
                raise

    def finish(self, scope: str, key: str, status: int, body: dict, claim: str | None = None) -> bool:
        """Store the definitive answer to replay; False if another request took the key over meanwhile."""
        with self.lock:
            cur = self.conn.execute("UPDATE idempotency_keys SET state = 'done', status = ?, response = ?, "
                                    "locked_until = NULL WHERE scope = ? AND idem_key = ? "
                                    "AND state = 'in_progress' AND (? IS NULL OR claim = ?)",
                                    (status, json.dumps(body, sort_keys=True), scope, key, claim, claim))
            return cur.rowcount == 1

    def abandon(self, scope: str, key: str, claim: str | None = None) -> None:
        """Forget a claim whose request failed in a retryable way, so a retry runs again."""
        with self.lock:
            self.conn.execute("DELETE FROM idempotency_keys WHERE scope = ? AND idem_key = ? "
                              "AND state = 'in_progress' AND (? IS NULL OR claim = ?)", (scope, key, claim, claim))

    def purge(self, now: float, keep_s: float = 86_400.0) -> int:
        """Delete keys claimed more than ``keep_s`` ago (not one whose lease still runs); returns how many."""
        with self.lock:
            return self.conn.execute("DELETE FROM idempotency_keys WHERE created_at < ? "
                                     "AND (locked_until IS NULL OR locked_until <= ?)", (now - keep_s, now)).rowcount

    def count(self) -> dict[str, int]:
        """Keys by state."""
        with self.lock:
            rows = self.conn.execute("SELECT state, COUNT(*) AS n FROM idempotency_keys GROUP BY state").fetchall()
        return {r["state"]: r["n"] for r in rows}
