"""Idempotency keys at production scale: one package per idea.

* :mod:`idempotency.service`: ``POST /transfers`` with keys, atomic phases, recovery points, leases, TTL
* :mod:`idempotency.cluster`, :mod:`idempotency.storage`: shards, slots, rebalancing, atomic transactions
* :mod:`idempotency.placement`: key with the account, on its own shard, or two-phase
* :mod:`idempotency.consistency`: why the claim must be a compare-and-set on the primary
* :mod:`idempotency.consumer`: consumer-side dedupe windows and conditional updates
* :mod:`idempotency.simulation`, :mod:`idempotency.loadtest`: ``make load-test``
* :mod:`idempotency.http_api`: the HTTP service of ``make run``, with ``/metrics``

Author: Animesh Kumar Dubey
"""

from idempotency.clock import FakeClock, SystemClock
from idempotency.cluster import Cluster, slot_of
from idempotency.fingerprint import canonical_json, fingerprint
from idempotency.rail import ExternalRail, RailResult, RailUnavailable
from idempotency.service import Crash, LeaseLost, Response, TransferService, ValidationError

__all__ = [
    "Cluster",
    "Crash",
    "ExternalRail",
    "FakeClock",
    "LeaseLost",
    "RailResult",
    "RailUnavailable",
    "Response",
    "SystemClock",
    "TransferService",
    "ValidationError",
    "canonical_json",
    "fingerprint",
    "slot_of",
]
