"""Stable hashes and the two shard routers used by both stores.

Python's built-in ``hash()`` of a string is salted per process
(``PYTHONHASHSEED``), so two servers, or two runs of the tests, would put the
same series or document on different shards. Every hash here is BLAKE2b with
a fixed key, the same in every process and on every machine.

* :func:`stable_hash` turns a string into a 64-bit integer.
* :func:`jump_hash` is Lamping and Veach's jump consistent hash: ``n`` buckets,
  and growing to ``n + 1`` moves only about ``1 / (n + 1)`` of the keys.
* :func:`mod_shard` is the plain ``hash % n`` that Elasticsearch-style document
  routing uses; it moves most keys when ``n`` changes, which is why such
  indexes have a fixed shard count and grow by *splitting* (``n`` to ``2n``).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib

_KEY = b"tsdb-search-lesson"


def stable_hash(s: str) -> int:
    """A 64-bit hash of ``s`` that is the same in every process."""
    return int.from_bytes(hashlib.blake2b(s.encode(), digest_size=8, key=_KEY).digest(), "big")


def jump_hash(key: int, buckets: int) -> int:
    """Jump consistent hash (Lamping and Veach, 2014): bucket in ``[0, buckets)`` for a 64-bit key."""
    if buckets < 1:
        raise ValueError("need at least one bucket")
    b, j = -1, 0
    key &= 0xFFFFFFFFFFFFFFFF
    while j < buckets:
        b = j
        key = (key * 2862933555777941757 + 1) & 0xFFFFFFFFFFFFFFFF
        j = int((b + 1) * ((1 << 31) / ((key >> 33) + 1)))
    return b


def mod_shard(key: str, shards: int) -> int:
    """``hash(key) % shards``: the document routing of a fixed-shard-count index."""
    return stable_hash(key) % shards
