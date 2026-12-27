"""A shard server: owns slot ranges, versions every record, refuses what it does not own.

:class:`ShardNode` stands in for one database server (a MySQL primary under
Vitess, a Redis Cluster master, a MongoDB shard). Compared with the plain
:class:`~sharding.store.Shard` dict it adds what online resharding needs:

* **Ownership check.** Every client call names a key; the node computes the
  slot and raises :class:`WrongShard` if the slot is not in its ranges. A
  router with a stale map is told, refreshes and retries, instead of quietly
  writing to a shard that no longer owns the key (a lost update; see
  ``test_stale_router_write_after_cutover_is_redirected_not_lost``).
* **Versions.** Each key carries a version that goes up by one on every write
  (deletes leave a versioned tombstone). Copies made by the backfill or by the
  mirror stream use :meth:`apply`, which only installs a newer version, so a
  slow backfill can never overwrite a fresher write.
* **Mirroring (dual writes at the source).** While a slot range is moving,
  every write to it is forwarded to the target node, like Vitess VReplication
  or a CDC stream. Doing the second write here rather than in each router
  means a router with an old map cannot forget it. The copy is sent *after*
  this node's lock is released (and before the client gets its answer): no
  thread ever holds two node locks, so moves in opposite directions cannot
  deadlock. The versions make the order of arrival irrelevant.
* **Freeze.** During cutover the moving range rejects writes with the
  retryable :class:`ShardFrozen` until the final checksum is done.
* **Idempotency.** Mutations may carry an ``op_id``; a retried op returns the
  first result instead of applying twice. The id belongs to one key and one
  body: the same id with another body is refused (:class:`OpIdReused`). The
  remembered ids move to the new owner together with their slots. They live in
  memory and only the last ``dedup_capacity`` are kept.
* **Change events and a local secondary index** for :mod:`sharding.indexes`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import threading
from collections import OrderedDict
from collections.abc import Callable, Iterable, Iterator
from contextlib import contextmanager
from dataclasses import dataclass
from typing import Any

from sharding.hashing import HASH_SPACE, stable_hash
from sharding.shard_map import NUM_SLOTS, ShardMap, slot_of


class ShardError(Exception):
    """Base class for errors a shard returns to a router."""


class WrongShard(ShardError):
    """The node does not own the key's slot (Redis ``MOVED``, MongoDB ``StaleConfig``)."""

    def __init__(self, shard: str, key: object, slot: int, map_version: int) -> None:
        super().__init__(f"{shard} does not own slot {slot} of {key!r} (shard knows map v{map_version})")
        self.shard, self.key, self.slot, self.map_version = shard, key, slot, map_version


class ShardFrozen(ShardError):
    """Writes to this slot are paused for a cutover. Retry after a short backoff."""


class ShardUnavailable(ShardError):
    """The node is down or unreachable."""


class OpIdReused(ShardError):
    """An op id came back for the same key with a different operation or body."""


class StaleShardMap(ShardError):
    """A fan-out query was planned with another map version than the node has."""


@dataclass(frozen=True)
class Record:
    """A stored value with its version; ``deleted`` marks a tombstone."""

    value: Any
    version: int
    deleted: bool = False


@dataclass(frozen=True)
class ChangeEvent:
    """One committed write, emitted for asynchronous consumers (the global index)."""

    shard: str
    key: object
    version: int
    old_value: Any
    new_value: Any  # None for a delete


@dataclass(eq=False)
class Mirror:
    """Forward writes in ``[lo, hi)`` to ``target``; ``in_flight`` copies are not there yet."""

    lo: int
    hi: int
    target: ShardNode
    in_flight: int = 0


@dataclass(frozen=True)
class AppliedOp:
    """What a node remembers about an op id: the slots it touched, its body and its result."""

    slots: tuple[int, ...]
    fingerprint: str
    result: Any


def _in(ranges: Iterable[tuple[int, int]], slot: int) -> bool:
    return any(lo <= slot < hi for lo, hi in ranges)


def _body(value: Any) -> str:
    try:
        return json.dumps(value, sort_keys=True, default=repr)
    except TypeError:  # dict keys that JSON cannot sort (only possible in process, not over HTTP)
        return repr(value)


def record_digest(key: object, record: Record) -> int:
    """Order-independent fingerprint of one record (summed for a checksum).

    Tombstones count too: a target that misses one would start the key again
    at version 1, and every later copy or change event would look old.
    """
    return stable_hash(f"{key!r}|{record.version}|{record.deleted}|{_body(record.value)}")


def index_terms(value: Any, field: str) -> tuple[Any, ...]:
    """The indexable term of ``value[field]`` as a 0- or 1-tuple.

    Only plain JSON scalars are indexed. A list or an object in an indexed
    field is stored with the row but cannot be looked up.
    """
    if isinstance(value, dict) and field in value and isinstance(value[field], (str, int, float, type(None))):
        return (value[field],)
    return ()


class ShardNode:
    """One shard server holding versioned records for the slot ranges it owns."""

    def __init__(
        self,
        name: str,
        num_slots: int = NUM_SLOTS,
        index_fields: Iterable[str] = (),
        latency_s: float = 0.001,
        dedup_capacity: int = 100_000,
    ) -> None:
        """Create an empty node. It owns nothing until it sees a map (:meth:`on_map`)."""
        self.name = name
        self.num_slots = num_slots
        self.latency_s = latency_s
        self.extra_latency_s = 0.0  # failure injection: a slow node
        self.down = False  # failure injection: a crashed node
        self.check_ownership = True  # False reproduces the stale-map lost update
        self.map_version = 0
        self.owned: list[tuple[int, int]] = []
        self.incoming: list[tuple[int, int]] = []  # receiving copies, not serving clients yet
        self.frozen: list[tuple[int, int]] = []
        self.handed_over: list[tuple[int, int]] = []  # being given away: no longer served here
        self.mirrors: list[Mirror] = []
        self.data: dict[object, Record] = {}
        self._by_slot: dict[int, set[object]] = {}
        self.index_fields = tuple(index_fields)
        self.local_index: dict[str, dict[object, set[object]]] = {f: {} for f in self.index_fields}
        self.outbox: list[ChangeEvent] = []  # events from offset ``outbox_start`` on
        self.outbox_start = 0
        self.emit_changes = False
        self._applied: OrderedDict[tuple[object, str], AppliedOp] = OrderedDict()
        self._dedup_capacity = dedup_capacity
        self.reads = self.writes = self.copies_in = self.mirror_failures = 0
        self._lock = threading.RLock()
        self._mirror_idle = threading.Condition(self._lock)

    # -- configuration ------------------------------------------------------------

    def on_map(self, shard_map: ShardMap) -> None:
        """Learn ownership from a newly published map (map-service subscription).

        Two publishes can reach the node in the wrong order; an older map is ignored.
        """
        with self._lock:
            if shard_map.version <= self.map_version:
                return
            self.owned = shard_map.ranges_of(self.name)
            self.map_version = shard_map.version

    def owns(self, slot: int) -> bool:
        """True if this node serves clients for ``slot``."""
        return _in(self.owned, slot) and not _in(self.handed_over, slot)

    def hand_over(self, lo: int, hi: int) -> None:
        """Stop serving ``[lo, hi)`` just before a map gives it to another node.

        Nodes learn a new map one after another. Without this step the new
        owner could accept a write while this node still answers reads with
        the old value.
        """
        with self._lock:
            self.handed_over.append((lo, hi))

    def end_hand_over(self, lo: int, hi: int) -> None:
        """Forget the hand-over: the new map is installed here, or publishing it failed."""
        with self._lock:
            self.handed_over.remove((lo, hi))

    def accept_incoming(self, lo: int, hi: int) -> None:
        """Start accepting copies for slots ``[lo, hi)`` (a migration target)."""
        with self._lock:
            self.incoming.append((lo, hi))

    def stop_incoming(self, lo: int, hi: int) -> None:
        """Stop accepting copies for ``[lo, hi)``."""
        with self._lock:
            if (lo, hi) in self.incoming:
                self.incoming.remove((lo, hi))

    def add_mirror(self, lo: int, hi: int, target: ShardNode) -> None:
        """Forward every write in ``[lo, hi)`` to ``target`` (dual writes)."""
        with self._lock:
            self.mirrors.append(Mirror(lo, hi, target))

    def remove_mirror(self, lo: int, hi: int) -> None:
        """Stop forwarding writes in ``[lo, hi)``; returns when copies on their way have arrived."""
        with self._lock:
            gone = [m for m in self.mirrors if (m.lo, m.hi) == (lo, hi)]
            self.mirrors = [m for m in self.mirrors if m not in gone]
            self._mirror_idle.wait_for(lambda: not any(m.in_flight for m in gone))

    def freeze(self, lo: int, hi: int) -> None:
        """Reject writes in ``[lo, hi)`` with :class:`ShardFrozen` (cutover).

        Returns when the copies of earlier writes have reached the mirror
        target, so a checksum taken after it is exact.
        """
        with self._lock:
            self.frozen.append((lo, hi))
            self._mirror_idle.wait_for(
                lambda: not any(m.in_flight for m in self.mirrors if m.lo < hi and lo < m.hi))

    def unfreeze(self, lo: int, hi: int) -> None:
        """Accept writes in ``[lo, hi)`` again."""
        with self._lock:
            if (lo, hi) in self.frozen:
                self.frozen.remove((lo, hi))

    @property
    def latency(self) -> float:
        """Modelled time for one call to this node, in seconds."""
        return self.latency_s + self.extra_latency_s

    # -- client operations --------------------------------------------------------

    def _check(self, key: object, write: bool) -> int:
        if self.down:
            raise ShardUnavailable(f"{self.name} is down")
        slot = slot_of(key, self.num_slots)
        if self.check_ownership and not self.owns(slot):
            raise WrongShard(self.name, key, slot, self.map_version)
        if write and _in(self.frozen, slot):
            raise ShardFrozen(f"slot {slot} on {self.name} is frozen for cutover")
        return slot

    def get(self, key: object) -> Record | None:
        """The live record for ``key`` or None."""
        with self._lock:
            self._check(key, write=False)
            self.reads += 1
            record = self.data.get(key)
            return None if record is None or record.deleted else record

    def put(self, key: object, value: Any, op_id: str | None = None) -> Record:
        """Write ``value``; returns the new record (version = previous + 1)."""
        fingerprint = "" if op_id is None else f"put:{stable_hash(_body(value))}"
        return self.mutate(key, lambda _old: value, op_id, fingerprint)

    def delete(self, key: object, op_id: str | None = None) -> bool:
        """Delete ``key`` (writes a tombstone). Returns True if it was live."""
        with self._writing() as copies:
            slot = self._check(key, write=True)
            seen = self._seen(key, op_id, "delete")
            if seen is not None:
                return seen.result
            old = self.data.get(key)
            existed = old is not None and not old.deleted
            if existed:
                self._commit(key, slot, old, Record(None, old.version + 1, deleted=True), copies)
            self._remember(key, op_id, (slot,), "delete", existed)
            return existed

    def mutate(self, key: object, fn: Callable[[Any], Any], op_id: str | None = None,
               fingerprint: str = "") -> Record:
        """Atomic read-modify-write on one key: ``new = fn(old_value_or_None)``.

        If ``fn`` raises, nothing changes. With an ``op_id`` the mutation is
        idempotent: a retry returns the first result and does not call ``fn``.
        ``fingerprint`` describes the body; the same id with another one is
        refused with :class:`OpIdReused`.
        """
        with self._writing() as copies:
            slot = self._check(key, write=True)
            seen = self._seen(key, op_id, fingerprint)
            if seen is not None:
                return seen.result
            old = self.data.get(key)
            live_old = None if old is None or old.deleted else old.value
            new = Record(fn(live_old), (old.version if old else 0) + 1)
            self._commit(key, slot, old, new, copies)
            self._remember(key, op_id, (slot,), fingerprint, new)
            return new

    def transact(self, keys: list[object], fn: Callable[[dict], dict], op_id: str | None = None,
                 fingerprint: str = "") -> dict:
        """Atomic multi-key read-modify-write; every key must be owned by this node.

        ``fn`` gets ``{key: value_or_None}`` and returns the new values. This is
        a local transaction: cheap and fully atomic, which is why choosing a
        shard key that co-locates related rows (hash tags) avoids most
        cross-shard transactions.
        """
        with self._writing() as copies:
            slots = tuple(self._check(k, write=True) for k in keys)
            scope = tuple(keys)
            seen = self._seen(scope, op_id, fingerprint)
            if seen is not None:
                return seen.result
            old = {k: self.data.get(k) for k in keys}
            current = {k: (None if r is None or r.deleted else r.value) for k, r in old.items()}
            new_values = fn(dict(current))
            result = {}
            for key, slot in zip(keys, slots):
                if key in new_values:
                    record = Record(new_values[key], (old[key].version if old[key] else 0) + 1)
                    self._commit(key, slot, old[key], record, copies)
                    result[key] = record
            self._remember(scope, op_id, slots, fingerprint, result)
            return result

    def _seen(self, scope: object, op_id: str | None, fingerprint: str) -> AppliedOp | None:
        """The remembered op, or None if this is a new one. An id belongs to one key (``scope``)."""
        op = None if op_id is None else self._applied.get((scope, op_id))
        if op is not None and op.fingerprint != fingerprint:
            raise OpIdReused(f"op id {op_id!r} was already used for {scope!r} with a different request")
        return op

    def _remember(self, scope: object, op_id: str | None, slots: tuple[int, ...], fingerprint: str,
                  result: Any) -> None:
        if op_id is not None:
            self._keep_op((scope, op_id), AppliedOp(slots, fingerprint, result))

    def _keep_op(self, op_key: tuple[object, str], op: AppliedOp) -> None:
        self._applied[op_key] = op
        while len(self._applied) > self._dedup_capacity:
            self._applied.popitem(last=False)

    @contextmanager
    def _writing(self) -> Iterator[list[tuple[Mirror, object, Record]]]:
        """Hold the lock for one write, then send its mirror copies without the lock."""
        copies: list[tuple[Mirror, object, Record]] = []
        try:
            with self._lock:
                yield copies
        finally:
            for mirror, key, record in copies:
                failed = True
                try:
                    mirror.target.apply(key, record)
                    failed = False
                except ShardError:
                    pass  # The copy diverges; verification will find and repair it.
                finally:
                    with self._lock:
                        mirror.in_flight -= 1
                        self.mirror_failures += failed
                        self._mirror_idle.notify_all()

    def _commit(self, key: object, slot: int, old: Record | None, new: Record,
                copies: list[tuple[Mirror, object, Record]]) -> None:
        self._store(key, slot, old, new)
        self.writes += 1
        if self.emit_changes:
            old_value = None if old is None or old.deleted else old.value
            self.outbox.append(ChangeEvent(self.name, key, new.version, old_value, None if new.deleted else new.value))
        for mirror in self.mirrors:
            if mirror.lo <= slot < mirror.hi:
                mirror.in_flight += 1
                copies.append((mirror, key, new))

    def _store(self, key: object, slot: int, old: Record | None, new: Record) -> None:
        self.data[key] = new
        self._by_slot.setdefault(slot, set()).add(key)
        if self.index_fields:
            self._reindex(key, None if old is None or old.deleted else old.value, None if new.deleted else new.value)

    def _reindex(self, key: object, old_value: Any, new_value: Any) -> None:
        for field in self.index_fields:
            index = self.local_index[field]
            for term in index_terms(old_value, field):
                bucket = index.get(term)
                if bucket is not None:
                    bucket.discard(key)
                    if not bucket:
                        del index[term]
            for term in index_terms(new_value, field):
                index.setdefault(term, set()).add(key)

    # -- replication / migration operations (no ownership check) --------------------

    def apply(self, key: object, record: Record) -> bool:
        """Install ``record`` only if it is newer than what is stored ("last version wins").

        Used by the backfill and by mirroring. Returns True if it was installed.
        """
        with self._lock:
            if self.down:
                raise ShardUnavailable(f"{self.name} is down")
            slot = slot_of(key, self.num_slots)
            if not (_in(self.incoming, slot) or _in(self.owned, slot)):
                raise WrongShard(self.name, key, slot, self.map_version)
            current = self.data.get(key)
            if current is not None and current.version >= record.version:
                return False
            self._store(key, slot, current, record)
            self.copies_in += 1
            return True

    def scan_range(
        self, lo: int, hi: int, after: tuple[int, str] | None = None, limit: int = 100
    ) -> list[tuple[tuple[int, str], object, Record]]:
        """Up to ``limit`` records (tombstones too) in ``[lo, hi)`` after the cursor.

        Records come in ``(slot, repr(key))`` order and each comes with its
        cursor value, so a copy job can stop anywhere and resume later.
        """
        with self._lock:
            if self.down:
                raise ShardUnavailable(f"{self.name} is down")
            out: list[tuple[tuple[int, str], object, Record]] = []
            start = lo if after is None else after[0]
            for slot in range(start, hi):
                keys = self._by_slot.get(slot)
                if not keys:
                    continue
                for text, key in sorted((repr(k), k) for k in keys):
                    cursor = (slot, text)
                    if after is not None and cursor <= after:
                        continue
                    out.append((cursor, key, self.data[key]))
                    if len(out) == limit:
                        return out
            return out

    def checksums(self, lo: int, hi: int) -> dict[int, tuple[int, int]]:
        """Per-slot ``(live_count, digest)`` over ``[lo, hi)``; empty slots are omitted.

        The digest covers tombstones as well (see :func:`record_digest`). The
        lock is held for the whole call, so callers ask for a few slots at a time.
        """
        with self._lock:
            if self.down:
                raise ShardUnavailable(f"{self.name} is down")
            out: dict[int, tuple[int, int]] = {}
            for slot in range(lo, hi):
                count = digest = 0
                keys = self._by_slot.get(slot, ())
                for key in keys:
                    record = self.data[key]
                    count += not record.deleted
                    digest = (digest + record_digest(key, record)) % HASH_SPACE
                if keys:
                    out[slot] = (count, digest)
            return out

    def drop_range(self, lo: int, hi: int) -> int:
        """Delete every copy in ``[lo, hi)`` (cleanup or rollback). Returns live records dropped.

        Slots this node owns are skipped: a job may only clean up copies.
        """
        with self._lock:
            dropped = 0
            for slot in range(lo, hi):
                if _in(self.owned, slot):
                    continue
                for key in self._by_slot.pop(slot, set()):
                    record = self.data.pop(key)
                    if not record.deleted:
                        dropped += 1
                        if self.index_fields:
                            self._reindex(key, record.value, None)
            return dropped

    def ops_in(self, lo: int, hi: int) -> dict[tuple[object, str], AppliedOp]:
        """Remembered op ids of writes that touched ``[lo, hi)``, oldest first."""
        with self._lock:
            return {k: op for k, op in self._applied.items() if any(lo <= s < hi for s in op.slots)}

    def learn_ops(self, ops: dict[tuple[object, str], AppliedOp]) -> None:
        """Take over op ids from the previous owner, so a retry after a move is still a repeat."""
        with self._lock:
            for op_key, op in ops.items():
                self._keep_op(op_key, op)

    # -- change events ---------------------------------------------------------------------

    def changes_written(self) -> int:
        """Events emitted since the start, drained ones included."""
        with self._lock:
            return self.outbox_start + len(self.outbox)

    def changes_from(self, offset: int, limit: int | None = None) -> list[ChangeEvent]:
        """Up to ``limit`` events starting at ``offset`` (counted since the start)."""
        with self._lock:
            first = max(0, offset - self.outbox_start)
            return self.outbox[first:] if limit is None else self.outbox[first : first + limit]

    def drop_changes_before(self, offset: int) -> None:
        """Forget events the consumer has applied, so the outbox does not grow for ever."""
        with self._lock:
            drop = min(max(0, offset - self.outbox_start), len(self.outbox))
            del self.outbox[:drop]
            self.outbox_start += drop

    # -- queries --------------------------------------------------------------------------

    def query(self, map_version: int, fn: Callable[[ShardNode], Any]) -> Any:
        """Run a read-only ``fn(self)`` if this node is at exactly ``map_version``.

        A fan-out query picks its shards from one map. If this node already has
        another version, or is handing a range over, rows could be missing
        without anybody noticing, so it refuses with :class:`StaleShardMap`.
        """
        with self._lock:
            if self.down:
                raise ShardUnavailable(f"{self.name} is down")
            if self.map_version != map_version or self.handed_over:
                raise StaleShardMap(f"{self.name} is at map v{self.map_version}, the query was planned with "
                                    f"v{map_version}")
            return fn(self)

    def live_items(self) -> list[tuple[object, Any]]:
        """Live ``(key, value)`` pairs in slots this node owns (copies in transit excluded)."""
        with self._lock:
            return sorted(
                ((k, r.value) for k, r in self.data.items() if not r.deleted and self.owns(slot_of(k, self.num_slots))),
                key=lambda kv: repr(kv[0]),
            )

    def find(self, field: str, term: Any) -> list[tuple[object, Any]]:
        """Owned records whose ``value[field] == term`` (local index if there is one, else a scan)."""
        with self._lock:
            if self.down:
                raise ShardUnavailable(f"{self.name} is down")
            if field in self.local_index:
                keys = self.local_index[field].get(term, set())
                hits = [(k, self.data[k].value) for k in keys if self.owns(slot_of(k, self.num_slots))]
                return sorted(hits, key=lambda kv: repr(kv[0]))
            return [(k, v) for k, v in self.live_items() if isinstance(v, dict) and v.get(field) == term]

    def live_count(self) -> int:
        """Live records in owned slots."""
        with self._lock:
            return sum(
                1 for k, r in self.data.items() if not r.deleted and self.owns(slot_of(k, self.num_slots))
            )
