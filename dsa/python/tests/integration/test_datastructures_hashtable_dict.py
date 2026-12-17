"""Integration: both hash tables agree with Python's built-in ``dict`` (and with each other) on random operations.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import random

import pytest

from datastructures.hashtable import ChainingHashTable, LinearProbingHashTable

pytestmark = pytest.mark.integration


@pytest.mark.parametrize("seed", range(5))
def test_hash_tables_match_dict(seed: int) -> None:
    rng = random.Random(seed)
    chaining: ChainingHashTable[int] = ChainingHashTable()
    probing: LinearProbingHashTable[int] = LinearProbingHashTable()
    model: dict[int, int] = {}
    for step in range(4000):
        key = rng.randint(-200, 200)
        roll = rng.random()
        if roll < 0.5:
            new = key not in model
            model[key] = step
            assert chaining.put(key, step) is new and probing.put(key, step) is new
        elif roll < 0.8:
            present = model.pop(key, None) is not None
            assert chaining.remove(key) is present and probing.remove(key) is present
        else:
            if key in model:
                assert chaining.get(key) == probing.get(key) == model[key]
            else:
                with pytest.raises(KeyError):
                    chaining.get(key)
                with pytest.raises(KeyError):
                    probing.get(key)
        assert chaining.size() == probing.size() == len(model)
        assert chaining.capacity() == probing.capacity()  # same policy: capacity depends on live keys only
    expected = [[k, model[k]] for k in sorted(model)]
    assert chaining.items() == probing.items() == expected
    assert chaining.keys() == probing.keys() == sorted(model)
