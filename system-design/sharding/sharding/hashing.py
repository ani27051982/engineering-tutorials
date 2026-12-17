"""A hash function that is the same in every process, on every machine, forever.

Python's built-in ``hash()`` of a ``str`` is salted per process
(``PYTHONHASHSEED``), so two servers, or one server after a restart, would
route the same key to different shards. That is fine for a dict and fatal for
sharding. Every router in this tutorial uses :func:`stable_hash` instead; the
regression test ``test_routing_does_not_depend_on_pythonhashseed`` checks it.

BLAKE2b is used because it is in the standard library, fast and well mixed.
Cryptographic strength is not needed; even distribution is. Production systems
usually pick MurmurHash3, xxHash or CRC32 for speed (Cassandra: Murmur3,
Redis Cluster: CRC16).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib

#: Hash values are in ``[0, HASH_SPACE)``: an unsigned 64-bit ring.
HASH_SPACE = 2**64


def key_bytes(key: object) -> bytes:
    """Encode a key for hashing. ``str`` and ``int`` keys are supported.

    The type is part of the encoding so that the int ``1`` and the str ``"1"``
    are different keys, as they are in a dict.
    """
    if isinstance(key, bool):  # bool is an int subclass; refuse the ambiguity
        raise TypeError("bool keys are not supported")
    if isinstance(key, int):
        return b"i:" + str(key).encode()
    if isinstance(key, str):
        return b"s:" + key.encode("utf-8")
    raise TypeError(f"unsupported key type {type(key).__name__}")


def stable_hash(key: object) -> int:
    """Return a deterministic unsigned 64-bit hash of ``key``."""
    digest = hashlib.blake2b(key_bytes(key), digest_size=8).digest()
    return int.from_bytes(digest, "big")
