"""Unit tests for the Bulkhead pattern (microservices/bulkhead).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.bulkhead import Admission, Bulkhead, BulkheadFullError, BulkheadRegistry

pytestmark = pytest.mark.unit


def test_slots_then_queue_then_rejection() -> None:
    bulkhead = Bulkhead("payments", max_concurrent=2, max_queue=1)
    assert [bulkhead.acquire(i) for i in ("a", "b", "c", "d")] == [
        Admission.ACTIVE, Admission.ACTIVE, Admission.QUEUED, Admission.REJECTED,
    ]
    assert (bulkhead.active_count, bulkhead.queued_count, bulkhead.rejected_count) == (2, 1, 1)
    assert bulkhead.is_saturated


def test_release_promotes_the_oldest_queued_call() -> None:
    bulkhead = Bulkhead("payments", 1, 3)
    for call_id in ("a", "b", "c"):
        bulkhead.acquire(call_id)
    assert bulkhead.release("a") == "b"
    assert bulkhead.release("b") == "c"
    assert bulkhead.release("c") is None
    assert (bulkhead.active_count, bulkhead.queued_count, bulkhead.is_saturated) == (0, 0, False)


def test_execute_runs_in_a_slot_and_always_releases_it() -> None:
    bulkhead = Bulkhead("catalog", 1, 0)
    assert bulkhead.execute(lambda: bulkhead.active_count) == 1

    def boom() -> None:
        raise RuntimeError("boom")

    with pytest.raises(RuntimeError):
        bulkhead.execute(boom)
    assert bulkhead.active_count == 0


def test_execute_rejects_when_full_without_running_and_without_queueing() -> None:
    bulkhead = Bulkhead("payments", 1, 5)
    bulkhead.acquire("slow-call")
    ran: list[int] = []
    with pytest.raises(BulkheadFullError) as info:
        bulkhead.execute(lambda: ran.append(1))
    assert info.value.bulkhead == "payments"
    assert info.value.http_status == 503
    assert ran == []
    assert (bulkhead.queued_count, bulkhead.rejected_count) == (0, 1)


def test_registry_isolates_dependencies() -> None:
    registry = BulkheadRegistry()
    payments = registry.register("payments", 1, 0)
    catalog = registry.register("catalog", 1, 0)
    payments.acquire("p1")
    assert payments.acquire("p2") is Admission.REJECTED
    assert catalog.acquire("c1") is Admission.ACTIVE
    assert registry.get("payments") is payments
    assert registry.names() == ["catalog", "payments"]


@pytest.mark.parametrize(("max_concurrent", "max_queue"), [(0, 1), (1, -1)])
def test_invalid_limits(max_concurrent: int, max_queue: int) -> None:
    with pytest.raises(ValueError):
        Bulkhead("x", max_concurrent, max_queue)


def test_duplicate_ids_and_bad_releases_fail() -> None:
    bulkhead = Bulkhead("payments", 1, 1)
    bulkhead.acquire("a")
    bulkhead.acquire("b")
    with pytest.raises(ValueError):
        bulkhead.acquire("a")
    with pytest.raises(ValueError):
        bulkhead.acquire("b")
    with pytest.raises(ValueError):
        bulkhead.release("b")  # queued, not active
    with pytest.raises(ValueError):
        bulkhead.release("nobody")


def test_registry_errors() -> None:
    registry = BulkheadRegistry()
    registry.register("payments", 1, 0)
    with pytest.raises(ValueError):
        registry.register("payments", 2, 0)
    with pytest.raises(KeyError):
        registry.get("shipping")
