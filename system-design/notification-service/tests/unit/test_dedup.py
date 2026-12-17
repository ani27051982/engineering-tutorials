"""Unit tests for example 3: idempotency keys.

Author: Animesh Kumar Dubey
"""

import pytest

from notifications import FakeClock, IdempotencyConflict, IdempotencyStore, fingerprint

pytestmark = pytest.mark.unit


def test_fingerprint_ignores_key_order():
    assert fingerprint({"a": 1, "b": [1, 2]}) == fingerprint({"b": [1, 2], "a": 1})
    assert fingerprint({"a": 1}) != fingerprint({"a": 2})


def test_new_key_then_repeat_returns_original():
    store = IdempotencyStore(FakeClock())
    f = fingerprint({"x": 1})
    assert store.lookup("k", f) is None
    store.remember("k", f, "n1")
    assert store.lookup("k", f) == "n1"
    assert len(store) == 1


def test_same_key_different_request_conflicts():
    store = IdempotencyStore(FakeClock())
    store.remember("k", fingerprint({"x": 1}), "n1")
    with pytest.raises(IdempotencyConflict):
        store.lookup("k", fingerprint({"x": 2}))


def test_keys_expire_after_ttl():
    clock = FakeClock()
    store = IdempotencyStore(clock, ttl_ms=1_000)
    f = fingerprint({})
    store.remember("k", f, "n1")
    clock.advance(999)
    assert store.lookup("k", f) == "n1"
    clock.advance(1)
    assert store.lookup("k", f) is None
    assert len(store) == 0


def test_purge_expired():
    clock = FakeClock()
    store = IdempotencyStore(clock, ttl_ms=10)
    store.remember("a", "f", "n1")
    clock.advance(5)
    store.remember("b", "f", "n2")
    clock.advance(5)
    assert store.purge_expired() == 1 and len(store) == 1


def test_rejects_non_positive_ttl():
    with pytest.raises(ValueError):
        IdempotencyStore(FakeClock(), ttl_ms=0)
