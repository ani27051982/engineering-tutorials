"""The data that moves through the broker: messages, their copies in queues, deliveries.

AMQP 0-9-1 separates three things that are easy to blur:

* a **message** as the publisher sent it: exchange, routing key, body and
  properties (``delivery_mode`` 2 = persistent, ``priority``, ``expiration``
  for a per-message TTL, ``message_id``, ``correlation_id`` and ``headers``);
* one **copy of it in a queue** (:class:`QueuedMessage`): a fanout to three
  queues makes three copies, each with its own position, expiry time,
  redelivered flag and delivery count;
* a **delivery** of a copy to a consumer on a channel, identified by a
  ``delivery_tag`` that only means something on that channel.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from dataclasses import dataclass, field, replace
from typing import Any

TRANSIENT = 1
PERSISTENT = 2


class BrokerError(Exception):
    """Base class of the errors a client can see."""


class NotFound(BrokerError):
    """An exchange or queue that does not exist (AMQP 404 NOT_FOUND, closes the channel)."""


class PreconditionFailed(BrokerError):
    """A redeclaration with other arguments, or a bad argument (AMQP 406)."""


class Conflict(PreconditionFailed):
    """A redeclaration with other settings than the existing exchange or queue."""


class UnknownDeliveryTag(BrokerError):
    """An ack or nack for a tag that is not outstanding on this channel (AMQP 406)."""


class ConnectionBlocked(BrokerError):
    """A memory alarm is on: publishing connections are blocked until it clears."""


class BrokerDown(BrokerError):
    """The broker process is not running (the connection was lost)."""


@dataclass(frozen=True)
class Properties:
    """The message properties this lesson uses (a subset of AMQP basic properties)."""

    delivery_mode: int = TRANSIENT
    priority: int | None = None
    expiration_ms: int | None = None
    message_id: str | None = None
    correlation_id: str | None = None
    headers: dict[str, Any] = field(default_factory=dict)

    @property
    def persistent(self) -> bool:
        """True when ``delivery_mode`` is 2."""
        return self.delivery_mode == PERSISTENT

    def with_headers(self, headers: dict[str, Any], expiration_ms: int | None) -> "Properties":
        """A copy with other headers and expiration (used when dead-lettering)."""
        return replace(self, headers=headers, expiration_ms=expiration_ms)

    def view(self) -> dict[str, Any]:
        """JSON-friendly form."""
        out: dict[str, Any] = {"delivery_mode": self.delivery_mode}
        for name in ("priority", "expiration_ms", "message_id", "correlation_id"):
            value = getattr(self, name)
            if value is not None:
                out[name] = value
        if self.headers:
            out["headers"] = self.headers
        return out

    @classmethod
    def parse(cls, raw: dict[str, Any] | None) -> "Properties":
        """Build from a JSON object; unknown fields are refused so typos are visible."""
        raw = dict(raw or {})
        allowed = {"delivery_mode", "priority", "expiration_ms", "message_id", "correlation_id", "headers"}
        unknown = set(raw) - allowed
        if unknown:
            raise PreconditionFailed(f"unknown properties {sorted(unknown)}")
        mode = raw.get("delivery_mode", TRANSIENT)
        if mode not in (TRANSIENT, PERSISTENT):
            raise PreconditionFailed("delivery_mode must be 1 (transient) or 2 (persistent)")
        for name in ("priority", "expiration_ms"):
            value = raw.get(name)
            if value is not None and (not isinstance(value, int) or isinstance(value, bool) or value < 0):
                raise PreconditionFailed(f"{name} must be a non-negative integer")
        headers = raw.get("headers")
        headers = {} if headers is None else headers
        if not isinstance(headers, dict):
            raise PreconditionFailed("headers must be an object")
        return cls(mode, raw.get("priority"), raw.get("expiration_ms"), raw.get("message_id"),
                   raw.get("correlation_id"), headers)


@dataclass(frozen=True)
class Message:
    """A published message. ``seq`` is a broker-wide publish counter (for ordering checks)."""

    exchange: str
    routing_key: str
    body: bytes
    properties: Properties
    seq: int
    published_at: float

    @property
    def size(self) -> int:
        """Bytes the body takes (what memory accounting counts)."""
        return len(self.body)


@dataclass(eq=False)
class QueuedMessage:
    """One copy of a message in one queue."""

    uid: int  # unique per copy, broker-wide (the store and the unacked maps use it)
    pos: int  # position in its queue at enqueue time: a requeue goes back here
    message: Message
    enqueued_at: float
    expires_at: float | None
    priority: int = 0
    redelivered: bool = False
    deliveries: int = 0
    returns: int = 0  # times it was requeued (nack/reject with requeue, channel closed)
    confirm: Any = None  # PendingConfirm waiting for this copy to reach disk, if any
    on_disk: bool = False


@dataclass(frozen=True)
class Delivery:
    """What a consumer receives: ``basic.deliver`` (push) or ``basic.get-ok`` (pull)."""

    delivery_tag: int
    consumer_tag: str | None
    queue: str
    exchange: str
    routing_key: str
    body: bytes
    properties: Properties
    redelivered: bool
    seq: int
    uid: int

    def view(self) -> dict[str, Any]:
        """JSON-friendly form (the body as UTF-8 text, replaced where it is not)."""
        return {"delivery_tag": self.delivery_tag, "queue": self.queue, "exchange": self.exchange,
                "routing_key": self.routing_key, "body": self.body.decode("utf-8", "replace"),
                "properties": self.properties.view(), "redelivered": self.redelivered}


@dataclass
class PublishResult:
    """The outcome of one publish, as the publisher can observe it.

    ``confirm`` is ``None`` without publisher confirms, else ``"ack"``,
    ``"nack"`` (a queue refused it: ``x-overflow: reject-publish``) or
    ``"pending"`` (a persistent message is waiting for its fsync).
    """

    seq: int
    routed: list[str]
    returned: bool = False
    via_alternate: bool = False
    rejected_by: list[str] = field(default_factory=list)
    confirm: str | None = None

    def view(self) -> dict[str, Any]:
        """JSON-friendly form."""
        return {"seq": self.seq, "routed": self.routed, "returned": self.returned,
                "via_alternate": self.via_alternate, "rejected_by": self.rejected_by, "confirm": self.confirm}
