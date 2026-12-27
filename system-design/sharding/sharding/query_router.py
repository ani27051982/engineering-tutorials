"""The query router: the request path in front of the shards.

Clients talk to a :class:`QueryRouter` (``mongos`` in MongoDB, VTGate in
Vitess, a smart Redis Cluster client). It caches the versioned shard map and,
for every request:

1. picks the shard from its cached map;
2. on :class:`~sharding.node.WrongShard` (its map is stale because a range
   moved) fetches the current map and tries again, at most ``max_redirects``
   times, so a request never loops forever between two confused shards. If the
   fresh map names the same shard, that shard has not seen its new map yet, and
   the router waits a short backoff first;
3. on :class:`~sharding.node.ShardFrozen` (a cutover is in progress) waits a
   jittered exponential backoff on the injected clock and retries. Full jitter
   (a random wait between 0 and the cap) spreads the retries of thousands of
   clients so they do not all come back in the same millisecond (a retry storm);
4. on :class:`~sharding.node.ShardUnavailable` looks at the current map once,
   because a dead shard cannot say that the range has moved away from it. If
   the map did not change it fails fast: there is no other copy in this
   lesson, and retrying a dead shard only adds load.

A write may carry an ``op_id`` (the client's idempotency key), so a write that
the client retries is applied once even if the first attempt's reply was lost.
Without one, a second call is a second write. The request id is only for the
logs and is never used as an op id: clients and proxies put one trace id on
many different requests. The router's own retries need no op id, because both
answers it retries on mean that nothing was written.

Every request increments ``sharding_requests_total{op,outcome}``, observes
``sharding_request_latency_seconds`` and, when it fails, writes a structured
log line with the request id.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import random
from collections.abc import Callable
from dataclasses import dataclass
from typing import Any

from sharding.clock import SystemClock
from sharding.metrics import Registry, log_event
from sharding.node import OpIdReused, Record, ShardFrozen, ShardNode, ShardUnavailable, WrongShard
from sharding.shard_map import ShardMap, ShardMapService


@dataclass(frozen=True)
class RetryPolicy:
    """Exponential backoff with full jitter: wait ``uniform(0, min(cap, base * 2**attempt))``."""

    max_attempts: int = 6
    base_s: float = 0.004
    cap_s: float = 0.1

    def backoff(self, attempt: int, rng: random.Random) -> float:
        """Seconds to wait before retry number ``attempt`` (1 for the first retry)."""
        return rng.uniform(0.0, min(self.cap_s, self.base_s * 2**attempt))


class RequestFailed(Exception):
    """A request could not be completed; ``reason`` is a short machine-readable code."""

    def __init__(self, reason: str, request_id: str, detail: str = "") -> None:
        super().__init__(f"{reason}: {detail}" if detail else reason)
        self.reason, self.request_id = reason, request_id


class CrossShard(Exception):
    """A single-shard operation was asked to touch keys on several shards."""


class QueryRouter:
    """Routes key operations to shard nodes using a cached, versioned shard map."""

    def __init__(
        self,
        map_service: ShardMapService,
        nodes: dict[str, ShardNode],
        *,
        name: str = "router",
        metrics: Registry | None = None,
        clock=None,
        rng: random.Random | None = None,
        retry: RetryPolicy = RetryPolicy(),
        max_redirects: int = 3,
    ) -> None:
        """Create a router; it fetches the map once now and again only when told it is stale."""
        self.map_service = map_service
        self.nodes = nodes
        self.name = name
        self.clock = clock or SystemClock()
        self.rng = rng or random.Random(0)
        self.retry = retry
        self.max_redirects = max_redirects
        self.metrics = metrics or Registry()
        self._ids = itertools.count(1)
        self.last_hops: list[str] = []  # nodes (and "map") touched by the last request
        m = self.metrics
        self._requests = m.counter("sharding_requests_total", "Requests by operation and outcome.", ("op", "outcome"))
        self._shard_calls = m.counter("sharding_shard_requests_total", "Calls sent to each shard, retries included.",
                                      ("shard",))
        self._redirects = m.counter("sharding_wrong_shard_total", "WrongShard answers (stale map) per router.", ("router",))
        self._refreshes = m.counter("sharding_map_refreshes_total", "Shard map fetches per router.", ("router",))
        self._frozen = m.counter("sharding_frozen_retries_total", "Retries after ShardFrozen during cutover.", ("router",))
        self._latency = m.histogram("sharding_request_latency_seconds", "Router request latency.")
        self._map_version = m.gauge("sharding_router_map_version", "Shard map version cached by each router.", ("router",))
        self.map: ShardMap = map_service.get()
        self._map_version.set(self.map.version, router=self.name)

    def refresh(self) -> ShardMap:
        """Fetch the current map from the map service (a slow fetch never replaces a newer map)."""
        fetched = self.map_service.get()
        if fetched.version > self.map.version:
            self.map = fetched
        self._refreshes.inc(router=self.name)
        self._map_version.set(self.map.version, router=self.name)
        self.last_hops.append("map")
        return self.map

    def new_request_id(self) -> str:
        """A per-router sequential id (``router-17``) for log lines; the HTTP layer may pass its own."""
        return f"{self.name}-{next(self._ids)}"

    # -- operations ---------------------------------------------------------------

    def get(self, key: object, request_id: str | None = None) -> Record | None:
        """The live record for ``key`` or None."""
        return self._route("get", key, lambda node: node.get(key), request_id)

    def put(self, key: object, value: Any, request_id: str | None = None, op_id: str | None = None) -> Record:
        """Write ``value``; an ``op_id`` makes a client's retry idempotent."""
        return self._route("put", key, lambda node: node.put(key, value, op_id), request_id)

    def delete(self, key: object, request_id: str | None = None, op_id: str | None = None) -> bool:
        """Delete ``key``; True if it existed. ``op_id`` as for :meth:`put`."""
        return self._route("delete", key, lambda node: node.delete(key, op_id), request_id)

    def mutate(self, key: object, fn: Callable[[Any], Any], op_id: str, request_id: str | None = None,
               fingerprint: str = "") -> Record:
        """Atomic read-modify-write on one key, idempotent by ``op_id`` (used by sagas)."""
        return self._route("mutate", key, lambda node: node.mutate(key, fn, op_id, fingerprint), request_id)

    def transact(self, keys: list[object], fn: Callable[[dict], dict], op_id: str, request_id: str | None = None,
                 fingerprint: str = "") -> dict:
        """Atomic multi-key update when every key lives on one shard; :class:`CrossShard` otherwise."""
        def one_shard() -> str:
            shards = {self.map.shard_for(k) for k in keys}
            if len(shards) != 1:
                raise CrossShard(f"keys span shards {sorted(shards)}; use a saga or co-locate them with a hash tag")
            return shards.pop()

        try:
            one_shard()
        except CrossShard:
            self.refresh()  # the cached map may be old: a move can bring keys together
        # The loop asks again after each refresh: a move can also part them.
        return self._route("transact", keys[0], lambda node: node.transact(keys, fn, op_id, fingerprint),
                           request_id, one_shard)

    def owner(self, key: object) -> str:
        """The shard this router would send ``key`` to right now."""
        return self.map.shard_for(key)

    # -- the routing loop -------------------------------------------------------------

    def _route(self, op: str, key: object, call: Callable[[ShardNode], Any], request_id: str | None,
               pick: Callable[[], str] | None = None) -> Any:
        rid = request_id or self.new_request_id()
        start = self.clock.now()
        self.last_hops = []
        redirects = attempts = 0
        while True:
            shard = pick() if pick else self.map.shard_for(key)
            self.last_hops.append(shard)
            self._shard_calls.inc(shard=shard)
            try:
                result = call(self.nodes[shard])
            except WrongShard as err:
                redirects += 1
                self._redirects.inc(router=self.name)
                if redirects > self.max_redirects:
                    self._fail(op, "too_many_redirects", rid, key, start, str(err))
                if self.refresh().shard_for(key) == shard:  # the map is right, the shard has not learned it yet
                    self.clock.sleep(self.retry.backoff(redirects, self.rng))
                continue
            except ShardFrozen as err:
                attempts += 1
                if attempts >= self.retry.max_attempts:
                    self._fail(op, "frozen", rid, key, start, str(err))
                self._frozen.inc(router=self.name)
                self.clock.sleep(self.retry.backoff(attempts, self.rng))
                continue
            except ShardUnavailable as err:
                known = self.map.version
                if self.refresh().version > known:
                    continue
                self._fail(op, "unavailable", rid, key, start, str(err))
            except OpIdReused as err:
                self._fail(op, "op_id_reused", rid, key, start, str(err))
            self._requests.inc(op=op, outcome="ok")
            self._latency.observe(self.clock.now() - start)
            return result

    def _fail(self, op: str, reason: str, rid: str, key: object, start: float, detail: str) -> None:
        self._requests.inc(op=op, outcome=reason)
        self._latency.observe(self.clock.now() - start)
        log_event("request_failed", rid, router=self.name, op=op, key=repr(key), reason=reason, detail=detail)
        raise RequestFailed(reason, rid, detail)
