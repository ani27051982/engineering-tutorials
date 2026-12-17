"""Idempotent Consumer: process each message once, even if it arrives twice.

Brokers deliver *at least once*: a consumer that crashes before acknowledging,
or an acknowledgement lost on the network, makes the broker send the same
message again. Charging a customer twice because of that is not acceptable.

The consumer therefore remembers the ids of the messages it has processed and
skips a message whose id it already knows. Two details make or break it:

1. **Same transaction.** The id must be recorded in the *same* transaction as
   the side effect. Record it first and the effect may fail, so the redelivery
   is skipped and the effect is lost (:class:`RecordFirstConsumer` shows that
   bug). Record it after, in a separate step, and a crash in between processes
   the message twice. Here the handler writes through a
   :class:`ConsumerTransaction`, and its writes and the id commit together.
2. **Bounded memory.** Remembering every id forever grows without limit. Ids
   are forgotten ``retention_ms`` after they were processed (injected clock).
   The window must be longer than the broker's longest redelivery delay,
   because a duplicate that arrives after it is processed again.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import OrderedDict
from collections.abc import Callable
from dataclasses import dataclass


@dataclass(frozen=True)
class Message:
    """A delivered message: an id chosen by the sender and a body."""

    message_id: str
    body: str


class ConsumerTransaction:
    """Writes staged by a handler; they become visible only on commit."""

    def __init__(self, committed: dict[str, int]) -> None:
        """Read through to ``committed``; stage writes privately."""
        self._committed = committed
        self._writes: dict[str, int] = {}

    def get(self, key: str) -> int:
        """Current value of ``key`` as this transaction sees it (0 if absent)."""
        return self._writes.get(key, self._committed.get(key, 0))

    def put(self, key: str, value: int) -> None:
        """Stage ``key = value``."""
        self._writes[key] = value

    def writes(self) -> dict[str, int]:
        """The staged writes (used by the consumer to commit them)."""
        return dict(self._writes)


#: Performs the side effect through the transaction; raise to fail.
Handler = Callable[[Message, ConsumerTransaction], None]


class IdempotentMessageConsumer:
    """Runs ``handler`` at most once per message id within the retention window."""

    def __init__(self, handler: Handler, clock: Callable[[], int], retention_ms: int) -> None:
        """Create a consumer with an empty state.

        Raises:
            ValueError: if ``retention_ms`` is not positive.
        """
        if retention_ms <= 0:
            raise ValueError("retention_ms must be positive")
        self._handler = handler
        self._clock = clock
        self._retention_ms = retention_ms
        self._state: dict[str, int] = {}  # the consumer's own data (e.g. account balances)
        # id -> processed_at, in processing order. Times only grow, so the
        # oldest entries are always at the front and expiry stops at the
        # first id that is still fresh.
        self._processed: OrderedDict[str, int] = OrderedDict()
        self._duplicates = 0

    def handle(self, message: Message) -> bool:
        """Process ``message`` unless its id was seen; return whether it was processed.

        If the handler raises, none of its writes are kept, the id is not
        recorded and the error propagates, so a redelivery tries again.
        """
        self._forget_expired()
        if message.message_id in self._processed:
            self._duplicates += 1
            return False
        tx = ConsumerTransaction(self._state)
        self._handler(message, tx)
        # Commit: the effect and the id are recorded in one step. A real
        # service does this with one database transaction (a processed_messages
        # table next to its business tables).
        self._state.update(tx.writes())
        self._processed[message.message_id] = self._clock()
        return True

    def value(self, key: str) -> int:
        """Committed value of ``key`` (0 if absent)."""
        return self._state.get(key, 0)

    def remembered(self) -> int:
        """How many ids are currently remembered (after forgetting expired ones)."""
        self._forget_expired()
        return len(self._processed)

    def duplicates(self) -> int:
        """How many duplicate deliveries were skipped."""
        return self._duplicates

    def _forget_expired(self) -> None:
        now = self._clock()
        while self._processed:
            oldest_id, processed_at = next(iter(self._processed.items()))
            if now - processed_at < self._retention_ms:
                break
            del self._processed[oldest_id]


class RecordFirstConsumer:
    """DO NOT COPY: records the id *before* the side effect.

    If the handler fails after the id was recorded, the broker redelivers the
    message, this consumer sees a known id and skips it: the effect is lost
    for good. Kept so the tests can show the bug next to the fix.
    """

    def __init__(self, handler: Handler) -> None:
        """Wrap ``handler``."""
        self._handler = handler
        self._state: dict[str, int] = {}
        self._processed: set[str] = set()

    def handle(self, message: Message) -> bool:
        """Record the id, then run the handler (the wrong order)."""
        if message.message_id in self._processed:
            return False
        self._processed.add(message.message_id)  # BUG: recorded before the effect succeeded
        tx = ConsumerTransaction(self._state)
        self._handler(message, tx)
        self._state.update(tx.writes())
        return True

    def value(self, key: str) -> int:
        """Committed value of ``key`` (0 if absent)."""
        return self._state.get(key, 0)


def main() -> None:
    """Demo: duplicate deliveries are skipped, a failed handler is retried, ids expire after retention.

    Time is a fake millisecond clock, so the retention window is deterministic.

    Run from ``designpatterns/python``::

        python3 -m microservices.idempotentconsumer.consumer
    """
    print("== Idempotent Consumer ==")
    now = [0]
    fail_next = [False]

    def credit_points(message: Message, tx: ConsumerTransaction) -> None:
        tx.put("points", tx.get("points") + int(message.body))
        if fail_next[0]:
            fail_next[0] = False
            raise ConnectionError("ledger write timed out")

    consumer = IdempotentMessageConsumer(credit_points, clock=lambda: now[0], retention_ms=60_000)
    print(f"handle m1 (+10) -> processed {consumer.handle(Message('m1', '10'))}, points {consumer.value('points')}")
    # At-least-once delivery: the broker sends m1 again; the effect must not double.
    print(f"handle m1 again -> processed {consumer.handle(Message('m1', '10'))}, points {consumer.value('points')}, "
          f"duplicates {consumer.duplicates()}")
    fail_next[0] = True
    try:
        consumer.handle(Message("m2", "5"))
    except ConnectionError as exc:
        print(f"handle m2 (+5) fails -> error: {exc}; points {consumer.value('points')} (no partial write)")
    print(f"redeliver m2 -> processed {consumer.handle(Message('m2', '5'))}, points {consumer.value('points')}")
    print(f"remembered ids -> {consumer.remembered()}")
    now[0] = 60_000
    # After the retention window the id is forgotten, so a very late duplicate is processed again.
    print(f"at 60000 ms remembered ids -> {consumer.remembered()}; m1 again -> processed "
          f"{consumer.handle(Message('m1', '10'))}")

    # Anti-pattern: the id is recorded before the effect, so a failure loses the message.
    broken = RecordFirstConsumer(credit_points)
    fail_next[0] = True
    try:
        broken.handle(Message("m3", "7"))
    except ConnectionError:
        pass
    print(f"RecordFirstConsumer: m3 fails, redelivered -> processed {broken.handle(Message('m3', '7'))}, "
          f"points {broken.value('points')} (the +7 is lost)")


if __name__ == "__main__":
    main()
