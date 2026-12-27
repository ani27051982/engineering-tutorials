"""The broker's disk: persistent messages of durable queues, written in fsync batches.

Only a **persistent** message (``delivery_mode`` 2) in a **durable** queue is
written (a quorum queue writes every message). Writes and acks go into a
buffer that is flushed every ``fsync_interval_ms``, because one fsync per
message would cap a disk at a few thousand messages per second. A crash loses
the buffer: messages written in the last batch are gone, and acks of the
last batch are forgotten, so those messages come back after the restart
(duplicates for the consumer). Publisher confirms for persistent messages are
sent only after the flush, which is how a publisher learns which messages are
safe.

With ``fsync_interval_ms=0`` every write is flushed at once (what the HTTP
server of ``make run`` uses).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import OrderedDict

from amqp_broker.model import QueuedMessage


class MessageStore:
    """A write-behind buffer in front of a durable map ``queue -> {uid: message copy}``."""

    def __init__(self, fsync_interval_ms: float = 0) -> None:
        """Create an empty store that flushes every ``fsync_interval_ms``."""
        self.fsync_interval_ms = fsync_interval_ms
        self.pending_enqueues: OrderedDict[int, tuple[str, QueuedMessage]] = OrderedDict()
        self.pending_acks: list[tuple[str, int]] = []
        self.disk: dict[str, OrderedDict[int, QueuedMessage]] = {}
        self.last_flush = 0.0
        self.fsyncs = 0
        self.lost_in_crash = 0  # buffered writes lost by the last crash

    def write_enqueue(self, queue: str, entry: QueuedMessage) -> None:
        """Buffer a persistent message copy."""
        self.pending_enqueues[entry.uid] = (queue, entry)

    def write_ack(self, queue: str, entry: QueuedMessage) -> None:
        """The copy left the queue (acked, dropped, dead-lettered)."""
        if self.pending_enqueues.pop(entry.uid, None) is not None:
            return  # gone before it reached the disk: nothing to write
        if entry.on_disk:
            self.pending_acks.append((queue, entry.uid))

    def due(self, now: float) -> bool:
        """True when a flush is due (always, with an interval of 0)."""
        return bool(self.pending_enqueues or self.pending_acks) and now - self.last_flush >= self.fsync_interval_ms

    def flush(self, now: float) -> list[QueuedMessage]:
        """Apply the buffer to the disk (one fsync). Returns the copies that just became durable."""
        written = []
        for uid, (queue, entry) in self.pending_enqueues.items():
            self.disk.setdefault(queue, OrderedDict())[uid] = entry
            entry.on_disk = True
            written.append(entry)
        for queue, uid in self.pending_acks:
            self.disk.get(queue, {}).pop(uid, None)
        if self.pending_enqueues or self.pending_acks:
            self.fsyncs += 1
        self.pending_enqueues.clear()
        self.pending_acks.clear()
        self.last_flush = now
        return written

    def crash(self) -> None:
        """The process died: the buffer is lost, the disk stays."""
        self.lost_in_crash = len(self.pending_enqueues)
        self.pending_enqueues.clear()
        self.pending_acks.clear()

    def recover(self, queue: str) -> list[QueuedMessage]:
        """Copies of ``queue`` that were on disk, oldest position first."""
        return sorted(self.disk.get(queue, {}).values(), key=lambda e: e.pos)

    def drop_queue(self, queue: str) -> list[QueuedMessage]:
        """A deleted queue takes its messages with it. Returns the copies that were still in the buffer."""
        self.disk.pop(queue, None)
        dropped = [entry for q, entry in self.pending_enqueues.values() if q == queue]
        for entry in dropped:
            del self.pending_enqueues[entry.uid]
        return dropped

    def messages_on_disk(self) -> int:
        """Total copies on disk (for tests)."""
        return sum(len(d) for d in self.disk.values())
