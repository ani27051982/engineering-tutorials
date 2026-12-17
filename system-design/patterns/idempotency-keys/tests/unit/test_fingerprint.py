"""Unit tests for request fingerprints.

Author: Animesh Kumar Dubey
"""

import pytest

from idempotency import canonical_json, fingerprint

pytestmark = pytest.mark.unit


def test_canonical_json_sorts_keys_and_drops_spaces():
    assert canonical_json({"b": 1, "a": [1, 2], "c": "é"}) == '{"a":[1,2],"b":1,"c":"é"}'.encode()


def test_fingerprint_ignores_key_order_but_not_values_method_or_path():
    a = fingerprint("POST", "/transfers", {"amount": 1, "to": "x"})
    assert a == fingerprint("post", "/transfers", {"to": "x", "amount": 1})
    assert a != fingerprint("POST", "/transfers", {"amount": 2, "to": "x"})
    assert a != fingerprint("POST", "/refunds", {"amount": 1, "to": "x"})
    assert a != fingerprint("PUT", "/transfers", {"amount": 1, "to": "x"})
    assert len(a) == 64


def test_canonical_json_refuses_nan():
    with pytest.raises(ValueError):
        canonical_json({"x": float("nan")})
