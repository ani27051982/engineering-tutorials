"""Two guests, one last room: four ways to decide who gets it, measured under contention.

Each guest is a small process on a virtual clock (milliseconds) that talks
to the **real** sqlite3 inventory store; only the network and the time a
statement takes are modelled. Because the processes interleave on the
clock, the classic races really happen, in a reproducible order:

* ``no lock``: read ``total_reserved``, decide in the application, write
  ``total_reserved = read + 1``. Two guests read 9 of 10, both write 10:
  two bookings, one room counted (a **lost update**). The CHECK constraint
  cannot see it: the counter never exceeds the limit, it is just wrong.
* ``optimistic``: the same, but the write is ``... WHERE version = ?``; the
  loser gets 0 rows, re-reads and retries after a jittered backoff.
* ``conditional``: one statement, ``UPDATE ... SET total_reserved =
  total_reserved + 1 WHERE total_reserved + 1 <= total_inventory +
  overbook_allowance``. The row is locked only while that statement runs.
* ``pessimistic``: ``SELECT ... FOR UPDATE`` (a row lock held from the read
  through the application's decision to the commit), modelled with a FIFO
  lock per row; the database writes go to the real store.

Timing model (milliseconds): one network leg 0.5 (a round trip 1.0), a
statement 0.1, a commit 0.4, application think time between read and write
0.5. Reads do not lock (MVCC); every UPDATE holds the row lock from the
statement to its commit, so writes to one night queue behind each other in
every strategy. A guest's latency is from its arrival to its answer;
``round_trips`` counts the application's calls to the database (a
pessimistic booking is three: SELECT FOR UPDATE, UPDATE, COMMIT).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import itertools
import random
from collections import deque
from dataclasses import asdict, dataclass

from hotel.inventory import InventoryStore
from hotel.metrics import Histogram

STRATEGIES = ("no lock", "optimistic", "conditional", "pessimistic")

HOTEL, ROOM, NIGHT = "stadium-inn", "std", "2027-05-01"


@dataclass(frozen=True)
class Timing:
    """Modelled costs in milliseconds."""

    leg: float = 0.5
    stmt: float = 0.1
    commit: float = 0.4
    think: float = 0.5
    backoff: float = 1.0
    max_attempts: int = 8


def _store(rooms_left: int) -> InventoryStore:
    store = InventoryStore(name="contention")
    store.add_hotel(HOTEL, "lisbon", "Stadium Inn", 3, [
        {"room_type": ROOM, "name": "Standard", "max_guests": 2, "rooms": 100, "base_rate_cents": 20000}],
        NIGHT, 1)
    store.raw_increment(HOTEL, ROOM, NIGHT, 100 - rooms_left)
    store.drain_changes()
    return store


class _Sim:
    """A tiny process scheduler: generators yield ``("sleep", ms)``, ``("lock", key)`` or ``("unlock", key)``."""

    def __init__(self) -> None:
        self.now = 0.0
        self._heap: list[tuple[float, int, object]] = []
        self._seq = itertools.count()
        self._locks: dict[str, object] = {}
        self._waiters: dict[str, deque] = {}
        self.max_queue = 0

    def start(self, at: float, proc) -> None:
        heapq.heappush(self._heap, (at, next(self._seq), proc))

    def _step(self, proc) -> None:
        try:
            cmd = next(proc)
        except StopIteration:
            return
        kind, arg = cmd
        if kind == "sleep":
            heapq.heappush(self._heap, (self.now + arg, next(self._seq), proc))
        elif kind == "lock":
            if self._locks.get(arg) is None:
                self._locks[arg] = proc
                heapq.heappush(self._heap, (self.now, next(self._seq), proc))
            else:
                q = self._waiters.setdefault(arg, deque())
                q.append(proc)
                self.max_queue = max(self.max_queue, len(q))
        elif kind == "unlock":
            q = self._waiters.get(arg)
            if q:
                nxt = q.popleft()
                self._locks[arg] = nxt
                heapq.heappush(self._heap, (self.now, next(self._seq), nxt))
            else:
                self._locks[arg] = None
            heapq.heappush(self._heap, (self.now, next(self._seq), proc))

    def run(self) -> None:
        while self._heap:
            self.now, _, proc = heapq.heappop(self._heap)
            self._step(proc)


def _guest(sim: _Sim, store: InventoryStore, strategy: str, gid: int, out: dict, trace: list | None,
           t: Timing, rng: random.Random):
    """One guest trying to book one room for the night."""
    arrived = sim.now
    attempts = conflicts = trips = 0
    lock_wait = 0.0

    def log(event: str) -> None:
        if trace is not None:
            trace.append({"t_ms": round(sim.now, 2), "guest": f"guest {gid}", "event": event})

    result = "sold_out"
    if strategy in ("no lock", "optimistic"):
        while True:
            attempts += 1
            trips += 1
            yield "sleep", t.leg
            row = store.read_night(HOTEL, ROOM, NIGHT)
            limit = row["total_inventory"] + row["overbook_allowance"]
            log(f"reads reserved {row['total_reserved']} of {limit}, version {row['version']}")
            yield "sleep", t.stmt + t.leg + t.think
            if row["total_reserved"] >= limit:
                log("sees no room: sold out")
                break
            yield "sleep", t.leg
            trips += 1
            asked = sim.now
            yield "lock", NIGHT  # an UPDATE holds the row lock until its commit
            lock_wait = max(lock_wait, sim.now - asked)
            if strategy == "no lock":
                store.write_reserved_blind(HOTEL, ROOM, NIGHT, row["total_reserved"] + 1)
                log(f"writes reserved = {row['total_reserved'] + 1} (blind)")
                yield "sleep", t.stmt + t.commit
                yield "unlock", NIGHT
                yield "sleep", t.leg
                result = "booked"
                break
            ok = store.write_reserved_if_version(HOTEL, ROOM, NIGHT, row["total_reserved"] + 1, row["version"])
            log(f"writes reserved = {row['total_reserved'] + 1} if version = {row['version']}: "
                + ("1 row, booked" if ok else "0 rows, conflict"))
            yield "sleep", t.stmt + t.commit
            yield "unlock", NIGHT
            yield "sleep", t.leg
            if ok:
                result = "booked"
                break
            conflicts += 1
            if attempts >= t.max_attempts:
                result = "gave_up"
                break
            yield "sleep", rng.uniform(0, t.backoff * 2 ** (attempts - 1))
    elif strategy == "conditional":
        attempts = trips = 1
        yield "sleep", t.leg
        asked = sim.now
        yield "lock", NIGHT
        lock_wait = sim.now - asked
        ok = store.increment_if_available(HOTEL, ROOM, NIGHT, 1)
        log("conditional UPDATE: " + ("1 row, booked" if ok else "0 rows, sold out"))
        yield "sleep", t.stmt + t.commit
        yield "unlock", NIGHT
        yield "sleep", t.leg
        result = "booked" if ok else "sold_out"
    elif strategy == "pessimistic":
        attempts, trips = 1, 2
        yield "sleep", t.leg
        asked = sim.now
        yield "lock", NIGHT
        lock_wait = sim.now - asked
        row = store.read_night(HOTEL, ROOM, NIGHT)
        limit = row["total_inventory"] + row["overbook_allowance"]
        log(f"SELECT ... FOR UPDATE after waiting {lock_wait:.1f} ms: reserved {row['total_reserved']} of {limit}")
        yield "sleep", t.stmt + t.leg + t.think + t.leg
        if row["total_reserved"] < limit:
            store.write_reserved_blind(HOTEL, ROOM, NIGHT, row["total_reserved"] + 1)
            trips += 1
            log(f"writes reserved = {row['total_reserved'] + 1}, commits")
            yield "sleep", t.stmt + t.commit
            result = "booked"
        else:
            log("sees no room: rolls back")
            yield "sleep", t.commit
        yield "unlock", NIGHT
        yield "sleep", t.leg
    else:
        raise ValueError(strategy)
    out["latency"].observe((sim.now - arrived) / 1000)
    out["results"][result] = out["results"].get(result, 0) + 1
    out["attempts"] += attempts
    out["conflicts"] += conflicts
    out["round_trips"] += trips
    out["lock_wait_ms"] = max(out["lock_wait_ms"], lock_wait)


def run(strategy: str, guests: int, rooms_left: int, window_ms: float, seed: int = 3,
        timing: Timing | None = None, trace: bool = False) -> dict:
    """``guests`` arrive uniformly at random within ``window_ms``; ``rooms_left`` rooms remain."""
    t = timing or Timing()
    rng = random.Random(seed)
    store = _store(rooms_left)
    sim = _Sim()
    out = {"latency": Histogram("x", "x", window=None), "results": {}, "attempts": 0, "conflicts": 0,
           "round_trips": 0, "lock_wait_ms": 0.0}
    log: list | None = [] if trace else None
    arrivals = sorted(rng.uniform(0, window_ms) for _ in range(guests)) if guests > 2 else \
        [i * 0.2 for i in range(guests)]
    for i, at in enumerate(arrivals, 1):
        sim.start(at, _guest(sim, store, strategy, i, out, log, t, rng))
    sim.run()
    final = store.read_night(HOTEL, ROOM, NIGHT)
    limit = final["total_inventory"] + final["overbook_allowance"]
    booked = out["results"].get("booked", 0)
    sold_before = limit - rooms_left
    report = {
        "strategy": strategy, "guests": guests, "rooms_left": rooms_left, "window_ms": window_ms,
        "booked": booked, "sold_out": out["results"].get("sold_out", 0), "gave_up": out["results"].get("gave_up", 0),
        "counter_after": final["total_reserved"], "really_sold": sold_before + booked,
        "oversold": max(0, sold_before + booked - limit), "lost_updates": sold_before + booked - final["total_reserved"],
        "attempts": out["attempts"], "conflicts": out["conflicts"], "round_trips": out["round_trips"],
        "max_lock_wait_ms": round(out["lock_wait_ms"], 2), "max_lock_queue": sim.max_queue,
        "latency_ms": {k: round(v * 1000, 2) for k, v in out["latency"].percentiles().items()},
        "makespan_ms": round(sim.now, 2),
    }
    if trace:
        report["trace"] = log
    store.close()
    return report


def last_room() -> dict:
    """Worked example 2: the two-guest traces, then 50 and 200 guests competing for 10 rooms."""
    traces = {s: run(s, 2, 1, 0.0, trace=True) for s in STRATEGIES}
    loads = []
    for guests, rooms, window in ((50, 10, 20.0), (200, 10, 20.0), (20, 20, 1000.0)):
        for s in STRATEGIES:
            r = run(s, guests, rooms, window)
            loads.append({k: v for k, v in r.items()})
    return {"timing_ms": asdict(Timing()), "two_guests_last_room": traces, "under_contention": loads}
