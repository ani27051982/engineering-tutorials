"""Stable bucketing with FNV-1a (32 bit), shared by the canary and feature-flag lessons.

A user must land in the same bucket on every request, on every server and in
every language, or they would flip between versions. Python's built-in
``hash()`` is randomised per process, so it is useless here; FNV-1a is tiny,
fast and specified to the bit:

    h = 2166136261
    for each UTF-8 byte b:  h = ((h XOR b) * 16777619) mod 2**32

and ``stable_bucket(key) = fnv1a32(key) % 100`` gives a bucket in 0..99.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

FNV_OFFSET_BASIS = 2166136261
FNV_PRIME = 16777619
_MASK_32 = 0xFFFFFFFF


def fnv1a32(text: str) -> int:
    """FNV-1a 32-bit hash of the UTF-8 bytes of ``text`` (an int in 0 .. 2**32 - 1)."""
    h = FNV_OFFSET_BASIS
    # Bytes, not characters: "é" is two bytes and must be hashed as two.
    for byte in text.encode("utf-8"):
        h = ((h ^ byte) * FNV_PRIME) & _MASK_32
    return h


def stable_bucket(key: str) -> int:
    """Bucket 0..99 of ``key``; the same key always gives the same bucket."""
    return fnv1a32(key) % 100
