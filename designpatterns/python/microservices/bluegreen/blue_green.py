"""Blue/green deployment: two environments, one live, an atomic switch between them.

``blue`` and ``green`` are identical environments. One is live and takes all
traffic; the other is idle. A release goes like this:

1. ``deploy`` the new version to the idle environment (users see nothing);
2. ``begin_switch`` health-checks it and refuses an unhealthy one;
3. ``complete_switch`` flips the router in one assignment, so no request ever
   sees a half-switched state;
4. if anything looks wrong, ``rollback`` flips straight back: the old version
   is still running on the other side, so rollback is instant and needs no
   health check.

The switch has two phases so that the in-between state is visible and
guarded: while a switch is in progress, deploying to the target or starting a
second switch is an error.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass

from microservices.apigateway import Handler, Request, Response

BLUE = "blue"
GREEN = "green"
_OTHER = {BLUE: GREEN, GREEN: BLUE}


class DeploymentError(RuntimeError):
    """A deploy, switch or rollback that is not allowed right now."""


@dataclass(frozen=True)
class _Deployment:
    version: str
    handler: Handler


class BlueGreenDeployment:
    """Two environments behind one router."""

    def __init__(self, initial_version: str, initial_handler: Handler, health_path: str = "/health") -> None:
        """Start with ``initial_version`` live on blue and green empty."""
        self._envs: dict[str, _Deployment | None] = {BLUE: _Deployment(initial_version, initial_handler), GREEN: None}
        self._live = BLUE
        self._rollback_target: str | None = None
        self._switching = False
        self._health_path = health_path

    def live(self) -> str:
        """Name of the environment taking traffic."""
        return self._live

    def idle(self) -> str:
        """Name of the other environment."""
        return _OTHER[self._live]

    def version_of(self, env: str) -> str:
        """The version deployed to ``env`` or ``""``. Raises DeploymentError for an unknown name."""
        if env not in self._envs:
            raise DeploymentError(f"unknown environment {env!r}")
        deployment = self._envs[env]
        return deployment.version if deployment else ""

    def is_switching(self) -> bool:
        """True between ``begin_switch`` and ``complete_switch``/``abort_switch``."""
        return self._switching

    def deploy(self, version: str, handler: Handler) -> str:
        """Install ``version`` on the idle environment and return its name."""
        if self._switching:
            raise DeploymentError("a switch is in progress")
        target = self.idle()
        self._envs[target] = _Deployment(version, handler)
        # The idle side *was* the rollback target; it now runs something else.
        self._rollback_target = None
        return target

    def _healthy(self, deployment: _Deployment) -> bool:
        try:
            return deployment.handler(Request("GET", self._health_path)).status == 200
        except Exception:  # noqa: BLE001 - a crashing health check means unhealthy
            return False

    def begin_switch(self) -> str:
        """Health-check the idle environment and reserve the switch; returns the target name."""
        if self._switching:
            raise DeploymentError("a switch is already in progress")
        target = self.idle()
        deployment = self._envs[target]
        if deployment is None:
            raise DeploymentError(f"{target} has nothing deployed")
        if not self._healthy(deployment):
            raise DeploymentError(f"{target} ({deployment.version}) failed its health check")
        self._switching = True
        return target

    def complete_switch(self) -> str:
        """Flip traffic to the reserved target; returns the new live name."""
        if not self._switching:
            raise DeploymentError("no switch in progress")
        # One assignment is the atomic step: every later request sees the new side.
        self._rollback_target, self._live = self._live, self.idle()
        self._switching = False
        return self._live

    def abort_switch(self) -> None:
        """Cancel a reserved switch; the live side never changed."""
        if not self._switching:
            raise DeploymentError("no switch in progress")
        self._switching = False

    def switch_over(self) -> str:
        """``begin_switch`` then ``complete_switch``."""
        self.begin_switch()
        return self.complete_switch()

    def rollback(self) -> str:
        """Send traffic back to the previous environment at once; returns the new live name."""
        if self._switching:
            raise DeploymentError("a switch is in progress")
        if self._rollback_target is None:
            raise DeploymentError("nothing to roll back to")
        self._rollback_target, self._live = self._live, self._rollback_target
        return self._live

    def handle(self, request: Request) -> Response:
        """Serve ``request`` from the live environment."""
        deployment = self._envs[self._live]
        assert deployment is not None  # the live side always has a deployment
        return deployment.handler(request)


def main() -> None:
    """Demo: deploy to the idle side, health-check, switch atomically, roll back, refuse an unhealthy version.

    Run from ``designpatterns/python``::

        python3 -m microservices.bluegreen.blue_green
    """
    print("== Blue/Green deployment ==")

    def version_app(version: str, healthy: bool = True) -> Handler:
        def handler(request: Request) -> Response:
            if request.path == "/health":
                return Response(200 if healthy else 503, "ok" if healthy else "db migration pending")
            return Response(200, f"served by {version}")

        return handler

    deployment = BlueGreenDeployment("v1", version_app("v1"))
    print(f"start -> live {deployment.live()} ({deployment.version_of(BLUE)}), idle {deployment.idle()} "
          f"({deployment.version_of(GREEN) or 'empty'})")
    print(f"deploy v2 -> installed on {deployment.deploy('v2', version_app('v2'))}; "
          f"users still get {deployment.handle(Request('GET', '/')).body!r}")
    print(f"switch_over -> live {deployment.switch_over()}; users get {deployment.handle(Request('GET', '/')).body!r}")
    # Blue still holds v1, so rollback is one flip, not a redeploy.
    print(f"rollback -> live {deployment.rollback()}; users get {deployment.handle(Request('GET', '/')).body!r}")
    deployment.deploy("v3", version_app("v3", healthy=False))
    try:
        deployment.switch_over()
    except DeploymentError as exc:
        print(f"deploy unhealthy v3, switch_over -> error: {exc}; live still {deployment.live()}")
    try:
        deployment.version_of("purple")
    except DeploymentError as exc:
        print(f"version_of('purple') -> error: {exc}")


if __name__ == "__main__":
    main()
