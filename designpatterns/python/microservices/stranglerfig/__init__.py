"""Strangler fig pattern: migrate a legacy system route by route, with shadow traffic and rollback."""

from microservices.stranglerfig.strangler_router import LEGACY, MODERN, RouteMode, StranglerError, StranglerRouter

__all__ = ["LEGACY", "MODERN", "RouteMode", "StranglerError", "StranglerRouter"]
