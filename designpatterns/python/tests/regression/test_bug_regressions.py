"""Named regressions: each test guards against one easy-to-reintroduce bug.

The test name states the bug. If one of these fails, read its docstring
before "fixing" the test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from behavioral.command import AppendCommand, CommandHistory, DeleteCommand, TextEditor
from behavioral.observer import CallbackSubscriber, EventBus
from creational.builder import HttpRequestBuilder
from creational.prototype import Document, PrototypeRegistry, Section
from microservices.apigateway import REQUEST_ID_HEADER, ApiGateway, Request, Response, Router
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


def test_failed_undo_or_redo_keeps_the_command_in_the_history() -> None:
    """Bug: popping the command before running it lost the command when ``undo`` raised."""
    editor, history = TextEditor(), CommandHistory()

    class Flaky:
        broken = False

        def execute(self) -> None:
            self._fail_if_broken()
            editor.insert_at_end("B")

        def undo(self) -> None:
            self._fail_if_broken()
            editor.delete_from_end(1)

        def _fail_if_broken(self) -> None:
            if self.broken:
                raise OSError("disk full")

    flaky = Flaky()
    history.execute(AppendCommand(editor, "A"))
    history.execute(flaky)

    flaky.broken = True
    with pytest.raises(OSError):
        history.undo()
    assert not history.can_redo()
    flaky.broken = False
    history.undo()
    assert editor.text == "A"

    flaky.broken = True
    with pytest.raises(OSError):
        history.redo()
    assert history.can_redo()
    flaky.broken = False
    history.redo()
    assert editor.text == "AB"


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


def _down() -> None:
    raise ValueError("down")


def test_circuit_ignores_the_late_outcome_of_a_call_from_an_earlier_state() -> None:
    """Bug: a slow call that started before the breaker opened closed it again when it returned."""
    clock = FakeClock()
    breaker = CircuitBreaker(1, 100, clock)

    def slow_success() -> None:
        with pytest.raises(ValueError):
            breaker.call(_down)  # another caller fails meanwhile: OPEN at t=0

    breaker.call(slow_success)
    assert breaker.state is BreakerState.OPEN


def test_circuit_late_failure_does_not_restart_the_reset_timeout() -> None:
    """Bug: every late failure moved ``opened_at``, so slow calls kept the breaker open."""
    clock = FakeClock()
    breaker = CircuitBreaker(1, 100, clock)

    def slow_failure() -> None:
        with pytest.raises(ValueError):
            breaker.call(_down)  # OPEN at t=0
        clock.advance(60)
        _down()

    with pytest.raises(ValueError):
        breaker.call(slow_failure)
    clock.advance(40)  # 100 ms after the breaker opened
    assert breaker.call(lambda: "ok") == "ok"


def test_circuit_trial_ended_by_a_base_exception_does_not_block_the_breaker_forever() -> None:
    """Bug: ``except Exception`` missed KeyboardInterrupt, so the trial never counted as finished."""
    clock = FakeClock()
    breaker = CircuitBreaker(1, 100, clock)
    with pytest.raises(ValueError):
        breaker.call(_down)
    clock.advance(100)

    def interrupted() -> None:
        raise KeyboardInterrupt

    with pytest.raises(KeyboardInterrupt):
        breaker.call(interrupted)
    clock.advance(100)
    assert breaker.call(lambda: "ok") == "ok"


def test_gateway_does_not_tell_clients_why_a_service_failed() -> None:
    """Bug: ``str(error)`` became the body, so a client could read host names out of a stack of errors."""
    gateway = ApiGateway(Router([("/", "orders")]))

    def orders(_request: Request) -> Response:
        raise ConnectionError("could not connect to orders-db.internal:5432")

    gateway.register_service("orders", orders)
    response = gateway.handle(Request("GET", "/"))
    assert (response.status, response.body) == (502, "service orders unavailable")


def test_gateway_response_has_one_request_id_even_if_the_service_sets_its_own() -> None:
    """Bug: a service that answered with ``x-request-id`` gave the response two ids."""
    gateway = ApiGateway(Router([("/", "any")]))
    gateway.register_service("any", lambda _request: Response(200, "", {"x-request-id": "other"}))
    assert gateway.handle(Request("GET", "/")).headers == {REQUEST_ID_HEADER: "req-1"}
