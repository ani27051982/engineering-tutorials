"""Named regressions for the deployment patterns (sidecar, strangler fig, blue/green, canary, feature flags).

Each test name states the bug it guards against. Read the docstring before
"fixing" a failing test.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.apigateway import REQUEST_ID_HEADER, Request, Response
from microservices.bluegreen import BlueGreenDeployment, DeploymentError
from microservices.canary import CanaryRelease, CanaryState, fnv1a32, stable_bucket
from microservices.featureflags import EvaluationContext, FeatureFlags, FlagDefinition, Reason
from microservices.sidecar import Sidecar, SidecarConfig
from microservices.stranglerfig import StranglerRouter

pytestmark = pytest.mark.regression


def ok(body: str = "ok") -> Response:
    return Response(200, body)


def test_sidecar_must_not_retry_a_post() -> None:
    """Bug: retrying every failed request repeats non-idempotent writes (two orders)."""
    calls: list[str] = []

    def app(request: Request) -> Response:
        calls.append(request.method)
        return Response(503, "busy")

    Sidecar(app, SidecarConfig("t", True)).handle(Request("POST", "/orders"))
    assert calls == ["POST"]


def test_sidecar_counts_a_retried_request_once_in_metrics() -> None:
    """Bug: counting attempts instead of requests inflates traffic and error rates."""
    statuses = iter([500, 200])
    sidecar = Sidecar(lambda _r: Response(next(statuses)), SidecarConfig("t", True))
    sidecar.handle(Request("GET", "/orders"))
    [metrics] = sidecar.metrics()
    assert (metrics.count, metrics.errors) == (1, 0)


def test_sidecar_lowercase_client_request_id_is_kept_not_duplicated() -> None:
    """Bug: a case-sensitive lookup ignores "x-request-id" and forwards two id headers."""
    seen: list[dict[str, str]] = []
    sidecar = Sidecar(lambda r: (seen.append(dict(r.headers)), ok())[1], SidecarConfig())
    sidecar.handle(Request("GET", "/", {"x-request-id": "trace-1"}))
    assert [k for k in seen[0] if k.lower() == REQUEST_ID_HEADER.lower()] == [REQUEST_ID_HEADER]
    assert seen[0][REQUEST_ID_HEADER] == "trace-1"


def test_strangler_shadow_must_not_duplicate_writes() -> None:
    """Bug: shadowing a POST makes the modern service perform the write a second time."""
    modern_calls: list[str] = []
    router = StranglerRouter(lambda _r: ok(), lambda r: (modern_calls.append(r.method), ok())[1])
    router.shadow("/orders")
    router.handle(Request("POST", "/orders"))
    assert modern_calls == []


def test_strangler_prefix_must_not_match_inside_a_path_segment() -> None:
    """Bug: a bare startswith("/orders") migrates "/ordersx" by accident."""
    router = StranglerRouter(lambda _r: ok(), lambda _r: ok())
    router.migrate("/orders")
    assert router.route("/ordersx") == "legacy"


def test_strangler_shadow_crash_must_not_reach_the_user() -> None:
    """Bug: letting the modern service's exception escape breaks a route that legacy serves fine."""
    def broken(_request: Request) -> Response:
        raise RuntimeError("modern down")

    router = StranglerRouter(lambda _r: ok("legacy"), broken)
    router.shadow("/search")
    assert router.handle(Request("GET", "/search")).body == "legacy"
    assert router.mismatches() == ["GET /search legacy=200:legacy modern=error"]


def test_bluegreen_deploy_after_switch_must_clear_the_rollback_target() -> None:
    """Bug: rolling back onto an environment that was redeployed serves an untested version."""
    bg = BlueGreenDeployment("v1", lambda _r: ok("v1"))
    bg.deploy("v2", lambda _r: ok("v2"))
    bg.switch_over()
    bg.deploy("v3-broken", lambda _r: Response(500, "v3"))
    with pytest.raises(DeploymentError):
        bg.rollback()
    assert bg.handle(Request("GET", "/")).body == "v2"


def test_bluegreen_failed_health_check_must_not_leave_a_switch_in_progress() -> None:
    """Bug: setting the in-progress flag before the health check blocks every later deploy."""
    bg = BlueGreenDeployment("v1", lambda _r: ok())
    bg.deploy("v2", lambda _r: Response(503, "starting"))
    with pytest.raises(DeploymentError):
        bg.begin_switch()
    assert not bg.is_switching()
    assert bg.deploy("v2.1", lambda _r: ok()) == "green"


def test_canary_rate_exactly_at_the_threshold_must_not_roll_back() -> None:
    """Bug: using >= instead of > rolls back a canary that is exactly within budget."""
    release = CanaryRelease(lambda _r: ok(), lambda _r: ok(), threshold_per_mille=100, min_requests=10)
    release.promote()
    for i in range(10):
        release.record("canary", i != 0)  # 1 error in 10 = exactly 100 per mille
    assert release.state() is CanaryState.RUNNING


def test_canary_hash_uses_utf8_bytes_not_code_points() -> None:
    """Bug: hashing ord(c) per character gives other languages' byte-based hashes a different bucket."""
    assert fnv1a32("zoë") == 1125401212
    assert stable_bucket("日本") == 21


def test_canary_stage_metrics_reset_on_promote() -> None:
    """Bug: carrying errors from 1 % into 5 % rolls back a fixed canary for old failures."""
    release = CanaryRelease(lambda _r: ok(), lambda _r: ok(), threshold_per_mille=500, min_requests=2)
    release.promote()
    release.record("canary", False)
    release.promote()
    release.record("canary", True)
    release.record("canary", True)
    assert release.state() is CanaryState.RUNNING
    assert release.stage_metrics().errors == 0


def test_flags_rollout_bucket_includes_the_flag_name() -> None:
    """Bug: bucketing by user id alone gives every 30 % flag the very same 30 % of users."""
    flags = FeatureFlags()
    flags.define(FlagDefinition("new-checkout", rollout_percent=30))
    flags.define(FlagDefinition("dark-mode", rollout_percent=30))
    users = [f"user-{i}" for i in range(1, 13)]
    a = [flags.is_enabled("new-checkout", EvaluationContext(u)) for u in users]
    b = [flags.is_enabled("dark-mode", EvaluationContext(u)) for u in users]
    assert a != b


def test_flags_anonymous_user_is_never_in_a_rollout_or_list() -> None:
    """Bug: an empty user id hashes to one fixed bucket, so all anonymous traffic flips together."""
    flags = FeatureFlags()
    flags.define(FlagDefinition("search", allowlist=("",), rollout_percent=100))
    assert flags.evaluate("search", EvaluationContext(""), True).reason is Reason.DEFAULT
