"""Unit tests for the Canary release pattern and its stable hash (microservices/canary).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.apigateway import Request, Response
from microservices.canary import (
    CANARY,
    CANARY_STAGES,
    STABLE,
    CanaryError,
    CanaryRelease,
    CanaryState,
    VersionMetrics,
    fnv1a32,
    stable_bucket,
)

pytestmark = pytest.mark.unit

USERS = [f"user-{i}" for i in range(1, 201)]


def release(threshold: int = 50, min_requests: int = 1, canary_status: int = 200) -> CanaryRelease:
    return CanaryRelease(lambda _r: Response(200, STABLE), lambda _r: Response(canary_status, CANARY),
                         threshold, min_requests)


def test_fnv1a32_known_vectors() -> None:
    assert fnv1a32("") == 0x811C9DC5
    assert fnv1a32("a") == 0xE40C292C
    assert fnv1a32("foobar") == 0xBF9CF968


def test_buckets_are_in_range_and_stable() -> None:
    buckets = [stable_bucket(u) for u in USERS]
    assert all(0 <= b < 100 for b in buckets)
    assert buckets == [stable_bucket(u) for u in USERS]


def test_promotion_walks_the_stages() -> None:
    r = release()
    assert (r.state(), r.percent()) == (CanaryState.PENDING, 0)
    assert [r.promote() for _ in CANARY_STAGES] == list(CANARY_STAGES)
    assert r.state() is CanaryState.COMPLETE
    with pytest.raises(CanaryError):
        r.promote()


def test_share_of_users_roughly_follows_the_percentage() -> None:
    r = release()
    r.promote()
    r.promote()
    r.promote()  # 25 %
    on_canary = sum(r.route(u) == CANARY for u in USERS)
    assert 25 <= on_canary <= 75  # 200 users, about 50 expected


def test_canary_group_only_grows() -> None:
    r = release()
    previous: set[str] = set()
    for _ in CANARY_STAGES:
        r.promote()
        current = {u for u in USERS if r.route(u) == CANARY}
        assert previous <= current
        previous = current
    assert len(previous) == len(USERS)


def test_automatic_rollback_when_error_rate_exceeds_threshold() -> None:
    r = release(threshold=200, min_requests=5)
    r.promote()
    for ok in (True, True, False, False):
        r.record(CANARY, ok)
    assert r.state() is CanaryState.RUNNING  # 4 < min_requests
    r.record(CANARY, True)  # 2 / 5 = 400 per mille > 200
    assert (r.state(), r.percent()) == (CanaryState.ROLLED_BACK, 0)
    assert all(r.route(u) == STABLE for u in USERS)


def test_manual_rollback_and_terminal_state() -> None:
    r = release()
    r.promote()
    r.rollback()
    with pytest.raises(CanaryError):
        r.rollback()
    with pytest.raises(CanaryError):
        r.promote()


def test_serve_routes_records_and_rolls_back() -> None:
    r = release(threshold=0, canary_status=500)
    for _ in range(4):
        r.promote()  # 50 %
    canary_user = next(u for u in USERS if r.route(u) == CANARY)
    assert r.serve(canary_user, Request("GET", "/")).status == 500
    assert r.state() is CanaryState.ROLLED_BACK
    assert r.serve(canary_user, Request("GET", "/")).body == STABLE
    assert r.metrics(CANARY) == VersionMetrics(1, 1)
    assert r.metrics(STABLE) == VersionMetrics(1, 0)


def test_a_crashing_canary_counts_as_an_error() -> None:
    def crash(_request: Request) -> Response:
        raise RuntimeError("boom")

    r = CanaryRelease(lambda _r: Response(200, STABLE), crash, threshold_per_mille=1000)
    for _ in range(5):
        r.promote()  # 100 %: everybody on the canary
    assert r.serve("anyone", Request("GET", "/")).status == 502
    assert r.metrics(CANARY) == VersionMetrics(1, 1)


@pytest.mark.parametrize(("threshold", "min_requests"), [(-1, 1), (1001, 1), (50, 0)])
def test_invalid_settings(threshold: int, min_requests: int) -> None:
    with pytest.raises(CanaryError):
        release(threshold, min_requests)


def test_unknown_version() -> None:
    r = release()
    with pytest.raises(CanaryError):
        r.record("beta", True)
    with pytest.raises(CanaryError):
        r.metrics("beta")
