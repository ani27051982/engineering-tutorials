"""Observer: an in-process publish/subscribe ``EventBus``.

Publishers and subscribers only know the bus and a topic name, never each
other. Guarantees:

* Delivery follows subscription order within a topic.
* Subscribing the same subscriber twice to a topic is ignored (no double delivery).
* Unsubscribing something that is not subscribed is a no-op.
* Publishing iterates over a snapshot, so a subscriber may unsubscribe itself
  (or others) while handling a message without making the bus skip anyone.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any, Protocol


class Subscriber(Protocol):
    """Anything with a ``name`` and an ``on_event`` method can subscribe."""

    name: str

    def on_event(self, topic: str, message: Any) -> None:
        """Handle ``message`` published on ``topic``."""
        ...


class EventBus:
    """Topic-based observer registry."""

    def __init__(self) -> None:
        """Create a bus with no topics."""
        self._subscribers: dict[str, list[Subscriber]] = {}

    def subscribe(self, subscriber: Subscriber, topic: str) -> bool:
        """Subscribe to ``topic``. Returns ``False`` if it was already subscribed."""
        subscribers = self._subscribers.setdefault(topic, [])
        if subscriber in subscribers:
            return False
        subscribers.append(subscriber)
        return True

    def unsubscribe(self, subscriber: Subscriber, topic: str) -> bool:
        """Unsubscribe from ``topic``. Returns ``False`` if it was not subscribed."""
        subscribers = self._subscribers.get(topic, [])
        if subscriber not in subscribers:
            return False
        subscribers.remove(subscriber)
        return True

    def publish(self, topic: str, message: Any) -> int:
        """Deliver ``message`` to every subscriber of ``topic``, in order.

        Returns the number of deliveries (0 when nobody listens). An exception
        raised by a subscriber propagates to the publisher; later subscribers
        do not receive the message (fail fast, keeps the tutorial simple).
        """
        # Copy first: iterating the live list while a handler removes an
        # element shifts the indices and skips the next subscriber.
        snapshot = list(self._subscribers.get(topic, []))
        for subscriber in snapshot:
            subscriber.on_event(topic, message)
        return len(snapshot)

    def subscribers(self, topic: str) -> list[str]:
        """Return the names of ``topic``'s subscribers in delivery order."""
        return [s.name for s in self._subscribers.get(topic, [])]


class RecordingSubscriber:
    """Appends ``"<name>:<message>"`` to a shared log. Used by the fixtures and demos.

    Two recording subscribers are equal when their names are equal, which is
    what makes a duplicate ``subscribe("a", t)`` in the fixture a no-op.
    """

    def __init__(self, name: str, log: list[str]) -> None:
        """Record deliveries into ``log``."""
        self.name = name
        self._log = log

    def on_event(self, topic: str, message: Any) -> None:
        """Record the delivery."""
        self._log.append(f"{self.name}:{message}")

    def __eq__(self, other: object) -> bool:
        return isinstance(other, RecordingSubscriber) and other.name == self.name

    def __hash__(self) -> int:
        return hash(self.name)


class CallbackSubscriber:
    """Adapts a plain function into a :class:`Subscriber`."""

    def __init__(self, name: str, callback: Callable[[str, Any], object]) -> None:
        """Call ``callback(topic, message)`` for each delivery (its return value is ignored)."""
        self.name = name
        self._callback = callback

    def on_event(self, topic: str, message: Any) -> None:
        """Forward the delivery to the callback."""
        self._callback(topic, message)


def main() -> None:
    """Demo: subscribers on topics, duplicate subscribe, unsubscribe during delivery, a failing subscriber.

    Run from ``designpatterns/python``::

        python3 -m behavioral.observer.event_bus
    """
    print("== Observer (EventBus) ==")
    bus = EventBus()
    log: list[str] = []
    billing = RecordingSubscriber("billing", log)
    email = RecordingSubscriber("email", log)
    added = (bus.subscribe(billing, "order.paid"), bus.subscribe(email, "order.paid"))
    print(f"subscribe billing, email to 'order.paid' -> {added}")
    print(f"subscribe billing again -> {bus.subscribe(billing, 'order.paid')} (no double delivery)")
    print(f"publish('order.paid', 'ord-1') -> {bus.publish('order.paid', 'ord-1')} deliveries, log {log}")
    print(f"publish('order.shipped', 'ord-1') -> {bus.publish('order.shipped', 'ord-1')} deliveries (nobody listens)")

    # A one-shot subscriber removes itself while handling the message; the bus
    # iterates over a snapshot, so the subscriber after it is not skipped.
    def once(topic: str, message: object) -> None:
        log.append(f"once:{message}")
        bus.unsubscribe(one_shot, topic)

    one_shot = CallbackSubscriber("once", once)
    audit = RecordingSubscriber("audit", log)
    bus.subscribe(one_shot, "order.paid")
    bus.subscribe(audit, "order.paid")
    log.clear()
    bus.publish("order.paid", "ord-2")
    print(f"publish 'ord-2' with a one-shot subscriber -> log {log}")
    print(f"subscribers('order.paid') now -> {bus.subscribers('order.paid')}")
    print(f"unsubscribe something not subscribed -> {bus.unsubscribe(one_shot, 'order.paid')}")

    def broken(topic: str, message: object) -> None:
        raise RuntimeError("mail server down")

    bus.subscribe(CallbackSubscriber("broken", broken), "order.refunded")
    try:
        bus.publish("order.refunded", "ord-3")
    except RuntimeError as exc:
        print(f"publish to a failing subscriber -> error: {exc} (propagates to the publisher)")


if __name__ == "__main__":
    main()
