"""Publish-Subscribe through a broker: asynchronous, buffered fan-out between services.

Compare with the in-process observer (``behavioral/observer``): there,
``publish`` calls every subscriber synchronously, a slow or crashed
subscriber hurts the publisher, and a subscriber that is down misses the
event. Here the broker sits in between:

* each **subscription** has a pattern and **its own queue**; ``publish``
  copies the message into every matching queue (fan-out) and returns at once;
* consumers **pull** with :meth:`PubSubBroker.poll` when they are ready, and
  **acknowledge** with :meth:`PubSubBroker.ack` when they are done;
* a polled message is invisible for ``visibility_timeout_ms``. If it is not
  acknowledged by then (the consumer crashed or was too slow) it is
  **delivered again**, with ``attempt`` one higher. Delivery is therefore
  *at least once*: consumers must be idempotent (see the outbox lesson).

Patterns are dot-separated; ``*`` matches exactly one segment, so
``orders.*`` matches ``orders.created`` but not ``orders.created.eu``.
Behaviour matches ``fixtures/regression/pubsub.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections.abc import Callable
from dataclasses import dataclass


class InvalidTopicError(ValueError):
    """A topic or pattern has an empty segment, or a misplaced ``*``."""


class UnknownSubscriptionError(LookupError):
    """No subscription has this name."""


class DuplicateSubscriptionError(ValueError):
    """A subscription with this name already exists."""


@dataclass(frozen=True)
class Message:
    """A delivered message. ``attempt`` is 1 on the first delivery, 2 on the first redelivery, ..."""

    id: str
    topic: str
    payload: str
    attempt: int


def _validate(name: str, allow_wildcard: bool) -> None:
    for segment in name.split("."):
        if segment == "":
            raise InvalidTopicError(f"empty segment in {name!r}")
        # "orders.cr*" is rejected rather than treated as a prefix match: a
        # wildcard that silently means something else is worse than an error.
        if "*" in segment and (not allow_wildcard or segment != "*"):
            raise InvalidTopicError(f"invalid wildcard in {name!r}")


def topic_matches(pattern: str, topic: str) -> bool:
    """``*`` matches exactly one segment; every other segment must be equal.

    Comparing segment counts first is what stops ``orders.*`` from matching
    ``orders`` or ``orders.created.eu``.
    """
    p, t = pattern.split("."), topic.split(".")
    return len(p) == len(t) and all(a == "*" or a == b for a, b in zip(p, t))


@dataclass
class _Entry:
    """A message copy inside one subscription's queue."""

    id: str
    topic: str
    payload: str
    attempts: int = 0
    visible_at_ms: int = 0  # 0 = visible now; after a poll: poll time + visibility timeout


@dataclass
class _Subscription:
    pattern: str
    queue: list[_Entry]


class PubSubBroker:
    """An in-memory broker with topics, subscriptions, pull, ack and redelivery.

    Thread-safe. The clock is injected, so redelivery is tested without sleeping.
    """

    def __init__(self, visibility_timeout_ms: int, clock: Callable[[], int]) -> None:
        """Create an empty broker.

        Raises:
            ValueError: if ``visibility_timeout_ms < 1``.
        """
        if visibility_timeout_ms < 1:
            raise ValueError("visibility_timeout_ms must be >= 1")
        self._timeout = visibility_timeout_ms
        self._clock = clock
        self._subscriptions: dict[str, _Subscription] = {}
        self._next_id = 0
        self._lock = threading.Lock()

    def subscribe(self, subscription: str, pattern: str) -> None:
        """Create a subscription. Only messages published from now on reach it.

        Raises:
            InvalidTopicError: for an invalid pattern.
            DuplicateSubscriptionError: if the name is taken.
        """
        if not subscription.strip():
            raise ValueError("subscription name must not be blank")
        _validate(pattern, allow_wildcard=True)
        with self._lock:
            if subscription in self._subscriptions:
                raise DuplicateSubscriptionError(subscription)
            self._subscriptions[subscription] = _Subscription(pattern, [])

    def unsubscribe(self, subscription: str) -> bool:
        """Delete a subscription and its queue. Returns ``False`` if it did not exist."""
        with self._lock:
            return self._subscriptions.pop(subscription, None) is not None

    def publish(self, topic: str, payload: str) -> str:
        """Copy the message into every matching subscription's queue.

        Returns:
            The message id (``m1``, ``m2``, ...). With no matching subscription
            the message is dropped: this broker keeps no history.

        Raises:
            InvalidTopicError: for an empty segment or a ``*`` in the topic.
        """
        _validate(topic, allow_wildcard=False)
        with self._lock:
            self._next_id += 1
            message_id = f"m{self._next_id}"
            for sub in self._subscriptions.values():
                if topic_matches(sub.pattern, topic):
                    # A separate entry per queue: acking in one subscription
                    # must not touch the copy in another.
                    sub.queue.append(_Entry(message_id, topic, payload))
            return message_id

    def _get(self, subscription: str) -> _Subscription:
        sub = self._subscriptions.get(subscription)
        if sub is None:
            raise UnknownSubscriptionError(subscription)
        return sub

    def poll(self, subscription: str, max_messages: int) -> list[Message]:
        """Receive up to ``max_messages`` visible messages, oldest first.

        Each one becomes invisible for the visibility timeout. A message whose
        timeout has passed (at exactly the timeout, too) is visible again and,
        being older, comes before newer messages.

        Raises:
            ValueError: if ``max_messages < 1``.
            UnknownSubscriptionError: if the subscription does not exist.
        """
        if max_messages < 1:
            raise ValueError("max_messages must be >= 1")
        with self._lock:
            sub = self._get(subscription)
            now = self._clock()
            out: list[Message] = []
            for entry in sub.queue:
                if len(out) == max_messages:
                    break
                if entry.visible_at_ms <= now:
                    entry.attempts += 1
                    entry.visible_at_ms = now + self._timeout
                    out.append(Message(entry.id, entry.topic, entry.payload, entry.attempts))
            return out

    def ack(self, subscription: str, message_id: str) -> bool:
        """Confirm processing; the message leaves the queue for good.

        Returns:
            ``True`` if the message had been delivered and was still queued;
            ``False`` for an unknown, already acknowledged or never delivered
            message (you cannot acknowledge what you have not received).

        Raises:
            UnknownSubscriptionError: if the subscription does not exist.
        """
        with self._lock:
            sub = self._get(subscription)
            for i, entry in enumerate(sub.queue):
                if entry.id == message_id and entry.attempts >= 1:
                    del sub.queue[i]
                    return True
            return False

    def pending_count(self, subscription: str) -> int:
        """Messages still queued (waiting or in flight).

        Raises:
            UnknownSubscriptionError: if the subscription does not exist.
        """
        with self._lock:
            return len(self._get(subscription).queue)


def main() -> None:
    """Demo: fan-out to subscriptions, wildcard topics, ack, and redelivery after the visibility timeout.

    Time is a fake millisecond clock, so redelivery is deterministic.

    Run from ``designpatterns/python``::

        python3 -m microservices.pubsub.pubsub
    """
    print("== Publish-Subscribe broker ==")
    now = [0]
    broker = PubSubBroker(visibility_timeout_ms=5_000, clock=lambda: now[0])
    broker.subscribe("billing", "orders.created")
    broker.subscribe("analytics", "orders.*")
    first = broker.publish("orders.created", "order 1")
    broker.publish("orders.cancelled", "order 2")
    print(f"publish orders.created ({first}), orders.cancelled -> pending billing "
          f"{broker.pending_count('billing')}, analytics {broker.pending_count('analytics')}")
    print(f"'orders.*' matches 'orders.created.eu'? -> {topic_matches('orders.*', 'orders.created.eu')}")
    billing = broker.poll("billing", 10)
    print(f"billing polls -> {[(m.id, m.payload, m.attempt) for m in billing]}")
    print(f"billing acks {first} -> {broker.ack('billing', first)}; pending {broker.pending_count('billing')}")
    # analytics takes both messages but crashes before acking them.
    taken = broker.poll("analytics", 10)
    print(f"analytics polls -> {[m.id for m in taken]} (no ack: the consumer crashed)")
    print(f"analytics polls again at once -> {broker.poll('analytics', 10)} (still invisible)")
    now[0] = 5_000
    redelivered = broker.poll("analytics", 10)
    print(f"at 5000 ms -> redelivered {[(m.id, m.attempt) for m in redelivered]}")
    print(f"ack a message never delivered to billing -> {broker.ack('billing', 'm99')}")
    try:
        broker.subscribe("billing", "orders.created")
    except DuplicateSubscriptionError as exc:
        print(f"subscribe 'billing' again -> error: DuplicateSubscriptionError {exc}")
    try:
        broker.publish("orders..created", "x")
    except InvalidTopicError as exc:
        print(f"publish('orders..created') -> error: {exc}")


if __name__ == "__main__":
    main()
