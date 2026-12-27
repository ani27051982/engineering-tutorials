"""A trace log that is only written in the risky window after a write.

A cached entry can only go wrong while a delete and a fill race, and that race
is over a few seconds after the write. Logging every fill of every key would
cost more than the cache itself. So the tracer remembers which keys were
written recently and keeps a record only for those (Meta calls the same idea
consistency tracing).

:func:`diagnose` then reads the few records of one wrong answer and names the
step that went wrong. A missing record is evidence too: a delete that was
never sent to a replica leaves no line.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import OrderedDict, defaultdict, deque
from typing import Any

#: The causes :func:`diagnose` can name, each with the sentence shown to a person.
CAUSES = {
    "replica_skipped": "the relay never sent the delete to this replica",
    "delivery_late": "the delete was sent, and the replica has not received it yet",
    "outside_window": "the replica processed the delete after the trace window had closed, so no record says how",
    "lost_delete": "the replica received the delete and neither removed nor kept the entry on purpose",
    "wrong_compare": "the replica kept an older version because it judged it to be newer",
    "stale_fill": "a fill that read the database before the write landed after the delete",
    "torn_fill": "a fill stored an old value under the new version number",
    "no_trace": "no trace records for this write",
    "unexplained": "the trace shows no known fault",
}


class Tracer:
    """Keeps records for keys written in the last ``window_ms``, and counts the rest."""

    def __init__(self, window_ms: float = 10_000, keep_ms: float = 900_000) -> None:
        """``window_ms`` is the risky window; records are dropped after ``keep_ms``."""
        self.window_ms = window_ms
        self.keep_ms = keep_ms
        self.offered = 0  # what logging everything would have written
        self.kept = 0
        self._written: OrderedDict[str, float] = OrderedDict()  # key -> time of its last write
        self._log: deque[dict[str, Any]] = deque()  # all records in time order, to drop the oldest
        self._by_key: defaultdict[str, deque[dict[str, Any]]] = defaultdict(deque)

    def __len__(self) -> int:
        """Records held now."""
        return len(self._log)

    def open_window(self, key: str, now: float) -> None:
        """Called on every commit: from now on, changes of ``key`` are worth a record."""
        self._written[key] = now
        self._written.move_to_end(key)
        while next(iter(self._written.values())) < now - self.window_ms:
            self._written.popitem(last=False)
        while self._log and self._log[0]["at_ms"] < now - self.keep_ms:
            old = self._log.popleft()["key"]
            self._by_key[old].popleft()
            if not self._by_key[old]:
                del self._by_key[old]

    def record(self, at_ms: float, key: str, where: str, action: str, version: int, **details: Any) -> None:
        """Write one record if ``key`` is inside its window."""
        self.offered += 1
        opened = self._written.get(key)
        if opened is None or at_ms - opened > self.window_ms:
            return
        self.kept += 1
        entry = {"at_ms": at_ms, "key": key, "where": where, "action": action, "version": version, **details}
        self._log.append(entry)
        self._by_key[key].append(entry)

    def records(self, key: str) -> list[dict[str, Any]]:
        """The records held for ``key``, oldest first."""
        return list(self._by_key.get(key, ()))


def diagnose(records: list[dict[str, Any]], replica: str, version: int, processed: bool = False) -> str:
    """Name the cause of a wrong answer of ``replica`` for the write that made ``version``.

    ``processed`` is what the replica itself said about this write. If it has
    processed a delete that no record shows, the delete came after the window.
    """
    commit = next((r for r in records if r["action"] == "commit" and r["version"] == version), None)
    if commit is None:
        return "no_trace"
    here = [r for r in records if r["where"] == replica]
    # A torn fill is wrong whenever it lands, before or after the delete.
    if any(r["action"] == "set" and r["version"] == version and r["digest"] != commit["digest"] for r in here):
        return "torn_fill"
    if not any(r["action"] == "sent" and r["version"] == version and replica in r["to"] for r in records):
        return "replica_skipped"
    received = next((i for i, r in enumerate(here) if r["action"] == "received" and r["version"] == version), None)
    if received is None:
        return "outside_window" if processed else "delivery_late"
    after = here[received + 1:]
    if any(r["action"] == "set" and r["version"] < version for r in after):
        return "stale_fill"
    if any(r["action"] == "kept" and r["held"] < version for r in after):
        return "wrong_compare"
    if not any(r["action"] == "removed" for r in after):
        return "lost_delete"
    return "unexplained"
