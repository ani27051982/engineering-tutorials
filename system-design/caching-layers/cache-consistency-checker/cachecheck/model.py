"""The words the checker and the system under test share.

The checker knows only what is in this module: the change events on the
stream, the answer a replica gives to a normal client, a database row, and the
five calls of :class:`SystemClient`. It never imports the cache itself.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
from dataclasses import dataclass
from typing import Any, Protocol


class Unreachable(Exception):
    """The other side did not answer. That is "unknown", never "consistent"."""


class StreamGap(Exception):
    """The stream no longer holds the offset asked for; ``first_offset`` is the oldest it has."""

    def __init__(self, first_offset: int) -> None:
        """Remember where the stream can be read again."""
        super().__init__(f"the stream starts at offset {first_offset}")
        self.first_offset = first_offset


def stable_hash(*parts: object) -> int:
    """A 64-bit hash that is the same in every process (Python's ``hash`` of a string is not)."""
    data = "\x1f".join(str(p) for p in parts).encode()
    return int.from_bytes(hashlib.blake2b(data, digest_size=8).digest(), "big")


def digest_of(value: str | None) -> str | None:
    """A short fingerprint of a value; ``None`` stands for "no such row".

    Raises :class:`UnicodeEncodeError` for text that has no UTF-8 form (half of an emoji).
    """
    return None if value is None else f"{stable_hash(value):016x}"


@dataclass(frozen=True, slots=True)
class Event:
    """One entry of the change stream: ``key`` is at ``version`` since ``commit_ms``.

    ``digest`` is the fingerprint of the new value, ``None`` when the row was
    deleted. ``key`` is ``None`` for a heartbeat, which proves that the stream
    is alive when nobody writes.
    """

    offset: int
    key: str | None
    version: int
    digest: str | None
    commit_ms: float


@dataclass(frozen=True, slots=True)
class Row:
    """A database row. A deleted row keeps its version and has ``value`` ``None``."""

    version: int
    value: str | None

    @property
    def digest(self) -> str | None:
        """The fingerprint of the value."""
        return digest_of(self.value)


@dataclass(frozen=True, slots=True)
class Answer:
    """What a replica tells a client.

    ``state`` is ``hit``, ``miss`` (the client will load from the database) or
    ``not_found`` (the cache itself says that the row does not exist, and like
    most caches it gives no version for that). ``processed`` says whether the
    replica has handled the stream up to the offset the client asked about.
    """

    state: str
    version: int | None
    digest: str | None
    processed: bool


class SystemClient(Protocol):
    """Everything the checker may ask. Each call may raise :class:`Unreachable`."""

    def replicas(self) -> list[str]:
        """The replicas that serve clients now, from service discovery."""
        ...

    def get(self, replica: str, key: str, offset: int) -> Answer:
        """The same cache read a normal client sends, plus "have you processed ``offset``?"."""
        ...

    def read_stream(self, offset: int, limit: int) -> list[Event]:
        """Up to ``limit`` events from ``offset`` on; raises :class:`StreamGap` if they are gone."""
        ...

    def read_database(self, key: str) -> Row:
        """The row itself, past the cache. Expensive, so the checker counts these."""
        ...

    def trace(self, key: str) -> list[dict[str, Any]]:
        """The trace records kept for ``key``, oldest first."""
        ...
