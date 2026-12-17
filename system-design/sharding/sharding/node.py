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
  means a router with an old map cannot forget it.
* **Freeze.** During cutover the moving range rejects writes with the
  retryable :class:`ShardFrozen` for a few milliseconds.
* **Idempotency.** Mutations may carry an ``op_id``; a retried op returns the
  first result instead of applying twice.
* **Change events and a local secondary index** for :mod:`sharding.indexes`.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import json
import threading
from collections import OrderedDict
from collections.abc import Callable, Iterable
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


def _in(ranges: Iterable[tuple[int, int]], slot: int) -> bool:
    return any(lo <= slot < hi for lo, hi in ranges)


def record_digest(key: object, record: Record) -> int:
    """Order-independent fingerprint of one live record (summed for a checksum)."""
    body = json.dumps(record.value, sort_keys=True, default=repr)
    return stable_hash(f"{key!r}|{record.version}|{body}")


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
        self.mirrors: list[tuple[int, int, ShardNode]] = []
        self.data: dict[object, Record] = {}
        self._by_slot: dict[int, set[object]] = {}
        self.index_fields = tuple(index_fields)
        self.local_index: dict[str, dict[object, set[object]]] = {f: {} for f in self.index_fields}
        self.outbox: list[ChangeEvent] = []
        self.emit_changes = False
        self._applied: OrderedDict[str, Any] = OrderedDict()
        self._dedup_capacity = dedup_capacity
        self.reads = self.writes = self.copies_in = self.mirror_failures = 0
        self._lock = threading.RLock()

    # -- configuration ------------------------------------------------------------

    def on_map(self, shard_map: ShardMap) -> None:
        """Learn ownership from a newly published map (map-service subscription)."""
        with self._lock:
            self.owned = shard_map.ranges_of(self.name)
            self.map_version = shard_map.version

    def owns(self, slot: int) -> bool:
        """True if this node serves clients for ``slot``."""
        return _in(self.owned, slot)

    def accept_incoming(self, lo: int, hi: int) -> None:
        """Start accepting copies for slots ``[lo, hi)`` (a migration target)."""
        with self._lock:
            self.incoming.append((lo, hi))

    def stop_incoming(self, lo: int, hi: int) -> None:
        """Stop accepting copies for ``[lo, hi)``."""
        with self._lock:
            self.incoming = [r for r in self.incoming if r != (lo, hi)]

    def add_mirror(self, lo: int, hi: int, target: ShardNode) -> None:
        """Forward every write in ``[lo, hi)`` to ``target`` (dual writes)."""
        with self._lock:
            self.mirrors.append((lo, hi, target))

    def remove_mirror(self, lo: int, hi: int) -> None:
        """Stop forwarding writes in ``[lo, hi)``."""
        with self._lock:
            self.mirrors = [m for m in self.mirrors if (m[0], m[1]) != (lo, hi)]

    def freeze(self, lo: int, hi: int) -> None:
        """Reject writes in ``[lo, hi)`` with :class:`ShardFrozen` (cutover)."""
        with self._lock:
            self.frozen.append((lo, hi))

    def unfreeze(self, lo: int, hi: int) -> None:
        """Accept writes in ``[lo, hi)`` again."""
        with self._lock:
            self.frozen = [r for r in self.frozen if r != (lo, hi)]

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
        return self.mutate(key, lambda _old: value, op_id)

    def delete(self, key: object, op_id: str | None = None) -> bool:
        """Delete ``key`` (writes a tombstone). Returns True if it was live."""
        with self._lock:
            slot = self._check(key, write=True)
            if op_id is not None and op_id in self._applied:
                return self._applied[op_id]
            old = self.data.get(key)
            existed = old is not None and not old.deleted
            if existed:
                self._commit(key, slot, old, Record(None, old.version + 1, deleted=True))
            self._remember(op_id, existed)
            return existed

    def mutate(self, key: object, fn: Callable[[Any], Any], op_id: str | None = None) -> Record:
        """Atomic read-modify-write on one key: ``new = fn(old_value_or_None)``.

        If ``fn`` raises, nothing changes. With an ``op_id`` the mutation is
        idempotent: a retry returns the first result and does not call ``fn``.
        """
        with self._lock:
            slot = self._check(key, write=True)
            if op_id is not None and op_id in self._applied:
                return self._applied[op_id]
            old = self.data.get(key)
            live_old = None if old is None or old.deleted else old.value
            new = Record(fn(live_old), (old.version if old else 0) + 1)
            self._commit(key, slot, old, new)
            self._remember(op_id, new)
            return new

    def transact(self, keys: list[object], fn: Callable[[dict], dict], op_id: str | None = None) -> dict:
        """Atomic multi-key read-modify-write; every key must be owned by this node.

        ``fn`` gets ``{key: value_or_None}`` and returns the new values. This is
        a local transaction: cheap and fully atomic, which is why choosing a
        shard key that co-locates related rows (hash tags) avoids most
        cross-shard transactions.
        """
        with self._lock:
            slots = [self._check(k, write=True) for k in keys]
            if op_id is not None and op_id in self._applied:
                return self._applied[op_id]
            old = {k: self.data.get(k) for k in keys}
            current = {k: (None if r is None or r.deleted else r.value) for k, r in old.items()}
            new_values = fn(dict(current))
            result = {}
            for key, slot in zip(keys, slots):
                if key in new_values:
                    record = Record(new_values[key], (old[key].version if old[key] else 0) + 1)
                    self._commit(key, slot, old[key], record)
                    result[key] = record
            self._remember(op_id, result)
            return result

    def _remember(self, op_id: str | None, result: Any) -> None:
        if op_id is None:
            return
        self._applied[op_id] = result
        while len(self._applied) > self._dedup_capacity:
            self._applied.popitem(last=False)

    def _commit(self, key: object, slot: int, old: Record | None, new: Record) -> None:
        self._store(key, slot, old, new)
        self.writes += 1
        if self.emit_changes:
            old_value = None if old is None or old.deleted else old.value
            self.outbox.append(ChangeEvent(self.name, key, new.version, old_value, None if new.deleted else new.value))
        for lo, hi, target in self.mirrors:
            if lo <= slot < hi:
                try:
                    target.apply(key, new)
                except ShardUnavailable:
                    # The copy diverges; verification will find and repair it.
                    self.mirror_failures += 1

    def _store(self, key: object, slot: int, old: Record | None, new: Record) -> None:
        self.data[key] = new
        self._by_slot.setdefault(slot, set()).add(key)
        if self.index_fields:
            self._reindex(key, None if old is None or old.deleted else old.value, None if new.deleted else new.value)

    def _reindex(self, key: object, old_value: Any, new_value: Any) -> None:
        for field in self.index_fields:
            index = self.local_index[field]
            if isinstance(old_value, dict) and field in old_value:
                bucket = index.get(old_value[field])
                if bucket is not None:
                    bucket.discard(key)
                    if not bucket:
                        del index[old_value[field]]
            if isinstance(new_value, dict) and field in new_value:
                index.setdefault(new_value[field], set()).add(key)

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
        """Per-slot ``(live_count, digest)`` over ``[lo, hi)``; empty slots are omitted."""
        with self._lock:
            out: dict[int, tuple[int, int]] = {}
            for slot in range(lo, hi):
                count = digest = 0
                for key in self._by_slot.get(slot, ()):
                    record = self.data[key]
                    if not record.deleted:
                        count += 1
                        digest = (digest + record_digest(key, record)) % HASH_SPACE
                if count:
                    out[slot] = (count, digest)
            return out

    def drop_range(self, lo: int, hi: int) -> int:
        """Delete every record in ``[lo, hi)`` (cleanup or rollback). Returns live records dropped."""
        with self._lock:
            dropped = 0
            for slot in range(lo, hi):
                for key in self._by_slot.pop(slot, set()):
                    record = self.data.pop(key)
                    if not record.deleted:
                        dropped += 1
                        if self.index_fields:
                            self._reindex(key, record.value, None)
            return dropped

    # -- queries --------------------------------------------------------------------------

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
