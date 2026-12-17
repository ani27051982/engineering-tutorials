"""Canary release: a new version gets a growing share of users and is rolled back on errors.

Users are split by :func:`stable_bucket` of their id: a user is on the canary
when their bucket is below the current percentage. Because the buckets never
change, a user keeps their version from request to request, and a user who
saw the canary at 5 % still sees it at 25 % (the canary group only grows).

The percentage moves through ``CANARY_STAGES`` (1, 5, 25, 50, 100) with
:meth:`CanaryRelease.promote`. Each stage starts fresh metrics; when the
canary's error rate in the stage exceeds ``threshold_per_mille`` (and at least
``min_requests`` were seen), the release rolls back to 0 % by itself. The
rate is compared in integers, ``errors * 1000 > threshold * requests``, so
there is no division and no rounding.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass
from enum import StrEnum

from microservices.apigateway import Handler, Request, Response
from microservices.canary.stable_hash import stable_bucket

CANARY_STAGES = (1, 5, 25, 50, 100)
STABLE = "stable"
CANARY = "canary"


class CanaryState(StrEnum):
    """Lifecycle of one release (values match the fixtures)."""

    PENDING = "PENDING"
    RUNNING = "RUNNING"
    COMPLETE = "COMPLETE"
    ROLLED_BACK = "ROLLED_BACK"


class CanaryError(ValueError):
    """Invalid settings, an unknown version, or a step the current state forbids."""


@dataclass(frozen=True)
class VersionMetrics:
    """Requests and failed requests (status >= 500 or a raised error)."""

    requests: int
    errors: int


class CanaryRelease:
    """Routes users between ``stable`` and ``canary`` and watches the canary."""

    def __init__(self, stable: Handler, canary: Handler, threshold_per_mille: int, min_requests: int = 1) -> None:
        """Create a PENDING release at 0 %.

        Args:
            stable: the current version.
            canary: the new version.
            threshold_per_mille: highest tolerated canary error rate, 0..1000 (50 = 5 %).
            min_requests: canary requests needed in a stage before the rate is judged.
        """
        if not 0 <= threshold_per_mille <= 1000:
            raise CanaryError("threshold_per_mille must be in 0..1000")
        if min_requests < 1:
            raise CanaryError("min_requests must be >= 1")
        self._handlers = {STABLE: stable, CANARY: canary}
        self._threshold = threshold_per_mille
        self._min_requests = min_requests
        self._percent = 0
        self._state = CanaryState.PENDING
        self._totals = {STABLE: [0, 0], CANARY: [0, 0]}
        self._stage = [0, 0]

    def percent(self) -> int:
        """Share of users (0..100) routed to the canary."""
        return self._percent

    def state(self) -> CanaryState:
        """Where the release is in its lifecycle."""
        return self._state

    def promote(self) -> int:
        """Move to the next stage and return its percentage; stage metrics start again."""
        if self._state in (CanaryState.COMPLETE, CanaryState.ROLLED_BACK):
            raise CanaryError(f"cannot promote a release that is {self._state}")
        self._percent = next(stage for stage in CANARY_STAGES if stage > self._percent)
        self._state = CanaryState.COMPLETE if self._percent == 100 else CanaryState.RUNNING
        self._stage = [0, 0]
        return self._percent

    def rollback(self) -> None:
        """Send everybody back to stable. Raises CanaryError if already rolled back."""
        if self._state is CanaryState.ROLLED_BACK:
            raise CanaryError("already rolled back")
        self._percent = 0
        self._state = CanaryState.ROLLED_BACK

    def route(self, user_id: str) -> str:
        """``"canary"`` or ``"stable"`` for this user at the current percentage."""
        return CANARY if stable_bucket(user_id) < self._percent else STABLE

    def record(self, version: str, ok: bool) -> None:
        """Count one outcome; may roll the release back. Raises CanaryError for an unknown version."""
        if version not in self._totals:
            raise CanaryError(f"unknown version {version!r}")
        self._totals[version][0] += 1
        self._totals[version][1] += 0 if ok else 1
        if version != CANARY:
            return  # stable errors are not the canary's fault
        self._stage[0] += 1
        self._stage[1] += 0 if ok else 1
        requests, errors = self._stage
        # Only a running release is judged: at 100 % the canary *is* the new stable.
        if (self._state is CanaryState.RUNNING and requests >= self._min_requests
                and errors * 1000 > self._threshold * requests):
            self.rollback()

    def serve(self, user_id: str, request: Request) -> Response:
        """Route the user, call that version, record the outcome and return the response."""
        version = self.route(user_id)
        try:
            response = self._handlers[version](request)
        except Exception as error:  # noqa: BLE001 - a crash is an error outcome, not a crash of the router
            response = Response(502, f"{version} error: {error}")
        self.record(version, response.status < 500)
        return response

    def metrics(self, version: str) -> VersionMetrics:
        """Cumulative metrics of ``version``. Raises CanaryError for an unknown version."""
        if version not in self._totals:
            raise CanaryError(f"unknown version {version!r}")
        requests, errors = self._totals[version]
        return VersionMetrics(requests, errors)

    def stage_metrics(self) -> VersionMetrics:
        """The canary's metrics in the current stage (what the rollback rule looks at)."""
        return VersionMetrics(self._stage[0], self._stage[1])


def main() -> None:
    """Demo: a canary promoted through its stages by stable user buckets, then an automatic rollback.

    Run from ``designpatterns/python``::

        python3 -m microservices.canary.canary_release
    """
    print("== Canary release ==")
    users = [f"user-{i}" for i in range(1, 201)]

    def ok(name: str) -> Handler:
        return lambda request: Response(200, name)

    release = CanaryRelease(ok("v1"), ok("v2"), threshold_per_mille=50, min_requests=5)
    print(f"new release -> {release.state()} at {release.percent()} %")
    for _ in range(3):
        percent = release.promote()
        on_canary = sum(1 for u in users if release.route(u) == CANARY)
        print(f"promote -> {percent} %: {on_canary} of {len(users)} users on the canary")
    # Routing is by a stable hash, so a user keeps the same version on every request.
    print(f"route('user-7') twice -> {release.route('user-7')}, {release.route('user-7')}")
    for user in users[:40]:
        release.serve(user, Request("GET", "/"))
    print(f"serve 40 requests -> stable {release.metrics(STABLE)}, canary {release.metrics(CANARY)}")

    broken = CanaryRelease(ok("v1"), lambda request: Response(500, "boom"), threshold_per_mille=50, min_requests=5)
    broken.promote()
    broken.promote()
    broken.promote()  # 25 %
    served = 0
    for user in users:
        if broken.state() is CanaryState.ROLLED_BACK:
            break
        broken.serve(user, Request("GET", "/"))
        served += 1
    print(f"failing canary -> {broken.state()} after {served} requests, canary stage {broken.stage_metrics()}, "
          f"percent {broken.percent()}")
    try:
        broken.promote()
    except CanaryError as exc:
        print(f"promote after rollback -> error: {exc}")
    try:
        CanaryRelease(ok("v1"), ok("v2"), threshold_per_mille=2_000)
    except CanaryError as exc:
        print(f"threshold_per_mille=2000 -> error: {exc}")


if __name__ == "__main__":
    main()
