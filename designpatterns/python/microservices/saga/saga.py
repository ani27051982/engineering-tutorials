"""Saga (orchestration): a multi-step business transaction without a global lock.

Each step has an action and a compensation. The orchestrator runs actions in
order. If one fails, it runs the compensations of the steps that already
succeeded, newest first, so the system ends in a consistent state again.
The failed step itself is not compensated: it is assumed to have had no effect.
So an action must raise only when it is sure of that; a timeout is not (see
"Common mistakes" in the README).

Log format (matches ``fixtures/regression/saga.json``): ``do:<step>`` for a
successful action, ``fail:<step>`` for the failing one, ``undo:<step>`` for each
compensation.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass, field
from enum import StrEnum


class SagaStatus(StrEnum):
    """Final outcome of a saga run."""

    COMPLETED = "COMPLETED"
    """Every step succeeded."""
    COMPENSATED = "COMPENSATED"
    """A step failed and every earlier step was undone."""
    COMPENSATION_FAILED = "COMPENSATION_FAILED"
    """A step failed and at least one compensation also failed: needs a human."""


@dataclass(frozen=True)
class SagaStep:
    """One step: ``action`` does the work, ``compensation`` semantically undoes it.

    Compensations should be idempotent, because in a real system they may be
    retried after a crash.
    """

    name: str
    action: Callable[[], None]
    compensation: Callable[[], None] = lambda: None


@dataclass
class SagaResult:
    """Outcome plus the ordered log of what happened."""

    status: SagaStatus
    log: list[str] = field(default_factory=list)
    error: Exception | None = None


class Saga:
    """Runs :class:`SagaStep` objects in order with backward recovery."""

    def __init__(self, steps: list[SagaStep]) -> None:
        """Create a saga from its steps (run in list order)."""
        self._steps = list(steps)

    def run(self) -> SagaResult:
        """Execute the saga. Never raises; the result says what happened."""
        log: list[str] = []
        completed: list[SagaStep] = []
        for step in self._steps:
            try:
                step.action()
            except Exception as error:  # noqa: BLE001 - any failure triggers recovery
                log.append(f"fail:{step.name}")
                status = self._compensate(completed, log)
                return SagaResult(status, log, error)
            log.append(f"do:{step.name}")
            completed.append(step)
        return SagaResult(SagaStatus.COMPLETED, log)

    @staticmethod
    def _compensate(completed: list[SagaStep], log: list[str]) -> SagaStatus:
        status = SagaStatus.COMPENSATED
        for step in reversed(completed):
            try:
                step.compensation()
                log.append(f"undo:{step.name}")
            except Exception:  # noqa: BLE001
                # Keep going: one stuck compensation must not stop the others.
                log.append(f"undo-failed:{step.name}")
                status = SagaStatus.COMPENSATION_FAILED
        return status


def main() -> None:
    """Demo: a three-step order saga that completes, compensates, and fails to compensate.

    The steps only append to an in-memory ledger, so every outcome is visible.

    Run from ``designpatterns/python``::

        python3 -m microservices.saga.saga
    """
    print("== Saga (orchestration) ==")
    ledger: list[str] = []

    def step(name: str, fail: bool = False, fail_undo: bool = False) -> SagaStep:
        def action() -> None:
            if fail:
                raise RuntimeError(f"{name} failed")
            ledger.append(f"+{name}")

        def compensation() -> None:
            if fail_undo:
                raise RuntimeError(f"cannot undo {name}")
            ledger.append(f"-{name}")

        return SagaStep(name, action, compensation)

    happy = Saga([step("reserve_stock"), step("charge_card"), step("ship")]).run()
    print(f"all steps succeed -> {happy.status}, log {happy.log}")
    ledger.clear()
    # Shipping fails: the completed steps are undone in reverse order (refund, then release stock).
    failed = Saga([step("reserve_stock"), step("charge_card"), step("ship", fail=True)]).run()
    print(f"ship fails -> {failed.status}, log {failed.log}, error {failed.error}")
    print(f"  ledger -> {ledger} (net effect: nothing)")
    ledger.clear()
    # One compensation fails: the others still run, and the status flags it for a human.
    stuck = Saga([step("reserve_stock"), step("charge_card", fail_undo=True), step("ship", fail=True)]).run()
    print(f"ship fails, refund fails -> {stuck.status}, log {stuck.log}")
    print(f"empty saga (edge case) -> {Saga([]).run().status}")


if __name__ == "__main__":
    main()
