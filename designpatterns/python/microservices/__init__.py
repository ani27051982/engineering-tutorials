"""Microservice patterns, implemented in-process so every behaviour is deterministic.

Time and sleeping are always injected (``clock`` / ``sleeper`` parameters), so
tests never wait on a real clock.

Author: Animesh Kumar Dubey
"""
