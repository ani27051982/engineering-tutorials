"""Unit tests for the Saga pattern (microservices/saga).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.saga import Saga, SagaStatus, SagaStep

pytestmark = pytest.mark.unit


def raise_error() -> None:
    raise RuntimeError("step failed")


def test_all_steps_succeed() -> None:
    ran: list[str] = []
    saga = Saga([SagaStep("a", lambda: ran.append("a")), SagaStep("b", lambda: ran.append("b"))])
    result = saga.run()
    assert result.status is SagaStatus.COMPLETED
    assert result.log == ["do:a", "do:b"]
    assert ran == ["a", "b"]
    assert result.error is None


def test_failure_compensates_completed_steps_in_reverse() -> None:
    undone: list[str] = []
    saga = Saga(
        [
            SagaStep("a", lambda: None, lambda: undone.append("a")),
            SagaStep("b", lambda: None, lambda: undone.append("b")),
            SagaStep("c", raise_error, lambda: undone.append("c")),
        ]
    )
    result = saga.run()
    assert result.status is SagaStatus.COMPENSATED
    assert result.log == ["do:a", "do:b", "fail:c", "undo:b", "undo:a"]
    assert undone == ["b", "a"]  # the failed step itself is not compensated
    assert isinstance(result.error, RuntimeError)


def test_steps_after_the_failure_never_run() -> None:
    ran: list[str] = []
    Saga([SagaStep("a", raise_error), SagaStep("b", lambda: ran.append("b"))]).run()
    assert ran == []


def test_failing_compensation_is_logged_and_others_still_run() -> None:
    undone: list[str] = []
    saga = Saga(
        [
            SagaStep("a", lambda: None, lambda: undone.append("a")),
            SagaStep("b", lambda: None, raise_error),
            SagaStep("c", raise_error),
        ]
    )
    result = saga.run()
    assert result.status is SagaStatus.COMPENSATION_FAILED
    assert result.log == ["do:a", "do:b", "fail:c", "undo_failed:b", "undo:a"]
    assert undone == ["a"]


def test_empty_saga_completes() -> None:
    assert Saga([]).run().status is SagaStatus.COMPLETED
