"""Dead Letter Queue: park messages that keep failing instead of retrying forever.

Some messages can never be processed as they are: malformed JSON, a product
that does not exist, a bug the message happens to trigger. Retrying such a
*poison message* forever wastes work and, if the queue is processed in order,
blocks every message behind it.

:class:`RetryingConsumer` gives each message at most ``max_attempts``
deliveries. A failed message goes back to the *tail* of the work queue, so the
messages behind it are processed meanwhile. When the last attempt fails, the
message moves to the :class:`DeadLetterQueue` together with the error and the
attempt count, where a human (or an alert) can look at it. After the bug is
fixed, :meth:`DeadLetterQueue.redrive` puts the messages back with a fresh
attempt budget.

Everything is in memory and synchronous; a real broker (SQS, RabbitMQ, Kafka
with a DLQ topic) also adds delays between attempts.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import deque
from collections.abc import Callable
from dataclasses import dataclass
from enum import StrEnum


@dataclass
class QueueMessage:
    """A message in the work queue; ``attempts`` counts deliveries so far."""

    message_id: str
    body: str
    attempts: int = 0


@dataclass(frozen=True)
class DeadLetter:
    """A message that used up its attempts, with the last error."""

    message_id: str
    body: str
    reason: str
    attempts: int


class Outcome(StrEnum):
    """What happened to one delivery."""

    ACKED = "acked"
    """The handler succeeded; the message is gone."""
    RETRIED = "retried"
    """The handler failed; the message went back to the tail of the queue."""
    DEAD_LETTERED = "dead_lettered"
    """The handler failed on the last attempt; the message is in the DLQ."""


@dataclass(frozen=True)
class Delivery:
    """The result of :meth:`RetryingConsumer.process_next`."""

    message_id: str
    outcome: Outcome
    attempt: int


class WorkQueue:
    """A FIFO of messages waiting to be processed."""

    def __init__(self) -> None:
        """Start empty."""
        self._messages: deque[QueueMessage] = deque()

    def publish(self, message_id: str, body: str) -> None:
        """Add a message at the tail. The same id may be published twice (at-least-once)."""
        self._messages.append(QueueMessage(message_id, body))

    def depth(self) -> int:
        """Number of messages waiting."""
        return len(self._messages)

    def take(self) -> QueueMessage | None:
        """Remove and return the head, or ``None`` if empty."""
        return self._messages.popleft() if self._messages else None

    def requeue(self, message: QueueMessage) -> None:
        """Put a message back at the tail, keeping its attempt count."""
        self._messages.append(message)


class DeadLetterQueue:
    """Messages that failed ``max_attempts`` times, in the order they died."""

    def __init__(self) -> None:
        """Start empty."""
        self._entries: list[DeadLetter] = []

    def add(self, letter: DeadLetter) -> None:
        """Park a dead letter."""
        self._entries.append(letter)

    def entries(self) -> list[DeadLetter]:
        """A copy of the dead letters, oldest first."""
        return list(self._entries)

    def size(self) -> int:
        """Number of dead letters."""
        return len(self._entries)

    def redrive(self, into: WorkQueue) -> int:
        """Move every dead letter back to ``into`` with a fresh attempt budget; return the count.

        Call it after fixing whatever made the messages fail; otherwise they
        simply die again after another ``max_attempts`` deliveries.
        """
        count = len(self._entries)
        for letter in self._entries:
            into.requeue(QueueMessage(letter.message_id, letter.body, 0))
        self._entries.clear()
        return count


#: Processes one message; raise to fail it. ``str(error)`` becomes the reason.
Handler = Callable[[QueueMessage], None]


class RetryingConsumer:
    """Delivers messages to ``handler`` with at most ``max_attempts`` tries each."""

    def __init__(self, queue: WorkQueue, dead_letters: DeadLetterQueue, handler: Handler,
                 max_attempts: int) -> None:
        """Consume from ``queue``; park failures in ``dead_letters``.

        Raises:
            ValueError: if ``max_attempts`` is less than 1.
        """
        if max_attempts < 1:
            raise ValueError("max_attempts must be at least 1")
        self._queue = queue
        self._dead_letters = dead_letters
        self._handler = handler
        self._max_attempts = max_attempts
        self._acked: list[str] = []

    def process_next(self) -> Delivery | None:
        """Deliver the head message once; ``None`` if the queue is empty."""
        message = self._queue.take()
        if message is None:
            return None
        message.attempts += 1
        try:
            self._handler(message)
        except Exception as error:  # noqa: BLE001 - every failure counts as an attempt
            if message.attempts >= self._max_attempts:
                self._dead_letters.add(DeadLetter(message.message_id, message.body, str(error), message.attempts))
                return Delivery(message.message_id, Outcome.DEAD_LETTERED, message.attempts)
            # Back of the queue, not the front: the messages behind a poison
            # message keep flowing while it waits for its next attempt.
            self._queue.requeue(message)
            return Delivery(message.message_id, Outcome.RETRIED, message.attempts)
        self._acked.append(message.message_id)
        return Delivery(message.message_id, Outcome.ACKED, message.attempts)

    def drain(self) -> list[Delivery]:
        """Process until the queue is empty; return every delivery in order.

        Always terminates: each message is acked or dead-lettered within
        ``max_attempts`` deliveries.
        """
        deliveries: list[Delivery] = []
        while (delivery := self.process_next()) is not None:
            deliveries.append(delivery)
        return deliveries

    def acked(self) -> list[str]:
        """Ids of successfully processed messages, in processing order."""
        return list(self._acked)


def main() -> None:
    """Demo: a poison message is retried, then parked in the dead letter queue, then redriven after a fix.

    Run from ``designpatterns/python``::

        python3 -m microservices.deadletterqueue.dead_letter_queue
    """
    print("== Dead Letter Queue ==")
    queue = WorkQueue()
    dead_letters = DeadLetterQueue()
    fixed = [False]

    def handler(message: QueueMessage) -> None:
        if message.body == "poison" and not fixed[0]:
            raise ValueError(f"cannot parse {message.body!r}")

    consumer = RetryingConsumer(queue, dead_letters, handler, max_attempts=3)
    for message_id, body in (("m1", "ok"), ("m2", "poison"), ("m3", "ok")):
        queue.publish(message_id, body)
    print(f"publish m1, m2 (poison), m3 -> depth {queue.depth()}")
    # The poison message goes to the back after each failure, so it does not block m3.
    for delivery in consumer.drain():
        print(f"  {delivery.message_id} attempt {delivery.attempt} -> {delivery.outcome}")
    parked = [(d.message_id, d.reason, d.attempts) for d in dead_letters.entries()]
    print(f"acked -> {consumer.acked()}, dead letters -> {parked}")
    print(f"process_next() on an empty queue -> {consumer.process_next()}")
    fixed[0] = True  # the bug in the handler was fixed and deployed
    print(f"redrive -> moved {dead_letters.redrive(queue)}, depth {queue.depth()}, dead letters {dead_letters.size()}")
    print(f"drain -> {[(d.message_id, str(d.outcome), d.attempt) for d in consumer.drain()]}")
    try:
        RetryingConsumer(queue, dead_letters, handler, max_attempts=0)
    except ValueError as exc:
        print(f"RetryingConsumer(max_attempts=0) -> error: {exc}")


if __name__ == "__main__":
    main()
