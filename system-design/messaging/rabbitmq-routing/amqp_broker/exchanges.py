"""Exchanges: the routing tables a publisher writes to. A queue is reached only through one.

Five types, each answering "which queues get a copy of this message":

==================  =========================================================
direct              binding key equal to the routing key (the default
                    exchange ``""`` is a direct exchange bound to every queue
                    by its name)
topic               binding key pattern with ``*`` (one word) and ``#``
                    (zero or more words), matched by a trie
fanout              every bound queue, routing key ignored
headers             message headers against binding arguments; ``x-match``
                    ``all`` (default) or ``any``; arguments starting with
                    ``x-`` are not compared
x-consistent-hash   exactly one queue, chosen by hashing the routing key
                    onto a ring where each queue owns ``weight`` points
==================  =========================================================

An exchange may name an **alternate exchange** (``alternate-exchange``):
a message that matches no binding is sent there instead of being dropped.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import bisect
import hashlib
from typing import Any

from amqp_broker.matching import TopicTrie
from amqp_broker.model import Message, PreconditionFailed, check_short

#: Most points one queue may have on a consistent-hash ring (every bind sorts them under the broker lock).
MAX_WEIGHT = 10_000

TYPES = ("direct", "topic", "fanout", "headers", "x-consistent-hash")


def stable_hash(text: str) -> int:
    """64-bit hash that is the same in every process (Python's ``hash`` of a str is not)."""
    return int.from_bytes(hashlib.blake2b(text.encode(), digest_size=8).digest(), "big")


class Exchange:
    """Base class: a name, a type, durability, an optional alternate exchange."""

    kind = "base"

    def __init__(self, name: str, durable: bool = True, alternate_exchange: str | None = None) -> None:
        """Create an exchange with no bindings."""
        self.name = name
        self.durable = durable
        self.alternate_exchange = alternate_exchange
        self.bindings: list[tuple[str, str, dict[str, Any]]] = []  # (queue, key, args) in bind order

    def bind(self, queue: str, key: str, args: dict[str, Any] | None = None) -> None:
        """Add a binding (idempotent: the same binding twice is one binding)."""
        args = dict(args or {})
        if (queue, key, args) in self.bindings:
            return
        self._add(queue, key, args)
        self.bindings.append((queue, key, args))

    def unbind(self, queue: str, key: str, args: dict[str, Any] | None = None) -> bool:
        """Remove a binding; returns whether it existed."""
        args = dict(args or {})
        if (queue, key, args) not in self.bindings:
            return False
        self.bindings.remove((queue, key, args))
        if not any(q == queue and k == key for q, k, _ in self.bindings):  # same key, other arguments
            self._remove(queue, key, args)
        return True

    def unbind_queue(self, queue: str) -> None:
        """Remove every binding of ``queue`` (the queue was deleted)."""
        for q, key, args in [b for b in self.bindings if b[0] == queue]:
            self.unbind(q, key, args)

    def _add(self, queue: str, key: str, args: dict[str, Any]) -> None:
        pass

    def _remove(self, queue: str, key: str, args: dict[str, Any]) -> None:
        pass

    def route(self, message: Message) -> list[str]:
        """Queue names that get a copy, each once, in a deterministic order."""
        raise NotImplementedError

    def definition(self) -> dict[str, Any]:
        """What a restart re-creates."""
        return {"name": self.name, "type": self.kind, "durable": self.durable,
                "alternate_exchange": self.alternate_exchange}


class DirectExchange(Exchange):
    """Exact match of routing key and binding key (a hash lookup)."""

    kind = "direct"

    def __init__(self, *args, **kw) -> None:
        """Create an empty direct exchange."""
        super().__init__(*args, **kw)
        self.table: dict[str, dict[str, None]] = {}

    def _add(self, queue, key, args):
        self.table.setdefault(key, {})[queue] = None

    def _remove(self, queue, key, args):
        bucket = self.table.get(key, {})
        bucket.pop(queue, None)
        if not bucket:
            self.table.pop(key, None)

    def route(self, message):
        return list(self.table.get(message.routing_key, {}))


class TopicExchange(Exchange):
    """Wildcard patterns, matched with :class:`~amqp_broker.matching.TopicTrie`."""

    kind = "topic"

    def __init__(self, *args, **kw) -> None:
        """Create an empty topic exchange."""
        super().__init__(*args, **kw)
        self.trie = TopicTrie()

    def _add(self, queue, key, args):
        try:
            self.trie.add(key, queue)
        except ValueError as err:
            raise PreconditionFailed(str(err)) from None

    def _remove(self, queue, key, args):
        self.trie.remove(key, queue)

    def route(self, message):
        return self.trie.match(message.routing_key)


class FanoutExchange(Exchange):
    """Every bound queue."""

    kind = "fanout"

    def route(self, message):
        return list(dict.fromkeys(q for q, _, _ in self.bindings))


class HeadersExchange(Exchange):
    """Headers against binding arguments (``x-match`` all or any; ``x-`` arguments ignored)."""

    kind = "headers"

    def _add(self, queue, key, args):
        mode = args.get("x-match", "all")
        if mode not in ("all", "any"):
            raise PreconditionFailed("x-match must be 'all' or 'any'")

    def route(self, message):
        headers = message.properties.headers
        out: dict[str, None] = {}
        for queue, _, args in self.bindings:
            wanted = {k: v for k, v in args.items() if not k.startswith("x-")}
            hits = [k in headers and headers[k] == v for k, v in wanted.items()]
            if args.get("x-match", "all") == "any":
                ok = any(hits)
            else:
                ok = all(hits)
            if ok:
                out[queue] = None
        return list(out)


class HashRing:
    """Consistent hashing: each queue owns ``weight`` points on a 64-bit ring.

    A key goes to the first point clockwise from its hash. Adding a queue
    takes points (and so keys) only from its new neighbours: about
    ``1 / (n + 1)`` of the keys move, against about ``n / (n + 1)`` with
    ``hash(key) % n``.
    """

    def __init__(self) -> None:
        """Create an empty ring."""
        self.points: list[tuple[int, str]] = []
        self._hashes: list[int] = []

    def add(self, queue: str, weight: int) -> None:
        """Give ``queue`` ``weight`` points."""
        self.points.extend((stable_hash(f"{queue}#{i}"), queue) for i in range(weight))
        self.points.sort()
        self._hashes = [h for h, _ in self.points]

    def remove(self, queue: str) -> None:
        """Take every point of ``queue`` off the ring."""
        self.points = [p for p in self.points if p[1] != queue]
        self._hashes = [h for h, _ in self.points]

    def owner(self, key: str) -> str | None:
        """The queue that owns ``key``, or None on an empty ring."""
        if not self.points:
            return None
        i = bisect.bisect_left(self._hashes, stable_hash(key))
        return self.points[i % len(self.points)][1]

    def queues(self) -> list[str]:
        """Queues on the ring, in name order."""
        return sorted({q for _, q in self.points})


class ConsistentHashExchange(Exchange):
    """One queue per message, chosen by the hash of the routing key (or of a header).

    The binding key is the queue's weight (``"100"`` = 100 points on the
    ring). With ``hash_header`` set, that header is hashed instead of the
    routing key.
    """

    kind = "x-consistent-hash"

    def __init__(self, *args, hash_header: str | None = None, **kw) -> None:
        """Create an empty consistent-hash exchange."""
        super().__init__(*args, **kw)
        self.ring = HashRing()
        self.hash_header = hash_header

    def _add(self, queue, key, args):
        try:
            weight = int(key)
        except ValueError:
            raise PreconditionFailed("a consistent-hash binding key is a weight, such as '100'") from None
        if not 0 < weight <= MAX_WEIGHT or any(q == queue for q, _, _ in self.bindings):
            raise PreconditionFailed(f"one binding per queue, with a weight from 1 to {MAX_WEIGHT}")
        self.ring.add(queue, weight)

    def _remove(self, queue, key, args):
        self.ring.remove(queue)

    def hash_key(self, message: Message) -> str:
        """What is hashed: the routing key, or the configured header."""
        if self.hash_header:
            return str(message.properties.headers.get(self.hash_header, ""))
        return message.routing_key

    def route(self, message):
        owner = self.ring.owner(self.hash_key(message))
        return [owner] if owner else []

    def definition(self):
        d = super().definition()
        d["hash_header"] = self.hash_header
        return d


def make_exchange(name: str, kind: str, durable: bool = True, alternate_exchange: str | None = None,
                  hash_header: str | None = None) -> Exchange:
    """Create an exchange of type ``kind``."""
    for value, what in ((alternate_exchange, "alternate_exchange"), (hash_header, "hash_header")):
        if value is not None:
            check_short(value, what)
    classes = {"direct": DirectExchange, "topic": TopicExchange, "fanout": FanoutExchange,
               "headers": HeadersExchange}
    if kind == "x-consistent-hash":
        return ConsistentHashExchange(name, durable, alternate_exchange, hash_header=hash_header)
    if kind not in classes:
        raise PreconditionFailed(f"unknown exchange type {kind!r}; one of {', '.join(TYPES)}")
    return classes[kind](name, durable, alternate_exchange)
