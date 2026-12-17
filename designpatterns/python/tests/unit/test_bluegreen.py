"""Unit tests for the Blue/Green deployment pattern (microservices/bluegreen).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from microservices.apigateway import Handler, Request, Response
from microservices.bluegreen import BLUE, GREEN, BlueGreenDeployment, DeploymentError

pytestmark = pytest.mark.unit


def app(version: str, healthy: bool = True) -> Handler:
    def handler(request: Request) -> Response:
        if request.path == "/health":
            return Response(200 if healthy else 503, "health")
        return Response(200, version)

    return handler


def body(bg: BlueGreenDeployment) -> str:
    return bg.handle(Request("GET", "/")).body


def test_initial_state() -> None:
    bg = BlueGreenDeployment("v1", app("v1"))
    assert (bg.live(), bg.idle(), bg.version_of(BLUE), bg.version_of(GREEN)) == (BLUE, GREEN, "v1", "")
    assert body(bg) == "v1"


def test_deploy_is_invisible_until_the_switch() -> None:
    bg = BlueGreenDeployment("v1", app("v1"))
    assert bg.deploy("v2", app("v2")) == GREEN
    assert body(bg) == "v1"
    assert bg.switch_over() == GREEN
    assert body(bg) == "v2"


def test_rollback_is_instant_and_toggles() -> None:
    bg = BlueGreenDeployment("v1", app("v1"))
    bg.deploy("v2", app("v2"))
    bg.switch_over()
    assert bg.rollback() == BLUE
    assert body(bg) == "v1"
    assert bg.rollback() == GREEN


def test_unhealthy_or_empty_idle_environment_is_refused() -> None:
    bg = BlueGreenDeployment("v1", app("v1"))
    with pytest.raises(DeploymentError, match="nothing deployed"):
        bg.switch_over()
    bg.deploy("v2", app("v2", healthy=False))
    with pytest.raises(DeploymentError, match="health check"):
        bg.switch_over()
    assert bg.live() == BLUE


def test_crashing_health_check_counts_as_unhealthy() -> None:
    def crash(_request: Request) -> Response:
        raise RuntimeError("not started")

    bg = BlueGreenDeployment("v1", app("v1"))
    bg.deploy("v2", crash)
    with pytest.raises(DeploymentError):
        bg.begin_switch()


def test_custom_health_path() -> None:
    seen: list[str] = []

    def handler(request: Request) -> Response:
        seen.append(request.path)
        return Response(200, "ok")

    bg = BlueGreenDeployment("v1", handler, health_path="/ready")
    bg.deploy("v2", handler)
    bg.switch_over()
    assert seen == ["/ready"]


def test_switch_in_progress_guards() -> None:
    bg = BlueGreenDeployment("v1", app("v1"))
    bg.deploy("v2", app("v2"))
    assert bg.begin_switch() == GREEN
    assert bg.is_switching()
    for action in (lambda: bg.deploy("v3", app("v3")), bg.begin_switch, bg.rollback):
        with pytest.raises(DeploymentError):
            action()
    assert body(bg) == "v1"  # still the old side until complete_switch
    assert bg.complete_switch() == GREEN
    with pytest.raises(DeploymentError):
        bg.complete_switch()


def test_abort_switch() -> None:
    bg = BlueGreenDeployment("v1", app("v1"))
    with pytest.raises(DeploymentError):
        bg.abort_switch()
    bg.deploy("v2", app("v2"))
    bg.begin_switch()
    bg.abort_switch()
    assert (bg.is_switching(), bg.live()) == (False, BLUE)


def test_unknown_environment_name() -> None:
    with pytest.raises(DeploymentError):
        BlueGreenDeployment("v1", app("v1")).version_of("purple")
