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
from functools import cached_property
from typing import Any

TRANSIENT = 1
PERSISTENT = 2

#: AMQP sends names and keys as "short strings": one length byte, so at most 255 bytes of UTF-8.
MAX_SHORT_BYTES = 255
#: Longest TTL accepted (about 49 days; RabbitMQ has the same limit).
MAX_TTL_MS = 4_294_967_295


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


class ChannelClosed(BrokerError):
    """The channel was closed, or died with the broker: its delivery tags mean nothing any more (AMQP 504)."""


class ConnectionBlocked(BrokerError):
    """A memory alarm is on: publishing connections are blocked until it clears."""


class BrokerDown(BrokerError):
    """The broker process is not running (the connection was lost)."""


def check_short(value: Any, what: str) -> str:
    """Refuse a name or key that is not text or does not fit an AMQP short string."""
    if not isinstance(value, str):
        raise PreconditionFailed(f"{what} must be a string")
    try:
        size = len(value.encode())
    except UnicodeEncodeError:  # half of a surrogate pair is not text
        raise PreconditionFailed(f"{what} is not valid text") from None
    if size > MAX_SHORT_BYTES:
        raise PreconditionFailed(f"{what} must be at most {MAX_SHORT_BYTES} bytes")
    return value


def _check_x_death(value: Any) -> None:
    """The broker reads ``x-death`` when it dead-letters, so a header of another shape is refused up front."""
    ok = isinstance(value, list) and all(
        isinstance(d, dict) and isinstance(d.get("queue"), str) and isinstance(d.get("reason"), str)
        and isinstance(d.get("count"), int) and not isinstance(d["count"], bool) and d["count"] > 0 for d in value)
    if not ok:
        raise PreconditionFailed("x-death must be a list of objects with queue, reason and a positive count")


@dataclass(frozen=True)
class Properties:
    """The message properties this lesson uses (a subset of AMQP basic properties)."""

    delivery_mode: int = TRANSIENT
    priority: int | None = None
    expiration_ms: int | None = None
    message_id: str | None = None
    correlation_id: str | None = None
    headers: dict[str, Any] = field(default_factory=dict)

    def __post_init__(self) -> None:
        """A client may copy ``x-death`` from a delivery (to park it), so it is checked, not forbidden."""
        if "x-death" in self.headers:
            _check_x_death(self.headers["x-death"])

    @cached_property
    def headers_size(self) -> int:
        """Bytes the headers take, written out as text (computed once: every copy shares it)."""
        return len(repr(self.headers).encode("utf-8", "replace")) if self.headers else 0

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
        if raw is not None and not isinstance(raw, dict):
            raise PreconditionFailed("properties must be an object")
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
        if (raw.get("expiration_ms") or 0) > MAX_TTL_MS:
            raise PreconditionFailed(f"expiration_ms must be at most {MAX_TTL_MS}")
        for name in ("message_id", "correlation_id"):
            if raw.get(name) is not None:
                check_short(raw[name], name)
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
        """Bytes of body and headers (what memory accounting counts)."""
        return len(self.body) + self.properties.headers_size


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
