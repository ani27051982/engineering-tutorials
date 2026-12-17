"""Saga (orchestration): a multi-step business transaction without a global lock.

Each step has an action and a compensation. The orchestrator runs actions in
order. If one fails, it runs the compensations of the steps that already
succeeded, newest first, so the system ends in a consistent state again.
The failed step itself is not compensated: it is assumed to have had no effect.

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
                log.append(f"undo_failed:{step.name}")
                status = SagaStatus.COMPENSATION_FAILED
        return status
