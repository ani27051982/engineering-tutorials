"""The system under test: a database, its change stream and a fleet of cache replicas.

This is the part a real team already has. It is small and in memory, but the
timing is real: a delete reaches each replica after a lag, and a fill reads the
database first and lands in the cache later. Five bugs can be planted, and none
of them makes a read fail or a metric of the cache look odd:

* ``lost_delete``: one delete in N fails inside the replica, which still moves on
* ``stale_fill``: no version floor is kept after a delete, so a slow fill puts the old value back
* ``wrong_compare``: versions are compared as text, so "10" counts as older than "9"
* ``skip_new_replica``: a replica added by a resize is missing from the relay's list
* ``torn_fill``: a fill reads the value first and the version number at the end

The checker never imports this module. It gets a :class:`Fleet` as a
:class:`~cachecheck.model.SystemClient`, or the same calls over HTTP.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import itertools
import random
import threading
from collections import OrderedDict
from collections.abc import Callable
from typing import Any

from cachecheck.model import Answer, Event, Row, StreamGap, Unreachable, stable_hash
from cachecheck.tracing import Tracer

#: The bugs that can be planted.
BUGS = ("lost_delete", "stale_fill", "wrong_compare", "skip_new_replica", "torn_fill")

ABSENT = Row(0, None)  # a row that never existed


class ChangeStream:
    """The commit log as consumers see it: offsets only go up, old events are trimmed."""

    def __init__(self, retention: int = 100_000) -> None:
        """Hold the newest ``retention`` events."""
        self.retention = retention
        self.connected = True  # False: consumers get no answer
        self.first_offset = 0
        self._events: list[Event] = []

    @property
    def end_offset(self) -> int:
        """The offset the next event will get."""
        return self.first_offset + len(self._events)

    def append(self, key: str | None, row: Row, now: float) -> Event:
        """Add one event and trim the oldest beyond the retention."""
        event = Event(self.end_offset, key, row.version, row.digest, now)
        self._events.append(event)
        # Trim in blocks: deleting from the front of a list one by one is quadratic.
        extra = len(self._events) - self.retention
        if extra > self.retention // 10:
            del self._events[:extra]
            self.first_offset += extra
        return event

    def read(self, offset: int, limit: int) -> list[Event]:
        """Events from ``offset`` on; an offset that was trimmed raises :class:`StreamGap`."""
        if not self.connected:
            raise Unreachable("the change stream does not answer")
        if offset < self.first_offset:
            raise StreamGap(self.first_offset)
        start = offset - self.first_offset
        return self._events[start:start + limit]


class Replica:
    """One cache server: entries with versions, deletes applied in order, fills checked by version."""

    def __init__(self, name: str, capacity: int, joined_at: int, tracer: Tracer, bugs: set[str],
                 lost_one_in: int) -> None:
        """``joined_at`` is the stream position the replica starts from."""
        self.name = name
        self.capacity = capacity
        self.applied_offset = joined_at - 1
        self.reachable = True
        self.entries: OrderedDict[str, Row] = OrderedDict()
        self._floors: OrderedDict[str, tuple[int, float]] = OrderedDict()
        self._tracer = tracer
        self._fleet_bugs = bugs
        self.own_bugs: set[str] = set()
        self._lost_one_in = lost_one_in

    def has(self, bug: str) -> bool:
        """Whether ``bug`` is planted in the whole fleet or in this replica."""
        return bug in self._fleet_bugs or bug in self.own_bugs

    def get(self, key: str, offset: int) -> Answer:
        """Answer a client. A cached "no such row" carries no version, as in most caches."""
        processed = self.applied_offset >= offset
        row = self.entries.get(key)
        if row is None:
            return Answer("miss", None, None, processed)
        if row.value is None:
            return Answer("not_found", None, None, processed)
        return Answer("hit", row.version, row.digest, processed)

    def apply(self, event: Event, now: float) -> None:
        """Process one event of the stream: drop the entry if the event is newer."""
        self.applied_offset = event.offset  # "processed" means handled, not handled well
        key = event.key
        if key is None:
            return
        self._tracer.record(now, key, self.name, "received", event.version)
        if not self.has("stale_fill"):
            self._raise_floor(key, event.version, now)
        held = self.entries.get(key)
        if held is None:
            return
        if self.has("lost_delete") and stable_hash(self.name, event.offset) % self._lost_one_in == 0:
            return  # an error on the way to the removal that nobody logged
        if self.has("wrong_compare"):
            newer = str(event.version) > str(held.version)
        else:
            newer = event.version > held.version
        if newer:
            del self.entries[key]
            self._tracer.record(now, key, self.name, "removed", event.version, held=held.version)
        else:
            self._tracer.record(now, key, self.name, "kept", event.version, held=held.version)

    def fill(self, key: str, row: Row, read_ms: float, now: float) -> None:
        """Store what a reader loaded at ``read_ms``, unless something newer is known."""
        floor = self._floors.get(key, (0, 0.0))[0]
        held = self.entries.get(key, ABSENT)
        if row.version < max(floor, held.version):
            self._tracer.record(now, key, self.name, "refused", row.version, read_ms=read_ms)
            return
        self.entries[key] = row
        self.entries.move_to_end(key)
        self._tracer.record(now, key, self.name, "set", row.version, digest=row.digest, read_ms=read_ms)
        if len(self.entries) > self.capacity:
            # Oldest fill first, not least recently read: the checker's own reads then change nothing.
            old_key, old = self.entries.popitem(last=False)
            self._tracer.record(now, old_key, self.name, "evicted", old.version)

    def _raise_floor(self, key: str, version: int, now: float) -> None:
        """Remember for 10 s that ``key`` reached ``version``, longer than any fill takes."""
        self._floors[key] = (version, now + 10_000)
        self._floors.move_to_end(key)
        while next(iter(self._floors.values()))[1] < now:
            self._floors.popitem(last=False)


class Fleet:
    """Database, relay and replicas on one clock. Implements :class:`~cachecheck.model.SystemClient`.

    Nothing runs in the background: every call first carries out the deliveries
    and fills that are due by now, in the order of their times.
    """

    def __init__(self, clock: Any, replicas: tuple[str, ...] = ("r1", "r2", "r3"), *, lag_ms: float = 100,
                 fill_ms: tuple[float, float] = (20, 200), slow_fill_ms: tuple[float, float] = (1_000, 3_000),
                 slow_fill_share: float = 0.02, capacity: int = 10_000, lost_one_in: int = 50, seed: int = 1,
                 retention: int = 100_000, trace_window_ms: float = 10_000) -> None:
        """``lag_ms`` is the mean delivery time of a delete; fills take ``fill_ms``, a few ``slow_fill_ms``."""
        self.clock = clock
        self.stream = ChangeStream(retention)
        self.tracer = Tracer(trace_window_ms)
        self.bugs: set[str] = set()
        self.database_up = True
        self.lag_ms = {name: lag_ms for name in replicas}
        self._default_lag = lag_ms
        self._fill = (fill_ms, slow_fill_ms, slow_fill_share)
        self._capacity = capacity
        self._lost_one_in = lost_one_in
        self._rng = random.Random(seed)
        self._rows: dict[str, Row] = {}
        self._replicas: dict[str, Replica] = {}
        self._relay_targets: list[str] = []
        self._last_delivery: dict[str, float] = {}
        self._due: list[tuple[float, int, Callable[[float], None]]] = []
        self._seq = itertools.count()
        self._lock = threading.RLock()
        for name in replicas:
            self.add_replica(name)

    # -- what the application does -------------------------------------------------
    def load(self, key: str, version: int, value: str) -> None:
        """Put a row in the database that was there before the story starts (no event)."""
        self._rows[key] = Row(version, value)

    def write(self, key: str, value: str | None) -> Event:
        """Commit a new version of ``key`` (``None`` deletes the row) and send the delete to the replicas."""
        with self._lock:
            now = self._catch_up()
            row = Row(self._rows.get(key, ABSENT).version + 1, value)
            event = self.stream.append(key, row, now)  # first: it refuses a value that has no digest
            self._rows[key] = row
            self.tracer.open_window(key, now)
            self.tracer.record(now, key, "database", "commit", row.version, digest=row.digest)
            self.tracer.record(now, key, "relay", "sent", row.version, to=list(self._relay_targets))
            self._relay(event, now)
            return event

    def heartbeat(self) -> None:
        """Commit an empty event, so that consumers can tell a quiet stream from a dead one."""
        with self._lock:
            now = self._catch_up()
            self._relay(self.stream.append(None, ABSENT, now), now)

    def read(self, key: str, replica: str, fill_ms: float | None = None) -> Row:
        """A client's read through one replica: a miss loads the row and fills the cache later."""
        with self._lock:
            now = self._catch_up()
            server = self._server(replica)
            held = server.entries.get(key)
            if held is not None:
                return held
            row = self._rows.get(key, ABSENT)
            if fill_ms is None:
                usual, slow, share = self._fill
                fill_ms = self._rng.uniform(*(slow if self._rng.random() < share else usual))
            self._schedule(now + fill_ms, lambda at: self._land_fill(server, key, row, now, at))
            return row

    # -- operating the fleet, and breaking it ----------------------------------------
    def add_replica(self, name: str) -> None:
        """Resize: ``name`` starts to serve clients, and the relay should learn about it."""
        with self._lock:
            self._catch_up()
            if name in self._replicas:
                raise ValueError(f"{name} already serves")
            self._replicas[name] = Replica(name, self._capacity, self.stream.end_offset, self.tracer, self.bugs,
                                           self._lost_one_in)
            self.lag_ms.setdefault(name, self._default_lag)
            if "skip_new_replica" not in self.bugs:
                self._relay_targets.append(name)

    def remove_replica(self, name: str) -> None:
        """Resize the other way: ``name`` stops serving."""
        with self._lock:
            del self._replicas[name]
            if name in self._relay_targets:  # not if skip_new_replica was planted when it joined
                self._relay_targets.remove(name)

    def set_reachable(self, name: str, reachable: bool) -> None:
        """Make a replica answer its clients or not. It keeps processing the stream."""
        with self._lock:
            self._replicas[name].reachable = reachable

    def plant(self, bug: str, replica: str | None = None) -> None:
        """Switch one of :data:`BUGS` on, in the whole fleet or in one replica."""
        if bug not in BUGS:
            raise ValueError(f"unknown bug {bug}")
        with self._lock:
            self._catch_up()  # what was due before now still went right
            (self.bugs if replica is None else self._replicas[replica].own_bugs).add(bug)

    def fix(self, bug: str) -> None:
        """Switch a bug off. Entries that are already wrong stay wrong."""
        with self._lock:
            self._catch_up()
            for bugs in (self.bugs, *(server.own_bugs for server in self._replicas.values())):
                bugs.discard(bug)
            if bug == "skip_new_replica":
                self._relay_targets = list(self._replicas)

    def is_wrong(self, replica: str, key: str) -> bool:
        """Ground truth for tests and tables: would a client of this replica get a wrong answer?"""
        with self._lock:
            self._catch_up()
            held, row = self._replicas[replica].entries.get(key), self._rows.get(key, ABSENT)
            # Two "no such row" answers look the same to a client, whatever their versions.
            return held is not None and held != row and (held.value, row.value) != (None, None)

    def wrong_entries(self) -> list[tuple[str, str]]:
        """Ground truth: every ``(replica, key)`` that is wrong now."""
        with self._lock:
            self._catch_up()
            return [(name, key) for name, server in self._replicas.items() for key in list(server.entries)
                    if self.is_wrong(name, key)]

    # -- SystemClient: what the checker may ask -----------------------------------------
    def replicas(self) -> list[str]:
        """The serving replicas (service discovery, not the relay's list)."""
        with self._lock:
            return list(self._replicas)

    def get(self, replica: str, key: str, offset: int) -> Answer:
        """A plain cache read. A miss is only reported: the checker never fills."""
        with self._lock:
            self._catch_up()
            return self._server(replica).get(key, offset)

    def read_stream(self, offset: int, limit: int) -> list[Event]:
        """Events from ``offset`` on."""
        with self._lock:
            return self.stream.read(offset, limit)

    def read_database(self, key: str) -> Row:
        """The row itself."""
        with self._lock:
            if not self.database_up:
                raise Unreachable("the database does not answer")
            return self._rows.get(key, ABSENT)

    def trace(self, key: str) -> list[dict[str, Any]]:
        """The trace records of ``key``."""
        with self._lock:
            self._catch_up()
            return self.tracer.records(key)

    # -- internals ---------------------------------------------------------------------
    def _server(self, name: str) -> Replica:
        server = self._replicas.get(name)
        if server is None or not server.reachable:
            raise Unreachable(f"{name} does not answer")
        return server

    def _relay(self, event: Event, now: float) -> None:
        for name in self._relay_targets:
            # One connection per replica: a delete never overtakes an earlier one.
            lag = self.lag_ms[name] * self._rng.uniform(0.5, 1.5)
            at = max(now + lag, self._last_delivery.get(name, 0.0))
            self._last_delivery[name] = at
            server = self._replicas[name]
            self._schedule(at, lambda due, server=server: server.apply(event, due))

    def _land_fill(self, server: Replica, key: str, row: Row, read_ms: float, now: float) -> None:
        if server.has("torn_fill"):
            row = Row(self._rows.get(key, ABSENT).version, row.value)
        server.fill(key, row, read_ms, now)

    def _schedule(self, at: float, action: Callable[[float], None]) -> None:
        heapq.heappush(self._due, (at, next(self._seq), action))

    def _catch_up(self) -> float:
        now = self.clock.now_ms()
        while self._due and self._due[0][0] <= now:
            at, _, action = heapq.heappop(self._due)
            action(at)
        return now
