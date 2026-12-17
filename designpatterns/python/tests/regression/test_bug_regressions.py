"""Named regressions: each test guards against one easy-to-reintroduce bug.

The test name states the bug. If one of these fails, read its docstring
before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.command import CommandHistory, DeleteCommand, TextEditor
from behavioral.observer import CallbackSubscriber, EventBus
from creational.builder import HttpRequestBuilder
from creational.prototype import Document, PrototypeRegistry, Section
from microservices.apigateway import Router
from microservices.circuitbreaker import BreakerState, CircuitBreaker, CircuitOpenError
from microservices.outbox import InMemoryStore, OrderService, OutboxEvent, OutboxRelay
from microservices.retry import RetryExhaustedError, RetryPolicy
from tests.helpers import FakeClock

pytestmark = pytest.mark.regression


def test_gateway_prefix_must_not_match_inside_a_path_segment() -> None:
    """Bug: using ``path.startswith(prefix)`` sends ``/usersx`` to the user service."""
    router = Router([("/users", "user-service")])
    assert router.resolve("/usersx") is None
    assert router.resolve("/users/1") == "user-service"


def test_observer_unsubscribe_during_publish_does_not_skip_next_subscriber() -> None:
    """Bug: iterating the live list while a handler unsubscribes itself skips the next one."""
    bus, log = EventBus(), list[str]()

    def handle_once(_topic: str, message: Any) -> None:
        log.append(f"once:{message}")
        bus.unsubscribe(once, "t")  # unsubscribes itself mid-publish

    once = CallbackSubscriber("once", handle_once)
    bus.subscribe(once, "t")
    bus.subscribe(CallbackSubscriber("always", lambda _t, m: log.append(f"always:{m}")), "t")
    bus.publish("t", 1)
    bus.publish("t", 2)
    assert log == ["once:1", "always:1", "always:2"]


def test_delete_undo_restores_only_the_characters_actually_removed() -> None:
    """Bug: undo re-inserting ``count`` characters instead of the removed text."""
    editor, history = TextEditor("ab"), CommandHistory()
    history.execute(DeleteCommand(editor, 5))
    history.undo()
    assert editor.text == "ab"


def test_redo_after_undo_of_delete_removes_the_same_text_again() -> None:
    """Bug: a reused command object keeping stale state from its first execution."""
    editor, history = TextEditor("hello"), CommandHistory()
    history.execute(DeleteCommand(editor, 2))
    history.undo()
    history.redo()
    history.undo()
    assert editor.text == "hello"


def test_circuit_half_open_failure_restarts_the_reset_timeout() -> None:
    """Bug: keeping the original ``opened_at`` lets traffic through right after a failed trial."""
    clock = FakeClock()
    breaker = CircuitBreaker(1, 100, clock)
    with pytest.raises(RuntimeError):
        breaker.call(_fail)
    clock.now = 150  # past the timeout: trial allowed, and it fails
    with pytest.raises(RuntimeError):
        breaker.call(_fail)
    clock.now = 200  # 200 - 0 >= 100 but 200 - 150 < 100: must still be OPEN
    calls: list[int] = []
    with pytest.raises(CircuitOpenError):
        breaker.call(lambda: calls.append(1))
    assert calls == []
    assert breaker.state is BreakerState.OPEN


def test_retry_never_sleeps_after_the_final_attempt() -> None:
    """Bug: sleeping before checking whether attempts are exhausted wastes a full delay."""
    slept: list[int] = []
    policy = RetryPolicy(max_attempts=3, base_delay_ms=10, multiplier=2, max_delay_ms=1000, sleeper=slept.append)
    with pytest.raises(RetryExhaustedError):
        policy.execute(_fail)
    assert slept == [10, 20]


def test_prototype_clone_does_not_share_nested_lists() -> None:
    """Bug: ``copy.copy`` (shallow) in ``clone`` makes every clone share sections."""
    registry = PrototypeRegistry()
    registry.register("t", Document("T", sections=[Section("S", ["p1"])]))
    registry.create("t").sections[0].paragraphs.append("leak")
    assert registry.create("t").sections[0].paragraphs == ["p1"]


def test_builder_reuse_does_not_mutate_already_built_request() -> None:
    """Bug: passing the builder's own dict into the request instead of a copy."""
    builder = HttpRequestBuilder().url("https://example.com").query_param("a", "1")
    first = builder.build()
    builder.query_param("b", "2")
    assert dict(first.query_params) == {"a": "1"}


def test_outbox_relay_stops_at_first_failure_to_preserve_order() -> None:
    """Bug: skipping a failed event and publishing later ones delivers out of order."""
    store = InMemoryStore()
    service = OrderService(store)
    for order_id in ("o1", "o2", "o3"):
        service.place_order(order_id, "ann", 100)
    published: list[str] = []
    failed: set[str] = set()

    def publish(event: OutboxEvent) -> None:
        if event.event_id == "evt-2" and "evt-2" not in failed:
            failed.add("evt-2")
            raise ConnectionError("blip")
        published.append(event.event_id)

    relay = OutboxRelay(store, publish)
    relay.run_once()
    relay.run_once()
    assert published == ["evt-1", "evt-2", "evt-3"]


def _fail() -> Any:
    raise RuntimeError("backend failure")
