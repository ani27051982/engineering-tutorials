"""Integration: the background recovery worker finishes abandoned requests on its own.

Author: Animesh Kumar Dubey
"""

import time

import pytest

from idempotency import Crash, SystemClock, TransferService

pytestmark = pytest.mark.integration

BODY = {"from_account": "acc-1", "to": "ext-1", "amount": 700, "currency": "USD"}


def test_worker_thread_completes_crashed_transfers_without_any_retry():
    crashed = []

    def fault(point):
        if len(crashed) < 3 and point in ("before_rail_call", "before_rail_sent", "before_finished"):
            crashed.append(point)
            raise Crash(point)

    service = TransferService(clock=SystemClock(), lease_ms=50, fault=fault)
    service.put_account("acme", "acc-1", 10_000)
    for key in ("a", "b", "c"):
        with pytest.raises(Crash):
            service.submit("acme", key, BODY)
    service.fault = None
    stop = service.start_workers(interval_s=0.02)
    try:
        deadline = time.monotonic() + 10
        while service.m_recovered.total() < 3 and time.monotonic() < deadline:
            time.sleep(0.01)
    finally:
        stop.set()
    assert service.m_recovered.total() == 3
    assert len(service.rail.movements) == 3 and service.get_account("acme", "acc-1").balance == 10_000 - 3 * 700
    assert all(service.submit("acme", k, BODY).replayed for k in ("a", "b", "c"))
