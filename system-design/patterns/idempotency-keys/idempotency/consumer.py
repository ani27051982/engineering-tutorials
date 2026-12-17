"""Consumer-side idempotency: the same problem when the duplicate is a message.

Request keys (the rest of this package) protect an API from its *callers*
retrying. A message consumer faces the broker retrying: delivery is at least
once, so a message comes again after a lost acknowledgement, a consumer
crash or a partition rebalance, sometimes many minutes later. Three ways to
consume ``credit account A with amount X`` events:

* :class:`NaiveConsumer` applies every delivery: every duplicate is a double
  effect.
* :class:`DedupeWindowConsumer` records each message id in the same
  transaction as the effect and skips known ids; ids are forgotten after
  ``window_ms`` so the table stays bounded. A duplicate that arrives after
  the window is applied again. Storage grows with the window.
* :class:`ConditionalUpdateConsumer` needs no id table: each event carries
  the account's sequence number and is applied with a conditional update
  (``UPDATE accounts SET balance = balance + x, seq = n WHERE id = a AND seq
  = n - 1``). A duplicate or an old event matches no row and does nothing;
  an event that arrives before its predecessor is refused and redelivered
  later. Storage is one integer per account, whatever the window. This is
  *natural* idempotency: the data itself says whether the effect happened.

:func:`compare` replays one seeded stream of deliveries (duplicates spread
from milliseconds to half an hour, some reordering) through all of them.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import random
from dataclasses import dataclass

from idempotency.clock import FakeClock


@dataclass(frozen=True)
class Message:
    """``credit account`` by ``amount``; ``seq`` is the account's event number (1, 2, ...)."""

    message_id: str
    account: str
    seq: int
    amount: int


class NaiveConsumer:
    """Applies every delivery."""

    name = "naive (no dedupe)"

    def __init__(self, clock: FakeClock) -> None:
        """Start with empty balances."""
        self.clock = clock
        self.balances: dict[str, int] = {}
        self.applied: dict[str, int] = {}
        self.max_rows = 0

    def handle(self, msg: Message) -> str:
        """Apply; returns ``applied``."""
        self.balances[msg.account] = self.balances.get(msg.account, 0) + msg.amount
        self.applied[msg.message_id] = self.applied.get(msg.message_id, 0) + 1
        return "applied"


class DedupeWindowConsumer(NaiveConsumer):
    """Processed-id table written with the effect, ids kept for ``window_ms``."""

    def __init__(self, clock: FakeClock, window_ms: float) -> None:
        """``window_ms``: how long an id is remembered after it was processed."""
        super().__init__(clock)
        self.window_ms = window_ms
        self.name = f"dedupe table, window {_human(window_ms)}"
        self.seen: dict[str, float] = {}  # insertion order is processing order

    def handle(self, msg: Message) -> str:
        """Skip a known id; otherwise apply and record the id in the same step."""
        now = self.clock.now_ms()
        while self.seen:
            oldest, at = next(iter(self.seen.items()))
            if now - at < self.window_ms:
                break
            del self.seen[oldest]
        if msg.message_id in self.seen:
            return "duplicate"
        super().handle(msg)
        self.seen[msg.message_id] = now
        self.max_rows = max(self.max_rows, len(self.seen))
        return "applied"


class ConditionalUpdateConsumer(NaiveConsumer):
    """Apply only if ``seq`` is the next one for the account; no id table."""

    name = "conditional update on the account's sequence"

    def __init__(self, clock: FakeClock) -> None:
        """Every account starts at sequence 0."""
        super().__init__(clock)
        self.seq: dict[str, int] = {}

    def handle(self, msg: Message) -> str:
        """``applied``, ``duplicate`` (seq already applied) or ``early`` (redeliver later)."""
        current = self.seq.get(msg.account, 0)
        if msg.seq <= current:
            return "duplicate"
        if msg.seq > current + 1:
            return "early"
        super().handle(msg)
        self.seq[msg.account] = msg.seq
        self.max_rows = len(self.seq)
        return "applied"


def _human(ms: float) -> str:
    if ms >= 3_600_000:
        return f"{ms / 3_600_000:g} h"
    if ms >= 60_000:
        return f"{ms / 60_000:g} min"
    return f"{ms / 1000:g} s"


def deliveries(messages: int = 2_000, accounts: int = 20, seed: int = 11) -> list[tuple[float, Message]]:
    """A seeded at-least-once delivery schedule ``(time_ms, message)``.

    One message every 500 ms (about 17 minutes in all). 10% are delivered twice: 70% of those copies come
    within 2 s (a lost ack), 20% within 2 minutes (a consumer restart) and 10%
    10 to 30 minutes later (a rebalance replaying an old offset). 3% of first
    deliveries are delayed by up to 5 s, so they can overtake each other.
    """
    rng = random.Random(seed)
    seqs: dict[str, int] = {}
    out: list[tuple[float, Message]] = []
    for i in range(messages):
        account = f"a{rng.randrange(accounts):02d}"
        seqs[account] = seqs.get(account, 0) + 1
        msg = Message(f"m{i:05d}", account, seqs[account], 1 + rng.randrange(100))
        t = i * 500.0
        first = t + (rng.uniform(0, 5_000) if rng.random() < 0.03 else 0)
        out.append((first, msg))
        if rng.random() < 0.10:
            r = rng.random()
            delay = (rng.uniform(10, 2_000) if r < 0.7 else rng.uniform(2_000, 120_000) if r < 0.9
                     else rng.uniform(600_000, 1_800_000))
            out.append((first + delay, msg))
    out.sort(key=lambda d: (d[0], d[1].message_id))
    return out


def run(consumer_factory, schedule: list[tuple[float, Message]], redeliver_ms: float = 1_000) -> dict:
    """Feed ``schedule`` to one consumer; ``early`` messages come back after ``redeliver_ms``."""
    clock = FakeClock(0)
    consumer = consumer_factory(clock)
    heap = [(t, i, m) for i, (t, m) in enumerate(schedule)]
    heapq.heapify(heap)
    counter = len(heap)
    outcomes = {"applied": 0, "duplicate": 0, "early": 0}
    while heap:
        t, _, msg = heapq.heappop(heap)
        clock.set(max(clock.now_ms(), t))
        outcome = consumer.handle(msg)
        outcomes[outcome] += 1
        if outcome == "early":
            counter += 1
            heapq.heappush(heap, (t + redeliver_ms, counter, msg))
    by_account: dict[str, int] = {}
    seen_ids: set[str] = set()
    for _, msg in schedule:
        if msg.message_id not in seen_ids:
            seen_ids.add(msg.message_id)
            by_account[msg.account] = by_account.get(msg.account, 0) + msg.amount
    double = sum(n - 1 for n in consumer.applied.values() if n > 1)
    return {
        "consumer": consumer.name,
        "deliveries": len(schedule),
        "applied": outcomes["applied"],
        "skipped_duplicates": outcomes["duplicate"],
        "redelivered_early": outcomes["early"],
        "double_effects": double,
        "balances_correct": consumer.balances == by_account,
        "max_rows": consumer.max_rows,
    }


def compare(seed: int = 11) -> dict:
    """Every consumer on the same deliveries."""
    schedule = deliveries(seed=seed)
    unique = len({m.message_id for _, m in schedule})
    factories = [
        NaiveConsumer,
        lambda c: DedupeWindowConsumer(c, 10_000),
        lambda c: DedupeWindowConsumer(c, 300_000),
        lambda c: DedupeWindowConsumer(c, 3_600_000),
        ConditionalUpdateConsumer,
    ]
    return {"messages": unique, "deliveries": len(schedule), "duplicates": len(schedule) - unique,
            "consumers": [run(f, schedule) for f in factories]}
