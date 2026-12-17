"""Unit tests for the Strangler Fig pattern (microservices/stranglerfig).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.apigateway import Request, Response
from microservices.stranglerfig import LEGACY, MODERN, RouteMode, StranglerError, StranglerRouter

pytestmark = pytest.mark.unit


def legacy(request: Request) -> Response:
    return Response(200, f"legacy {request.path}")


def modern(request: Request) -> Response:
    return Response(200, f"modern {request.path}")


@pytest.fixture
def router() -> StranglerRouter:
    return StranglerRouter(legacy, modern)


def test_everything_is_legacy_at_first(router: StranglerRouter) -> None:
    assert router.route("/orders/1") == LEGACY
    assert router.handle(Request("GET", "/orders/1")).body == "legacy /orders/1"
    assert router.routes() == []


def test_migrate_sends_the_prefix_and_its_subpaths_to_modern(router: StranglerRouter) -> None:
    router.migrate("/orders")
    assert [router.route(p) for p in ("/orders", "/orders/1", "/ordersx", "/users")] == [MODERN, MODERN, LEGACY, LEGACY]
    assert router.handle(Request("POST", "/orders")).body == "modern /orders"


def test_rollback_returns_the_route_to_legacy(router: StranglerRouter) -> None:
    router.migrate("/orders")
    router.rollback("/orders")
    assert router.route("/orders/1") == LEGACY
    with pytest.raises(StranglerError):
        router.rollback("/orders")


@pytest.mark.parametrize("prefix", ["orders", "/orders/", ""])
def test_invalid_prefixes(router: StranglerRouter, prefix: str) -> None:
    with pytest.raises(StranglerError):
        router.migrate(prefix)
    with pytest.raises(StranglerError):
        router.shadow(prefix)


def test_state_errors(router: StranglerRouter) -> None:
    router.migrate("/a")
    with pytest.raises(StranglerError):
        router.migrate("/a")
    with pytest.raises(StranglerError):
        router.shadow("/a")
    router.shadow("/b")
    with pytest.raises(StranglerError):
        router.shadow("/b")


def test_shadow_answers_from_legacy_and_logs_differences(router: StranglerRouter) -> None:
    router.shadow("/search")
    response = router.handle(Request("GET", "/search"))
    assert response.body == "legacy /search"
    assert router.mismatches() == ["GET /search legacy=200:legacy /search modern=200:modern /search"]
    assert router.routes() == [f"/search={RouteMode.SHADOW.value}"]


def test_identical_shadow_answers_are_not_logged() -> None:
    same = StranglerRouter(legacy, legacy)
    same.shadow("/")
    same.handle(Request("GET", "/x"))
    assert same.mismatches() == []


def test_root_prefix_completes_the_migration(router: StranglerRouter) -> None:
    router.migrate("/")
    assert router.route("/anything") == MODERN


def test_legacy_errors_propagate() -> None:
    def broken(_request: Request) -> Response:
        raise RuntimeError("monolith down")

    with pytest.raises(RuntimeError):
        StranglerRouter(broken, modern).handle(Request("GET", "/"))
