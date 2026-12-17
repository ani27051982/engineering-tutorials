"""Strangler fig: replace a legacy system one route at a time.

Like the fig that grows around a tree until the tree is gone, a new service
takes over a legacy system piece by piece. A ``StranglerRouter`` in front of
both decides, per path prefix, who answers:

* no entry: the legacy system (the default for everything not yet migrated);
* ``migrated``: the modern service;
* ``shadow``: legacy answers, but GETs are also sent to the modern service
  and differences are logged, so the new code is tested on real traffic
  before any user depends on it.

Prefixes match on path-segment boundaries and the longest prefix wins, exactly
like the API gateway's router, so ``/orders/export`` can stay in shadow while
``/orders`` is migrated. ``rollback`` removes an entry: traffic is back on
legacy at once, which is what makes migrating route by route safe.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from enum import StrEnum

from microservices.apigateway import Handler, Request, Response

LEGACY = "legacy"
MODERN = "modern"


class RouteMode(StrEnum):
    """How a migrated-or-not prefix is served (values match the fixtures)."""

    SHADOW = "shadow"
    MIGRATED = "migrated"


class StranglerError(ValueError):
    """An invalid prefix or a migration step that does not fit the current state."""


def _valid_prefix(prefix: str) -> bool:
    return prefix.startswith("/") and (prefix == "/" or not prefix.endswith("/"))


def _matches(prefix: str, path: str) -> bool:
    # Whole segments only: "/orders" must not capture "/ordersx".
    return prefix == "/" or path == prefix or path.startswith(prefix + "/")


class StranglerRouter:
    """Routes each request to the legacy system or the modern service."""

    def __init__(self, legacy: Handler, modern: Handler) -> None:
        """Front ``legacy`` and ``modern``; at first everything goes to legacy."""
        self._legacy = legacy
        self._modern = modern
        self._modes: dict[str, RouteMode] = {}
        self._mismatches: list[str] = []

    def _check(self, prefix: str) -> None:
        if not _valid_prefix(prefix):
            raise StranglerError(f"prefix must start with '/' and not end with '/': {prefix!r}")

    def shadow(self, prefix: str) -> None:
        """Start shadowing ``prefix``. Raises StranglerError if invalid or already routed."""
        self._check(prefix)
        if prefix in self._modes:
            raise StranglerError(f"{prefix} is already {self._modes[prefix]}")
        self._modes[prefix] = RouteMode.SHADOW

    def migrate(self, prefix: str) -> None:
        """Send ``prefix`` to the modern service. Raises StranglerError if invalid or already migrated."""
        self._check(prefix)
        if self._modes.get(prefix) is RouteMode.MIGRATED:
            raise StranglerError(f"{prefix} is already migrated")
        self._modes[prefix] = RouteMode.MIGRATED

    def rollback(self, prefix: str) -> None:
        """Forget ``prefix`` so legacy serves it again. Raises StranglerError if it is not routed."""
        if prefix not in self._modes:
            raise StranglerError(f"{prefix} is not migrated or shadowed")
        del self._modes[prefix]

    def _mode_for(self, path: str) -> RouteMode | None:
        best: RouteMode | None = None
        best_len = -1
        for prefix, mode in self._modes.items():
            if _matches(prefix, path) and len(prefix) > best_len:
                best, best_len = mode, len(prefix)
        return best

    def route(self, path: str) -> str:
        """``"modern"`` or ``"legacy"``: who answers ``path`` (shadowed paths are answered by legacy)."""
        return MODERN if self._mode_for(path) is RouteMode.MIGRATED else LEGACY

    def handle(self, request: Request) -> Response:
        """Serve ``request``; in shadow mode also compare the modern answer to a GET."""
        mode = self._mode_for(request.path)
        if mode is RouteMode.MIGRATED:
            return self._modern(request)
        response = self._legacy(request)
        # Shadowing a write would perform it twice (two orders, two charges).
        if mode is RouteMode.SHADOW and request.method == "GET":
            self._compare(request, response)
        return response

    def _compare(self, request: Request, legacy: Response) -> None:
        try:
            modern = self._modern(request)
            modern_text = f"{modern.status}:{modern.body}"
            same = (modern.status, modern.body) == (legacy.status, legacy.body)
        except Exception:  # noqa: BLE001 - a broken shadow must never affect the user
            modern_text, same = "error", False
        if not same:
            self._mismatches.append(
                f"{request.method} {request.path} legacy={legacy.status}:{legacy.body} modern={modern_text}")

    def mismatches(self) -> list[str]:
        """Shadow differences, oldest first."""
        return list(self._mismatches)

    def routes(self) -> list[str]:
        """``"<prefix>=<mode>"`` for every routed prefix, sorted by prefix."""
        return [f"{prefix}={mode.value}" for prefix, mode in sorted(self._modes.items())]


def main() -> None:
    """Demo: move one route from legacy to modern: shadow first, then migrate, then roll back.

    Run from ``designpatterns/python``::

        python3 -m microservices.stranglerfig.strangler_router
    """
    print("== Strangler Fig ==")
    calls: list[str] = []

    def legacy(request: Request) -> Response:
        calls.append(f"legacy {request.method} {request.path}")
        return Response(200, "invoice v1" if request.path.startswith("/invoices") else "legacy page")

    def modern(request: Request) -> Response:
        calls.append(f"modern {request.method} {request.path}")
        return Response(200, "invoice v2")

    router = StranglerRouter(legacy, modern)
    print(f"route('/invoices/7') at start -> {router.route('/invoices/7')}")
    # Shadow: legacy still answers; modern is called on the side and compared (GET only).
    router.shadow("/invoices")
    response = router.handle(Request("GET", "/invoices/7"))
    print(f"shadow /invoices; GET /invoices/7 -> {response.body!r} (calls {calls})")
    print(f"mismatches -> {router.mismatches()}")
    calls.clear()
    router.handle(Request("POST", "/invoices"))
    print(f"POST /invoices while shadowing -> calls {calls} (writes are never shadowed)")
    router.migrate("/invoices")
    print(f"migrate /invoices; GET /invoices/7 -> {router.handle(Request('GET', '/invoices/7')).body!r}")
    print(f"GET /invoicesx (not under /invoices) -> {router.route('/invoicesx')}")
    print(f"routes -> {router.routes()}")
    router.rollback("/invoices")
    print(f"rollback /invoices -> route {router.route('/invoices/7')}, routes {router.routes()}")
    try:
        router.rollback("/invoices")
    except StranglerError as exc:
        print(f"rollback /invoices again -> error: {exc}")
    try:
        router.migrate("invoices")
    except StranglerError as exc:
        print(f"migrate('invoices') -> error: {exc}")


if __name__ == "__main__":
    main()
