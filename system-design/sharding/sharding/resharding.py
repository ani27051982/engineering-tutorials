"""Example 7: online resharding end to end, and splitting a hot shard.

:class:`ReshardJob` moves the slot range ``[lo, hi)`` from its current owner
(the *source*) to a *target* node while both keep serving traffic:

=============  =====================================================================
phase          what happens
=============  =====================================================================
copying        the source mirrors every new write in the range to the target (dual
               writes), and the backfill copies existing records in batches, in
               ``(slot, key)`` order, remembering a **copy cursor** so a crashed job
               resumes where it stopped instead of starting over
verified       per-slot checksums (count + order-independent digest) match on both
               sides; mismatching slots are re-copied ("repair") and checked again
frozen         writes to the range get ``ShardFrozen`` (retryable) for a moment so the
               last in-flight writes settle and a final checksum can be exact
cut_over       a new map version gives the range to the target (compare-and-set on
               the version); stale routers get ``WrongShard`` and refresh. The
               target now mirrors writes *back* to the source, so the move can still
               be rolled back without losing a write
done           cleanup: the reverse mirror stops and the source drops its old copy
rolled_back    before cutover: drop the target's copy. After cutover: publish the old
               owner again as a new map version; the reverse mirror kept it current
=============  =====================================================================

Every copy uses "install only if newer" (:meth:`ShardNode.apply`), so the
order of backfill and dual writes does not matter: the highest version wins.

:func:`plan_hot_split` picks where to cut a hot shard so both halves get the
same *load* (not the same number of slots), and refuses when one slot carries
more than half of it: a celebrity key cannot be split by moving slots.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass, field
from enum import Enum

from sharding.metrics import Registry, log_event
from sharding.node import ShardNode
from sharding.shard_map import ShardMapService


class Phase(str, Enum):
    """States of a :class:`ReshardJob` (see the module table)."""

    PLANNED = "planned"
    COPYING = "copying"
    VERIFIED = "verified"
    FROZEN = "frozen"
    CUT_OVER = "cut_over"
    DONE = "done"
    ROLLED_BACK = "rolled_back"


class ReshardError(Exception):
    """A step was called in the wrong phase or a safety check failed."""


@dataclass
class VerifyReport:
    """Result of comparing per-slot checksums of the source and the target."""

    slots_checked: int
    source_keys: int
    target_keys: int
    mismatched_slots: list[int] = field(default_factory=list)
    repaired_slots: list[int] = field(default_factory=list)

    @property
    def ok(self) -> bool:
        """True when every slot matched (after any repair)."""
        return not self.mismatched_slots


def _compare(a: dict[int, tuple[int, int]], b: dict[int, tuple[int, int]]) -> list[int]:
    return sorted(s for s in set(a) | set(b) if a.get(s) != b.get(s))


class ReshardJob:
    """Moves slots ``[lo, hi)`` to ``target`` online. Drive it step by step or call :meth:`run`."""

    def __init__(
        self,
        map_service: ShardMapService,
        nodes: Mapping[str, ShardNode],
        lo: int,
        hi: int,
        target: str,
        batch_size: int = 200,
        metrics: Registry | None = None,
        job_id: str = "reshard-1",
    ) -> None:
        """Plan the move. The range must belong to exactly one source shard today."""
        owners = {s for a, b, s in map_service.current.ranges() if a < hi and b > lo}
        if len(owners) != 1:
            raise ReshardError(f"slots [{lo}, {hi}) span shards {sorted(owners)}; move one source at a time")
        self.source_name = owners.pop()
        if self.source_name == target:
            raise ReshardError("source and target are the same shard")
        if batch_size <= 0:
            raise ValueError("batch_size must be positive")
        self.map_service, self.nodes = map_service, nodes
        self.lo, self.hi, self.target_name = lo, hi, target
        self.batch_size = batch_size
        self.job_id = job_id
        self.phase = Phase.PLANNED
        self.cursor: tuple[int, str] | None = None
        self.backfill_done = False
        self.copied = self.batches = 0
        self.repaired_slots: list[int] = []
        self.map_version_before = map_service.current.version
        self.map_version_after: int | None = None
        metrics = metrics or Registry()
        self._copied_metric = metrics.counter("sharding_reshard_rows_copied_total", "Rows copied by backfill.", ("job",))
        self._phase_metric = metrics.gauge("sharding_reshard_phase", "1 for the current phase of each job.", ("job", "phase"))

    @property
    def source(self) -> ShardNode:
        """The node giving the range away."""
        return self.nodes[self.source_name]

    @property
    def target(self) -> ShardNode:
        """The node receiving the range."""
        return self.nodes[self.target_name]

    def _set_phase(self, phase: Phase) -> None:
        self._phase_metric.set(0, job=self.job_id, phase=self.phase.value)
        self.phase = phase
        self._phase_metric.set(1, job=self.job_id, phase=phase.value)
        log_event("reshard_phase", self.job_id, phase=phase.value, lo=self.lo, hi=self.hi,
                  source=self.source_name, target=self.target_name, cursor=self.cursor)

    def _require(self, *phases: Phase) -> None:
        if self.phase not in phases:
            raise ReshardError(f"{self.job_id} is {self.phase.value}, expected {[p.value for p in phases]}")

    # -- 1. dual writes + backfill ---------------------------------------------------

    def start(self) -> None:
        """Turn on dual writes (source mirrors to target) and begin the backfill."""
        self._require(Phase.PLANNED)
        self.target.accept_incoming(self.lo, self.hi)
        # Mirror first, then copy: a write that lands after the backfill passed
        # its key still reaches the target through the mirror.
        self.source.add_mirror(self.lo, self.hi, self.target)
        self._set_phase(Phase.COPYING)

    def copy_batch(self) -> int:
        """Copy the next batch after the cursor. Returns rows read (0 when finished)."""
        self._require(Phase.COPYING)
        rows = self.source.scan_range(self.lo, self.hi, self.cursor, self.batch_size)
        for cursor, key, record in rows:
            self.target.apply(key, record)
            self.cursor = cursor
        self.copied += len(rows)
        self.batches += 1 if rows else 0
        self._copied_metric.inc(len(rows), job=self.job_id)
        if len(rows) < self.batch_size:
            self.backfill_done = True
        return len(rows)

    def backfill(self) -> int:
        """Run batches until the cursor reaches the end of the range."""
        while not self.backfill_done:
            self.copy_batch()
        return self.copied

    def state(self) -> dict[str, object]:
        """What a real job persists after each batch so it can resume after a crash."""
        return {"job_id": self.job_id, "lo": self.lo, "hi": self.hi, "source": self.source_name,
                "target": self.target_name, "phase": self.phase.value,
                "cursor": list(self.cursor) if self.cursor else None, "copied": self.copied}

    @classmethod
    def resume(cls, state: Mapping[str, object], map_service: ShardMapService,
               nodes: Mapping[str, ShardNode], batch_size: int = 200, metrics: Registry | None = None) -> ReshardJob:
        """Rebuild a crashed copying job from :meth:`state`. Mirrors live on the nodes, so they are still on."""
        if state["phase"] != Phase.COPYING.value:
            raise ReshardError("only a copying job can be resumed in this lesson")
        job = cls(map_service, nodes, state["lo"], state["hi"], state["target"], batch_size, metrics, state["job_id"])
        job.phase = Phase.COPYING
        job.cursor = tuple(state["cursor"]) if state["cursor"] else None
        job.copied = int(state["copied"])
        return job

    # -- 2. verification ---------------------------------------------------------------

    def compare(self) -> VerifyReport:
        """Checksum both sides of the range without changing anything."""
        a = self.source.checksums(self.lo, self.hi)
        b = self.target.checksums(self.lo, self.hi)
        return VerifyReport(len(set(a) | set(b)), sum(c for c, _ in a.values()),
                            sum(c for c, _ in b.values()), _compare(a, b))

    def verify(self, repair: bool = True, max_rounds: int = 3) -> VerifyReport:
        """Compare checksums; re-copy mismatching slots up to ``max_rounds`` times."""
        self._require(Phase.COPYING, Phase.VERIFIED)
        if not self.backfill_done:
            raise ReshardError("verify after the backfill has finished")
        report = self.compare()
        repaired: list[int] = []
        rounds = 0
        while not report.ok and repair and rounds < max_rounds:
            rounds += 1
            for slot in report.mismatched_slots:
                self.target.drop_range(slot, slot + 1)
                for _, key, record in self.source.scan_range(slot, slot + 1, None, limit=10**9):
                    self.target.apply(key, record)
                repaired.append(slot)
            report = self.compare()
        report.repaired_slots = repaired
        self.repaired_slots += repaired
        log_event("reshard_verify", self.job_id, ok=report.ok, slots=report.slots_checked,
                  source_keys=report.source_keys, target_keys=report.target_keys,
                  mismatched=len(report.mismatched_slots), repaired=len(repaired))
        if report.ok:
            self._set_phase(Phase.VERIFIED)
        return report

    # -- 3. cutover ------------------------------------------------------------------------

    def begin_cutover(self) -> None:
        """Freeze writes to the range on the source (they get the retryable ShardFrozen)."""
        self._require(Phase.VERIFIED)
        self.source.freeze(self.lo, self.hi)
        self._set_phase(Phase.FROZEN)

    def finish_cutover(self) -> int:
        """Final check, publish the new map, reverse the mirror, unfreeze. Returns the new map version."""
        self._require(Phase.FROZEN)
        final = self.compare()
        if not final.ok:
            self.source.unfreeze(self.lo, self.hi)
            self._set_phase(Phase.VERIFIED)
            raise ReshardError(f"final checksum mismatch in slots {final.mismatched_slots[:5]}; not cutting over")
        current = self.map_service.current
        new_map = current.with_move(self.lo, self.hi, self.target_name)
        self.map_service.publish(new_map, expected_version=current.version)  # nodes learn ownership here
        self.map_version_after = new_map.version
        self.target.stop_incoming(self.lo, self.hi)
        self.source.remove_mirror(self.lo, self.hi)
        self.source.accept_incoming(self.lo, self.hi)
        self.target.add_mirror(self.lo, self.hi, self.source)  # reverse replication: rollback stays possible
        self.source.unfreeze(self.lo, self.hi)
        self._set_phase(Phase.CUT_OVER)
        return new_map.version

    def cutover(self) -> int:
        """:meth:`begin_cutover` and :meth:`finish_cutover` back to back."""
        self.begin_cutover()
        return self.finish_cutover()

    # -- 4. cleanup or rollback ------------------------------------------------------------

    def cleanup(self) -> int:
        """Stop the reverse mirror and delete the source's old copy. Returns rows dropped."""
        self._require(Phase.CUT_OVER)
        self.target.remove_mirror(self.lo, self.hi)
        self.source.stop_incoming(self.lo, self.hi)
        dropped = self.source.drop_range(self.lo, self.hi)
        self._set_phase(Phase.DONE)
        return dropped

    def rollback(self) -> None:
        """Undo the move from any phase before :meth:`cleanup`; no acknowledged write is lost."""
        self._require(Phase.COPYING, Phase.VERIFIED, Phase.FROZEN, Phase.CUT_OVER)
        if self.phase is Phase.CUT_OVER:
            self.target.freeze(self.lo, self.hi)
            if not self.compare().ok:
                self.target.unfreeze(self.lo, self.hi)
                raise ReshardError("source fell behind the reverse mirror; repair before rolling back")
            current = self.map_service.current
            back = current.with_move(self.lo, self.hi, self.source_name)
            self.map_service.publish(back, expected_version=current.version)
            self.map_version_after = back.version
            self.source.stop_incoming(self.lo, self.hi)
            self.target.remove_mirror(self.lo, self.hi)
            self.target.unfreeze(self.lo, self.hi)
            self.target.drop_range(self.lo, self.hi)
        else:
            self.source.remove_mirror(self.lo, self.hi)
            self.source.unfreeze(self.lo, self.hi)
            self.target.drop_range(self.lo, self.hi)
            self.target.stop_incoming(self.lo, self.hi)
        self._set_phase(Phase.ROLLED_BACK)

    def run(self) -> dict[str, object]:
        """Every step in order (no traffic in between); returns :meth:`summary`."""
        self.start()
        self.backfill()
        if not self.verify().ok:
            raise ReshardError("verification failed after repair")
        self.cutover()
        self.cleanup()
        return self.summary()

    def summary(self) -> dict[str, object]:
        """JSON-friendly outcome (used by golden files and the HTTP admin endpoint)."""
        return {"job_id": self.job_id, "source": self.source_name, "target": self.target_name,
                "slots": [self.lo, self.hi], "phase": self.phase.value, "rows_copied": self.copied,
                "batches": self.batches, "repaired_slots": len(self.repaired_slots),
                "map_version_before": self.map_version_before, "map_version_after": self.map_version_after}


@dataclass(frozen=True)
class SplitPlan:
    """Where to cut a hot shard's busiest range so both halves carry similar load."""

    shard: str
    lo: int
    at: int
    hi: int
    left_load: float
    right_load: float
    hottest_slot: int
    hottest_slot_share: float  # of the shard's load
    splittable: bool
    reason: str

    def as_dict(self) -> dict[str, object]:
        """JSON form."""
        return {"shard": self.shard, "lo": self.lo, "at": self.at, "hi": self.hi,
                "left_load": round(self.left_load, 2), "right_load": round(self.right_load, 2),
                "hottest_slot": self.hottest_slot, "hottest_slot_share": round(self.hottest_slot_share, 4),
                "splittable": self.splittable, "reason": self.reason}


def plan_hot_split(shard_map, shard: str, slot_load: Mapping[int, float]) -> SplitPlan:
    """Choose a split slot in ``shard``'s busiest range that halves its load.

    ``slot_load`` is requests (or bytes, or keys) per slot over a recent window.
    The new shard takes ``[at, hi)``. If a single slot carries more than half
    of the shard's load, the best split still leaves that slot's shard hot, so
    the plan is marked unsplittable: fix the key (salt it), not the layout.
    """
    ranges = shard_map.ranges_of(shard)
    if not ranges:
        raise ValueError(f"{shard} owns no slots")

    def load(lo: int, hi: int) -> float:
        return sum(v for s, v in slot_load.items() if lo <= s < hi)

    lo, hi = max(ranges, key=lambda r: (load(*r), -r[0]))
    if hi - lo < 2:
        raise ValueError("a one-slot range cannot be split")
    total = load(lo, hi)
    hottest = max(range(lo, hi), key=lambda s: (slot_load.get(s, 0.0), -s))
    share = slot_load.get(hottest, 0.0) / total if total else 0.0
    best_at, best_gap, left = lo + 1, None, 0.0
    running = 0.0
    for at in range(lo + 1, hi):
        running += slot_load.get(at - 1, 0.0)
        gap = abs(running - (total - running))
        if best_gap is None or gap < best_gap:
            best_at, best_gap, left = at, gap, running
    splittable = share <= 0.5
    reason = ("halves the load" if splittable else
              f"slot {hottest} alone carries {share:.0%} of {shard}'s load; split the key (salting), not the shard")
    return SplitPlan(shard, lo, best_at, hi, left, total - left, hottest, share, splittable, reason)
