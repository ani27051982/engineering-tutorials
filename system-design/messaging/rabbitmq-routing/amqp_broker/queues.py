"""A queue: ordered storage with TTLs, a length limit, priorities and dead-letter settings.

The queue holds two kinds of messages: **ready** (waiting for a consumer) and
**unacked** (delivered, waiting for an ack). This class keeps the ready ones
and the counts; the channel that delivered a message keeps it as unacked.
Everything that decides *where* a message goes next (dead-lettering,
routing) lives in the broker; this class only returns what has to leave.

Queue arguments (``x-`` arguments as in RabbitMQ):

==============================  ===============================================
``x-message-ttl``               per-queue TTL in ms
``x-max-length``                most ready messages
``x-overflow``                  ``drop-head`` (default), ``reject-publish``,
                                ``reject-publish-dlx``; a requeue is never
                                refused, so only ``drop-head`` also trims then
``x-max-priority``              priorities 0..n (a separate FIFO per level)
``x-dead-letter-exchange``      where expired, rejected or dropped messages go
``x-dead-letter-routing-key``   routing key for them (default: their own)
``x-single-active-consumer``    only one consumer receives, the others wait
``x-delivery-limit``            requeues allowed before dead-lettering
``x-queue-type``                ``classic`` or ``quorum`` (here a durable queue
                                on this one node that writes every message;
                                replication is a separate model,
                                :mod:`amqp_broker.replication`)
==============================  ===============================================

**Expiry happens at the head.** A message expires only when it reaches the
head of its queue (and is then dead-lettered with reason ``expired``). With
one per-queue TTL the head is always the oldest, so nothing waits. With
per-message TTLs, a message with a short TTL behind one with a long TTL
stays in the queue past its expiry until the head moves (RabbitMQ documents
the same behaviour for classic queues). A requeued message keeps its
original expiry time.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import deque
from typing import Any

from amqp_broker.model import MAX_TTL_MS, PreconditionFailed, QueuedMessage, check_short

OVERFLOW = ("drop-head", "reject-publish", "reject-publish-dlx")
_INT_ARGS = ("x-message-ttl", "x-max-length", "x-max-priority", "x-delivery-limit")
KNOWN_ARGS = (*_INT_ARGS, "x-overflow", "x-dead-letter-exchange", "x-dead-letter-routing-key",
              "x-single-active-consumer", "x-queue-type")


class Queue:
    """Ready messages and the settings that decide what happens to them."""

    def __init__(self, name: str, durable: bool = False, arguments: dict[str, Any] | None = None) -> None:
        """Validate the arguments and create an empty queue."""
        args = dict(arguments or {})
        unknown = set(args) - set(KNOWN_ARGS)
        if unknown:
            raise PreconditionFailed(f"unknown queue arguments {sorted(unknown)}")
        for name_ in _INT_ARGS:
            v = args.get(name_)
            if v is not None and (not isinstance(v, int) or isinstance(v, bool) or v < 0):
                raise PreconditionFailed(f"{name_} must be a non-negative integer")
        if (args.get("x-message-ttl") or 0) > MAX_TTL_MS:
            raise PreconditionFailed(f"x-message-ttl must be at most {MAX_TTL_MS}")
        for name_ in ("x-dead-letter-exchange", "x-dead-letter-routing-key"):
            if args.get(name_) is not None:
                check_short(args[name_], name_)
        if not isinstance(args.get("x-single-active-consumer", False), bool):
            raise PreconditionFailed("x-single-active-consumer must be true or false")
        self.queue_type = args.get("x-queue-type", "classic")
        if self.queue_type not in ("classic", "quorum"):
            raise PreconditionFailed("x-queue-type must be 'classic' or 'quorum'")
        if self.queue_type == "quorum":
            if not durable:
                raise PreconditionFailed("quorum queues are always durable")
            if "x-max-priority" in args:
                raise PreconditionFailed("this model gives priorities to classic queues only")
        self.overflow = args.get("x-overflow", "drop-head")
        if self.overflow not in OVERFLOW:
            raise PreconditionFailed(f"x-overflow must be one of {', '.join(OVERFLOW)}")
        self.name = name
        self.durable = durable
        self.arguments = args
        self.message_ttl: int | None = args.get("x-message-ttl")
        self.max_length: int | None = args.get("x-max-length")
        self.max_priority: int = args.get("x-max-priority") or 0
        if self.max_priority > 255:
            raise PreconditionFailed("x-max-priority must be at most 255")
        self.dlx: str | None = args.get("x-dead-letter-exchange")
        self.dl_routing_key: str | None = args.get("x-dead-letter-routing-key")
        self.single_active: bool = args.get("x-single-active-consumer", False)
        self.delivery_limit: int | None = args.get("x-delivery-limit")
        self.levels: list[deque[QueuedMessage]] = [deque() for _ in range(self.max_priority + 1)]
        self.ready_count = 0
        self.ready_bytes = 0
        self.unacked_count = 0
        self.unacked_bytes = 0
        self.next_pos = 0
        self.consumers: list = []  # Consumer objects, in subscription order
        self.rr = 0  # round-robin cursor over consumers

    # -- what the broker asks -------------------------------------------------
    def priority_of(self, priority: int | None) -> int:
        """The level a message goes to: 0 without priorities, else clamped to the maximum."""
        if not self.max_priority:
            return 0
        return min(max(priority or 0, 0), self.max_priority)

    def expiry_of(self, now: float, expiration_ms: int | None) -> float | None:
        """The earlier of the queue TTL and the message TTL, as an absolute time."""
        ttls = [t for t in (self.message_ttl, expiration_ms) if t is not None]
        return now + min(ttls) if ttls else None

    def full(self) -> bool:
        """True when one more ready message would pass ``x-max-length``."""
        return self.max_length is not None and self.ready_count >= self.max_length

    def receivers(self) -> list:
        """The consumers that may get messages now: all, or the first with single active consumer."""
        return self.consumers[:1] if self.single_active else self.consumers

    def push(self, entry: QueuedMessage) -> None:
        """Append a new message at the tail of its priority level."""
        entry.pos = self.next_pos
        self.next_pos += 1
        self.levels[entry.priority].append(entry)
        self.ready_count += 1
        self.ready_bytes += entry.message.size

    def drop_head(self) -> QueuedMessage | None:
        """Remove the oldest ready message of the lowest priority (``x-overflow: drop-head``)."""
        for level in self.levels:
            if level:
                return self._pop(level)
        return None

    def expire(self, now: float, strict: bool = False) -> list[QueuedMessage]:
        """Remove expired messages from the head of every level (never from the middle).

        ``strict`` keeps a message whose expiry is exactly ``now``: the
        broker uses it just before handing messages to consumers, so a
        message with a TTL of 0 is still delivered when a consumer is ready
        at the moment it arrives (and expires otherwise).
        """
        out = []
        for level in self.levels:
            while level and level[0].expires_at is not None and (
                    level[0].expires_at < now or (not strict and level[0].expires_at == now)):
                out.append(self._pop(level))
        return out

    def take(self) -> QueuedMessage | None:
        """The next message to deliver: highest priority first, FIFO within a priority."""
        for level in reversed(self.levels):
            if level:
                return self._pop(level)
        return None

    def requeue(self, entry: QueuedMessage) -> None:
        """Put a returned message back at its original position among the ready ones."""
        level = self.levels[entry.priority]
        i = 0
        for i, other in enumerate(level):  # noqa: B007 - i is used after the loop
            if other.pos > entry.pos:
                break
        else:
            i = len(level)
        level.insert(i, entry)
        self.ready_count += 1
        self.ready_bytes += entry.message.size

    def purge(self) -> list[QueuedMessage]:
        """Remove every ready message."""
        out = [e for level in self.levels for e in level]
        for level in self.levels:
            level.clear()
        self.ready_count = 0
        self.ready_bytes = 0
        return out

    def ready(self) -> list[QueuedMessage]:
        """Ready messages in delivery order (for inspection and tests)."""
        return [e for level in reversed(self.levels) for e in level]

    def _pop(self, level: deque[QueuedMessage]) -> QueuedMessage:
        entry = level.popleft()
        self.ready_count -= 1
        self.ready_bytes -= entry.message.size
        return entry

    def stats(self) -> dict[str, Any]:
        """Depth, unacked, consumers: what ``GET /queues/<name>`` shows."""
        return {"name": self.name, "type": self.queue_type, "durable": self.durable, "ready": self.ready_count,
                "unacked": self.unacked_count, "consumers": len(self.consumers), "arguments": self.arguments}

    def definition(self) -> dict[str, Any]:
        """What a restart re-creates."""
        return {"name": self.name, "durable": self.durable, "arguments": dict(self.arguments)}
