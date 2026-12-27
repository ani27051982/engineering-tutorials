"""A primary database with asynchronous read replicas, and the read policies that go with it.

On one box the database is one primary: every read sees the last write
(**strong**, linearizable for single keys). Scaling reads out means adding
replicas that apply the primary's log a little later (asynchronous
replication). A replica ``lag_ms`` behind shows the state of ``lag_ms`` ago,
so the system becomes **eventually consistent** unless the read path does
something about it:

* ``primary``: every read on the primary (strong, but the primary carries
  all the reads you wanted to move away).
* ``eventual``: any replica, round robin. A user who just changed a price
  may read the old one (the stale read of example 4).
* ``read_your_writes``: the client keeps the log sequence number (LSN) of its
  last write as a session token; a replica is used only if it has applied at
  least that LSN, otherwise the read goes to the primary.
* ``monotonic``: a session sticks to one replica, so it never sees time go
  backwards (two reads through two replicas with different lag can).

:meth:`ReplicatedStore.promote` shows the other loss: on failover to an
asynchronous replica, writes the primary acknowledged but the replica had not
applied yet are gone.

Writes that depend on what was read go through :meth:`ReplicatedStore.write_if`,
a **conditional write**: "write these values only if nobody has written the
keys since I read version ``n``" (in SQL: ``UPDATE ... WHERE id = ? AND version
= ?``). The check runs on the primary, the one place every app node shares, so
it also holds when several nodes, each with its own locks, sell the same stock.
All keys of one call share one log entry: a replica, and a failover, has the
whole order or none of it.

Every log entry carries the primary's time; replica ``i`` has applied every
entry older than ``now - lag_ms[i]``. Time comes from an injected clock that
never runs backwards. The store lives in memory (a restart loses it) and
forgets a version as soon as every replica has applied a newer one of that key.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import itertools
import threading
from dataclasses import dataclass
from typing import Any

from scaling.routing import stable_hash

POLICIES = ("primary", "eventual", "read_your_writes", "monotonic")


@dataclass(frozen=True)
class ReadResult:
    """What a read returned, and from where (``primary`` or ``replica-<i>``)."""

    value: Any
    lsn: int  # LSN of the version returned (0 if absent)
    source: str
    applied_lsn: int  # how far the node that answered had applied the log
    latest_lsn: int = 0  # LSN of the newest version on the primary at that moment (> lsn: a stale read)


class ReplicatedStore:
    """One primary, ``len(replica_lags_ms)`` asynchronous replicas. Thread-safe."""

    def __init__(self, clock, replica_lags_ms: tuple[float, ...] = (50.0, 50.0)) -> None:
        """Replica ``i`` applies the log ``replica_lags_ms[i]`` milliseconds late."""
        if any(lag < 0 for lag in replica_lags_ms):
            raise ValueError("replica lag cannot be negative")
        self.clock = clock
        self.lags = list(replica_lags_ms)
        self._lock = threading.Lock()
        self._lsn = 0
        self._log_start = 0  # entries 1 to _log_start are applied everywhere and forgotten
        self._log_times: list[float] = []  # time of entry lsn = _log_start + index + 1
        self._history: dict[str, list[tuple[int, Any]]] = {}  # key -> [(lsn, value)], oldest first
        self._rr = itertools.count()
        self.reads = {"primary": 0, "replica": 0}
        self.lost_on_failover = 0

    # -- writes ---------------------------------------------------------------
    def write(self, key: str, value: Any) -> int:
        """Write on the primary; returns the new LSN (the client's session token)."""
        with self._lock:
            return self._append({key: value})

    def write_if(self, seen: dict[str, int], values: dict[str, Any]) -> int | None:
        """Write all ``values`` under one LSN, only if every key is still at the version in ``seen``.

        ``seen`` maps each key to the LSN its reader saw (0: the key did not
        exist). Returns the new LSN, or None when another writer came first; then
        nothing is written and the caller has to read again.
        """
        with self._lock:
            if any(self._newest(key) != lsn for key, lsn in seen.items()):
                return None
            return self._append(values)

    def _append(self, values: dict[str, Any]) -> int:
        """Add one log entry with every key of ``values`` (the caller holds the lock)."""
        self._lsn += 1
        self._log_times.append(self.clock.now_ms())
        everywhere = min((self._applied(r) for r in range(len(self.lags))), default=self._lsn)
        for key, value in values.items():
            versions = self._history.setdefault(key, [])
            versions.append((self._lsn, value))
            # No reader can ask for a version older than the newest one that every replica has.
            del versions[:max(0, bisect.bisect_right(versions, everywhere, key=lambda v: v[0]) - 1)]
        if everywhere - self._log_start > 1_000 + len(self._log_times) // 2:  # now and then, not on every write
            del self._log_times[:everywhere - self._log_start]
            self._log_start = everywhere
        return self._lsn

    def _newest(self, key: str) -> int:
        versions = self._history.get(key)
        return versions[-1][0] if versions else 0

    @property
    def primary_lsn(self) -> int:
        """LSN of the last write."""
        with self._lock:
            return self._lsn

    def latest_lsn(self, key: str) -> int:
        """LSN of the newest version of ``key`` on the primary (0 if absent); not counted as a read."""
        with self._lock:
            return self._newest(key)

    def applied_lsn(self, replica: int) -> int:
        """How far replica ``replica`` has applied the log right now."""
        with self._lock:
            return self._applied(replica)

    def lag_ms(self, replica: int) -> float:
        """Age of the oldest write that replica ``replica`` has not applied yet (0 when it has them all)."""
        with self._lock:
            applied = self._applied(replica)
            return self.clock.now_ms() - self._log_times[applied - self._log_start] if applied < self._lsn else 0.0

    def _applied(self, replica: int) -> int:
        cutoff = self.clock.now_ms() - self.lags[replica]
        return self._log_start + bisect.bisect_right(self._log_times, cutoff)

    def _version(self, key: str, upto: int) -> tuple[int, Any]:
        versions = self._history.get(key, [])
        i = bisect.bisect_right(versions, upto, key=lambda v: v[0])
        return versions[i - 1] if i else (0, None)

    # -- reads ----------------------------------------------------------------
    def read_primary(self, key: str) -> ReadResult:
        """The latest version (strong)."""
        with self._lock:
            self.reads["primary"] += 1
            lsn, value = self._version(key, self._lsn)
            return ReadResult(value, lsn, "primary", self._lsn, lsn)

    def read_replica(self, replica: int, key: str) -> ReadResult:
        """The version replica ``replica`` shows now (possibly stale)."""
        with self._lock:
            self.reads["replica"] += 1
            applied = self._applied(replica)
            lsn, value = self._version(key, applied)
            return ReadResult(value, lsn, f"replica-{replica}", applied, self._newest(key))

    def read(self, key: str, policy: str = "primary", min_lsn: int = 0, session: str = "") -> ReadResult:
        """Read ``key`` under one of :data:`POLICIES`."""
        if policy not in POLICIES:
            raise ValueError(f"unknown read policy {policy!r}")
        if policy == "primary" or not self.lags:
            return self.read_primary(key)
        if policy == "monotonic":
            return self.read_replica(stable_hash(session) % len(self.lags), key)
        replica = next(self._rr) % len(self.lags)
        if policy == "read_your_writes":
            # Try the replicas in turn; the first that has applied the token answers.
            for step in range(len(self.lags)):
                r = (replica + step) % len(self.lags)
                if self.applied_lsn(r) >= min_lsn:
                    return self.read_replica(r, key)
            return self.read_primary(key)
        return self.read_replica(replica, key)

    # -- failover -------------------------------------------------------------
    def promote(self, replica: int) -> int:
        """Fail over to replica ``replica``: writes it had not applied are lost. Returns how many.

        The new primary hands out the lost LSNs again, so a token from before
        the failover proves nothing any more, and :meth:`write_if` cannot tell a
        version read before it from a new one with the same LSN (a real log adds
        an epoch or timeline number).
        """
        with self._lock:
            applied = self._applied(replica)
            lost = self._lsn - applied
            for key in list(self._history):
                self._history[key] = [v for v in self._history[key] if v[0] <= applied]
                if not self._history[key]:
                    del self._history[key]
            self._log_times = self._log_times[:applied - self._log_start]
            self._lsn = applied
            self.lost_on_failover += lost
            return lost
