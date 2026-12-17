"""Fallback pattern: primary, then the last known good value, then a static default.

Author: Animesh Kumar Dubey
"""

from microservices.fallback.fallback import FallbackChain, FallbackResult, FallbackSource, NoFallbackLeftError

__all__ = ["FallbackChain", "FallbackResult", "FallbackSource", "NoFallbackLeftError"]
