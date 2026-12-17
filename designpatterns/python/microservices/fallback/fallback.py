"""Fallback: degrade gracefully instead of failing the whole request.

A recommendations service answers per user (the ``key``)::

    primary(key) ok ------------------> value      (source "primary", cache refreshed)
    primary fails -> cache has key ---> last known good value (source "cache")
                  -> cache miss -----> default_supplier()     (source "default")
                  -> nothing left ---> NoFallbackLeftError

A slightly stale recommendation, or the bestsellers list, is far better than
an error page. Each step that fails simply hands over to the next one; only
when every step has failed does the caller see an error, and that error lists
what went wrong at each step. Behaviour matches
``fixtures/regression/fallback.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass
from enum import StrEnum
from typing import Generic, TypeVar

V = TypeVar("V")


class FallbackSource(StrEnum):
    """Where a value came from (values match the fixtures)."""

    PRIMARY = "primary"
    CACHE = "cache"
    DEFAULT = "default"


@dataclass(frozen=True)
class FallbackResult(Generic[V]):
    """A value and the step of the chain that produced it."""

    value: V
    source: FallbackSource


class NoFallbackLeftError(LookupError):
    """Every step failed. ``failures`` maps each step tried to what went wrong."""

    http_status = 503

    def __init__(self, key: str, failures: dict[FallbackSource, str]) -> None:
        """Record the key and the per-step failures."""
        detail = "; ".join(f"{source}: {reason}" for source, reason in failures.items())
        super().__init__(f"no fallback left for {key!r} ({detail})")
        self.key = key
        self.failures = failures


class FallbackChain(Generic[V]):
    """primary -> last known good (per key) -> static default.

    The cache holds only values the primary really produced; a failure never
    writes to it, and a default is never cached (it would otherwise hide the
    real value as soon as the primary recovers and fails again).
    """

    def __init__(
        self,
        primary: Callable[[str], V],
        default_supplier: Callable[[], V] | None = None,
    ) -> None:
        """Create the chain.

        Args:
            primary: the real call for a key; any exception counts as a failure.
            default_supplier: returns the static default; ``None`` = no default.
                It may fail too, in which case the chain moves on (to nothing).
        """
        self._primary = primary
        self._default = default_supplier
        self._cache: dict[str, V] = {}

    def cached(self, key: str) -> V | None:
        """The last known good value for ``key``, if any."""
        return self._cache.get(key)

    def get(self, key: str) -> FallbackResult[V]:
        """Return the best value available for ``key``.

        Raises:
            NoFallbackLeftError: primary, cache and default all failed.
        """
        failures: dict[FallbackSource, str] = {}
        try:
            value = self._primary(key)
        except Exception as error:  # noqa: BLE001 - any failure moves on to the fallbacks
            failures[FallbackSource.PRIMARY] = str(error) or type(error).__name__
        else:
            self._cache[key] = value
            return FallbackResult(value, FallbackSource.PRIMARY)
        if key in self._cache:
            return FallbackResult(self._cache[key], FallbackSource.CACHE)
        failures[FallbackSource.CACHE] = "no cached value"
        if self._default is not None:
            try:
                return FallbackResult(self._default(), FallbackSource.DEFAULT)
            except Exception as error:  # noqa: BLE001 - a failing fallback moves on too
                failures[FallbackSource.DEFAULT] = str(error) or type(error).__name__
        else:
            failures[FallbackSource.DEFAULT] = "no default configured"
        raise NoFallbackLeftError(key, failures)
