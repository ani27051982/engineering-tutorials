"""An in-process AMQP 0-9-1 style broker: exchanges, bindings, queues, channels, consumers.

This is the code the HTTP API, the worked examples and the simulation all
drive. It is single node and in memory, with a modelled disk
(:class:`~amqp_broker.store.MessageStore`). What it implements:

* **publish**: route through the exchange (following ``alternate-exchange``
  when nothing matches), put one copy in every matched queue, apply
  ``x-max-length`` with its overflow mode, and answer with a
  :class:`~amqp_broker.model.PublishResult`. ``mandatory`` makes an
  unroutable message come back as a return instead of vanishing.
* **publisher confirms** (``confirm_select``): an ack once every copy is safe
  (in memory for a transient message, fsynced for a persistent message in a
  durable queue), a nack when a queue refused it (``reject-publish``).
* **consume**: push deliveries to consumers round robin, never more than
  ``prefetch`` unacked per consumer (``basic.qos``; 0 means unlimited);
  ``basic_get`` pulls one. Manual ``ack`` / ``nack`` / ``reject`` (with or
  without requeue), ``multiple``, and the ``redelivered`` flag on anything
  that comes back. ``x-single-active-consumer`` delivers to one consumer only.
* **dead-lettering**: expired, rejected, dropped by ``x-max-length`` or past
  ``x-delivery-limit``, republished to ``x-dead-letter-exchange`` with an
  ``x-death`` history (one entry per queue and reason, with a count).
* **memory alarm**: above ``memory_high_watermark_bytes`` of message bodies and
  headers, publishing raises :class:`~amqp_broker.model.ConnectionBlocked` until
  consumers bring it back down.
* **crash and restart**: in-memory state is lost; durable exchanges, queues
  and bindings come back with the persistent messages that reached the disk.

Every public method takes the broker lock, so the threaded HTTP server can
share one broker.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import itertools
import logging
import threading
from collections import deque
from typing import Any, Callable

from amqp_broker.clock import Clock, SystemClock
from amqp_broker.exchanges import Exchange, make_exchange
from amqp_broker.metrics import Registry, log_event
from amqp_broker.model import (
    BrokerDown,
    ChannelClosed,
    Conflict,
    ConnectionBlocked,
    Delivery,
    Message,
    NotFound,
    PreconditionFailed,
    Properties,
    PublishResult,
    QueuedMessage,
    UnknownDeliveryTag,
    check_short,
)
from amqp_broker.queues import Queue
from amqp_broker.store import MessageStore

LOGGER = logging.getLogger("amqp_broker")


class RateMeter:
    """Events per second over the last ``window_s`` whole seconds (for the rate gauges)."""

    def __init__(self, clock: Clock, window_s: int = 10) -> None:
        """Count into one bucket per second."""
        self.clock = clock
        self.window_s = window_s
        self.buckets: dict[int, int] = {}

    def mark(self, n: int = 1) -> None:
        """Record ``n`` events now."""
        sec = int(self.clock.now_ms() // 1000)
        self.buckets[sec] = self.buckets.get(sec, 0) + n
        if len(self.buckets) > self.window_s + 2:
            for old in [s for s in self.buckets if s < sec - self.window_s]:
                del self.buckets[old]

    def rate(self) -> float:
        """Average per second over the last ``window_s`` completed seconds."""
        sec = int(self.clock.now_ms() // 1000)
        total = sum(n for s, n in self.buckets.items() if sec - self.window_s <= s < sec)
        return total / self.window_s


class PendingConfirm:
    """A publish waiting for its persistent copies to reach the disk (``waiting`` counts them)."""

    __slots__ = ("channel", "seq", "waiting", "published_at", "done")

    def __init__(self, channel: "Channel", seq: int, published_at: float) -> None:
        self.channel = channel
        self.seq = seq
        self.waiting = 0
        self.published_at = published_at
        self.done = False


class Consumer:
    """A subscription of one channel to one queue. Deliveries land in ``inbox``."""

    def __init__(self, tag: str, queue: str, channel: "Channel", prefetch: int, auto_ack: bool,
                 on_delivery: Callable[[Delivery], None] | None) -> None:
        self.tag = tag
        self.queue = queue
        self.channel = channel
        self.prefetch = prefetch
        self.auto_ack = auto_ack
        self.on_delivery = on_delivery
        self.inbox: deque[Delivery] = deque()
        self.unacked = 0
        self.delivered = 0
        self.active = True

    def has_capacity(self) -> bool:
        """May the broker push one more message to this consumer?"""
        return self.auto_ack or self.prefetch == 0 or self.unacked < self.prefetch

    def next(self) -> Delivery | None:
        """Take the oldest delivery the application has not processed yet."""
        return self.inbox.popleft() if self.inbox else None


class Channel:
    """A client channel: delivery tags, unacked messages, prefetch, confirms and returns."""

    def __init__(self, broker: "Broker", channel_id: int) -> None:
        self.broker = broker
        self.id = channel_id
        self.prefetch = 0
        self.next_tag = 1
        self.unacked: dict[int, tuple[Queue, QueuedMessage, Consumer | None]] = {}
        self.confirm_mode = False
        self.next_seq = 1
        # Both grow until the application empties them, like the inbox of a consumer.
        self.confirms: list[tuple[int, str]] | deque = []  # (seq, "ack" | "nack") in the order they were sent
        self.returns: list[Message] | deque = []
        self.on_confirm: Callable[[int, str], None] | None = None
        self.consumers: dict[str, Consumer] = {}
        self.open = True

    # Thin wrappers so client code reads like an AMQP client library.
    def basic_qos(self, prefetch_count: int) -> None:
        """Prefetch for consumers started on this channel afterwards (0 = unlimited)."""
        if prefetch_count < 0:
            raise PreconditionFailed("prefetch must be >= 0")
        self.prefetch = prefetch_count

    def confirm_select(self) -> None:
        """Turn on publisher confirms for this channel."""
        self.confirm_mode = True

    def basic_publish(self, exchange: str, routing_key: str, body: bytes | str, properties: Properties | None = None,
                      mandatory: bool = False) -> PublishResult:
        """Publish one message."""
        return self.broker.publish(exchange, routing_key, body, properties, mandatory, channel=self)

    def basic_consume(self, queue: str, consumer_tag: str | None = None, auto_ack: bool = False,
                      on_delivery: Callable[[Delivery], None] | None = None) -> Consumer:
        """Subscribe to ``queue``."""
        return self.broker.consume(self, queue, consumer_tag, auto_ack, on_delivery)

    def basic_cancel(self, consumer_tag: str) -> None:
        """Stop a consumer (its unacked messages stay unacked on this channel)."""
        self.broker.cancel(self, consumer_tag)

    def basic_get(self, queue: str, auto_ack: bool = False) -> Delivery | None:
        """Pull one message, or None when the queue has none ready."""
        return self.broker.get(self, queue, auto_ack)

    def basic_ack(self, delivery_tag: int, multiple: bool = False) -> None:
        """Acknowledge one delivery (or every one up to it)."""
        self.broker.ack(self, delivery_tag, multiple)

    def basic_nack(self, delivery_tag: int, multiple: bool = False, requeue: bool = True) -> None:
        """Negative acknowledgement: requeue, or dead-letter (reason ``rejected``)."""
        self.broker.nack(self, delivery_tag, multiple, requeue)

    def basic_reject(self, delivery_tag: int, requeue: bool = True) -> None:
        """``nack`` of exactly one delivery."""
        self.broker.nack(self, delivery_tag, False, requeue)

    def close(self) -> None:
        """Close the channel: every unacked message goes back to its queue, redelivered."""
        self.broker.close_channel(self)


class Broker:
    """One broker node. See the module docstring for what it does."""

    def __init__(self, clock: Clock | None = None, registry: Registry | None = None, fsync_interval_ms: float = 0,
                 memory_high_watermark_bytes: int | None = None, name: str = "rabbit@node1") -> None:
        """Create a broker with only the default exchange."""
        self.clock = clock or SystemClock()
        self.name = name
        self.registry = registry or Registry()
        self.store = MessageStore(fsync_interval_ms)
        self.memory_high_watermark_bytes = memory_high_watermark_bytes
        self.exchanges: dict[str, Exchange] = {}
        self.queues: dict[str, Queue] = {}
        self.channels: dict[int, Channel] = {}
        self.bindings: list[tuple[str, str, str, dict[str, Any]]] = []  # (exchange, queue, key, args)
        self.alive = True
        self.alarm = False
        self.alarm_listeners: list[Callable[[bool], None]] = []
        self._lock = threading.RLock()
        self._uids = itertools.count(1)
        self._seqs = itertools.count(1)
        self._channel_ids = itertools.count(1)
        self._ctags = itertools.count(1)
        self.publish_rate = RateMeter(self.clock)
        self.deliver_rate = RateMeter(self.clock)
        self._register_metrics()

    # ------------------------------------------------------------------ metrics
    def _register_metrics(self) -> None:
        r = self.registry
        self.m_published = r.counter("amqp_messages_published_total", "Messages published, by exchange.",
                                     ["exchange"])
        self.m_enqueued = r.counter("amqp_messages_enqueued_total", "Message copies put in a queue.", ["queue"])
        self.m_unroutable = r.counter("amqp_messages_unroutable_total",
                                      "Messages that matched no queue (returned to a mandatory publisher, or dropped).",
                                      ["result"])
        self.m_alternate = r.counter("amqp_messages_alternate_total",
                                     "Messages routed by an alternate exchange because nothing else matched.")
        self.m_delivered = r.counter("amqp_messages_delivered_total", "Deliveries to consumers or basic.get.",
                                     ["queue"])
        self.m_redelivered = r.counter("amqp_messages_redelivered_total",
                                       "Deliveries with the redelivered flag set.", ["queue"])
        self.m_acked = r.counter("amqp_messages_acked_total", "Acknowledged deliveries.", ["queue"])
        self.m_requeued = r.counter("amqp_messages_requeued_total",
                                    "Messages put back in their queue (nack or reject with requeue, channel closed).",
                                    ["queue"])
        self.m_dead = r.counter("amqp_messages_dead_lettered_total", "Messages sent to a dead-letter exchange.",
                                ["queue", "reason"])
        self.m_dropped = r.counter("amqp_messages_dropped_total",
                                   "Messages removed for good: no dead-letter exchange, a dead-letter cycle, or no "
                                   "queue that took the dead letter.",
                                   ["queue", "reason"])
        self.m_rejected = r.counter("amqp_publish_rejected_total",
                                    "Publishes refused by a full queue with x-overflow reject-publish.", ["queue"])
        self.m_confirms = r.counter("amqp_confirms_total", "Publisher confirms sent.", ["result"])
        self.m_blocked = r.counter("amqp_publish_blocked_total", "Publishes refused because a memory alarm is on.")
        self.m_confirm_latency = r.histogram("amqp_confirm_latency_seconds", "Publish to publisher confirm.")
        r.counter("amqp_fsyncs_total", "Batched fsyncs of the message store.", fn=lambda: self.store.fsyncs)
        self.g_ready = r.gauge("amqp_queue_messages_ready", "Messages waiting for a consumer.", ["queue"])
        self.g_unacked = r.gauge("amqp_queue_messages_unacked", "Messages delivered and not yet acknowledged.",
                                 ["queue"])
        self.g_consumers = r.gauge("amqp_queue_consumers", "Consumers subscribed.", ["queue"])
        r.gauge("amqp_memory_used_bytes", "Bytes of bodies and headers held in queues (ready, unacked).",
                fn=self.memory_used)
        r.gauge("amqp_memory_alarm", "1 while the memory alarm blocks publishers.", fn=lambda: float(self.alarm))
        r.gauge("amqp_publish_rate_per_second", "Messages published per second, last 10 s.",
                fn=self.publish_rate.rate)
        r.gauge("amqp_deliver_rate_per_second", "Messages delivered per second, last 10 s.",
                fn=self.deliver_rate.rate)
        r.before_expose(self._refresh_gauges)

    def _refresh_gauges(self) -> None:
        with self._lock:
            queues = list(self.queues.values())
            self.g_ready.replace((q.ready_count, {"queue": q.name}) for q in queues)
            self.g_unacked.replace((q.unacked_count, {"queue": q.name}) for q in queues)
            self.g_consumers.replace((len(q.consumers), {"queue": q.name}) for q in queues)

    def _log(self, event: str, correlation_id: str | None, **fields: Any) -> None:
        if LOGGER.isEnabledFor(logging.INFO):
            log_event(LOGGER, event, correlation_id, broker=self.name, **fields)

    # ------------------------------------------------------------------ topology
    def channel(self) -> Channel:
        """Open a channel."""
        with self._lock:
            self._check_alive()
            ch = Channel(self, next(self._channel_ids))
            self.channels[ch.id] = ch
            return ch

    def declare_exchange(self, name: str, kind: str, durable: bool = True, alternate_exchange: str | None = None,
                         hash_header: str | None = None) -> Exchange:
        """Create an exchange, or check that an existing one has the same settings."""
        with self._lock:
            self._check_alive()
            if not name or name.startswith("amq."):
                raise PreconditionFailed("exchange names '' and 'amq.*' are reserved")
            check_short(name, "exchange name")
            ex = make_exchange(name, kind, durable, alternate_exchange, hash_header)
            old = self.exchanges.get(name)
            if old is not None:
                if old.definition() != ex.definition():
                    raise Conflict(f"exchange {name!r} exists with other settings")
                return old
            self.exchanges[name] = ex
            return ex

    def declare_queue(self, name: str, durable: bool = False, arguments: dict[str, Any] | None = None) -> Queue:
        """Create a queue, or check that an existing one has the same settings."""
        with self._lock:
            self._check_alive()
            if not name:
                raise PreconditionFailed("a queue needs a name")
            check_short(name, "queue name")
            q = Queue(name, durable, arguments)
            old = self.queues.get(name)
            if old is not None:
                if old.definition() != q.definition():
                    raise Conflict(f"queue {name!r} exists with other settings")
                return old
            self.queues[name] = q
            return q

    def delete_queue(self, name: str) -> int:
        """Delete a queue and its bindings; returns how many ready messages it held."""
        with self._lock:
            q = self._queue(name)
            n = q.ready_count
            for ex in self.exchanges.values():
                ex.unbind_queue(name)
            self.bindings = [b for b in self.bindings if b[1] != name]
            for c in list(q.consumers):
                c.active = False
            del self.queues[name]
            now = self.clock.now_ms()
            for entry in self.store.drop_queue(name):
                self._settle(entry, now)  # its publisher must not wait for a write that will never happen
            self._check_alarm()
            return n

    def bind(self, exchange: str, queue: str, routing_key: str = "", arguments: dict[str, Any] | None = None) -> None:
        """Bind ``queue`` to ``exchange``."""
        with self._lock:
            self._check_alive()
            ex = self._exchange(exchange)
            self._queue(queue)
            check_short(routing_key, "routing_key")
            ex.bind(queue, routing_key, arguments)
            b = (exchange, queue, routing_key, dict(arguments or {}))
            if b not in self.bindings:
                self.bindings.append(b)

    def unbind(self, exchange: str, queue: str, routing_key: str = "", arguments: dict[str, Any] | None = None) -> bool:
        """Remove a binding; returns whether it existed."""
        with self._lock:
            ex = self._exchange(exchange)
            found = ex.unbind(queue, routing_key, arguments)
            b = (exchange, queue, routing_key, dict(arguments or {}))
            if b in self.bindings:
                self.bindings.remove(b)
            return found

    def _exchange(self, name: str) -> Exchange:
        ex = self.exchanges.get(name)
        if ex is None:
            raise NotFound(f"no exchange {name!r}")
        return ex

    def _queue(self, name: str) -> Queue:
        q = self.queues.get(name)
        if q is None:
            raise NotFound(f"no queue {name!r}")
        return q

    def _check_alive(self) -> None:
        if not self.alive:
            raise BrokerDown(f"{self.name} is down")

    def _check_open(self, channel: Channel) -> None:
        """A channel that was closed or died in a crash must not touch the queues again."""
        self._check_alive()
        if not channel.open:
            raise ChannelClosed(f"channel {channel.id} is closed")

    # ------------------------------------------------------------------ publish
    def publish(self, exchange: str, routing_key: str, body: bytes | str, properties: Properties | None = None,
                mandatory: bool = False, channel: Channel | None = None) -> PublishResult:
        """Route and enqueue one message. See :class:`~amqp_broker.model.PublishResult`."""
        with self._lock:
            self._check_alive()
            if channel is not None:
                self._check_open(channel)
            check_short(routing_key, "routing_key")
            if self.alarm:
                self.m_blocked.inc()
                raise ConnectionBlocked("memory alarm: publishers are blocked")
            if exchange and exchange not in self.exchanges:
                raise NotFound(f"no exchange {exchange!r}")
            now = self.clock.now_ms()
            self._maintain(now)
            body = body.encode() if isinstance(body, str) else bytes(body)
            props = properties or Properties()
            msg = Message(exchange, routing_key, body, props, next(self._seqs), now)
            self.m_published.inc(exchange=exchange or "(default)")
            self.publish_rate.mark()
            pending = None
            seq = 0
            if channel is not None and channel.confirm_mode:
                seq = channel.next_seq
                channel.next_seq += 1
                pending = PendingConfirm(channel, seq, now)
                pending.waiting = 1  # held by this call, so no confirm goes out before every queue was tried
            queues, via_ae = self._route(exchange, msg)
            result = PublishResult(seq, [], via_alternate=via_ae)
            if via_ae and queues:
                self.m_alternate.inc()
            for name in queues:
                if self._enqueue(self.queues[name], msg, now, pending):
                    result.routed.append(name)
                else:
                    result.rejected_by.append(name)
            if not queues:
                if mandatory:
                    result.returned = True
                    self.m_unroutable.inc(result="returned")
                    if channel is not None:
                        channel.returns.append(msg)
                    self._log("returned", props.correlation_id, exchange=exchange, routing_key=routing_key)
                else:
                    self.m_unroutable.inc(result="dropped")
            if pending is not None and result.rejected_by:
                self._send_confirm(pending, "nack", now)  # before a flush could ack the other copies
            self._maybe_flush(now)
            if pending is not None:
                self._count_down(pending, now)
                if result.rejected_by:
                    result.confirm = "nack"
                else:
                    result.confirm = "pending" if pending.waiting else "ack"
            self._check_alarm()
            for name in result.routed:
                self._dispatch(self.queues[name])
            return result

    def _route(self, exchange: str, msg: Message) -> tuple[list[str], bool]:
        """Queues for ``msg``, following alternate exchanges (each at most once)."""
        name, via_ae, seen = exchange, False, set()
        while True:
            if name == "":  # the default exchange: a direct exchange bound to every queue by name
                return ([msg.routing_key] if msg.routing_key in self.queues else []), via_ae
            ex = self.exchanges.get(name)
            if ex is None:
                return [], via_ae
            queues = [q for q in ex.route(msg) if q in self.queues]
            if queues:
                return queues, via_ae
            seen.add(name)
            if not ex.alternate_exchange or ex.alternate_exchange in seen:
                return [], via_ae
            name, via_ae = ex.alternate_exchange, True

    def _enqueue(self, q: Queue, msg: Message, now: float, pending: PendingConfirm | None) -> bool:
        """Put one copy in ``q``; False when the queue refused it (reject-publish)."""
        props = msg.properties
        entry = QueuedMessage(next(self._uids), 0, msg, now, q.expiry_of(now, props.expiration_ms),
                              q.priority_of(props.priority))
        if q.full():
            if q.overflow == "drop-head":
                # A loop: the dead letter may push a message out of another full queue and back into this one.
                while q.full() and (head := q.drop_head()) is not None:
                    self._dead_letter(q, head, "maxlen", now)
                if q.full() and not any(c.has_capacity() for c in q.receivers()):  # x-max-length 0: nothing may wait
                    if pending is not None:
                        pending.waiting += 1
                        entry.confirm = pending
                    self._dead_letter(q, entry, "maxlen", now)
                    return True
            else:
                self.m_rejected.inc(queue=q.name)
                if q.overflow == "reject-publish-dlx":
                    self._dead_letter(q, entry, "maxlen", now)
                return False
        q.push(entry)
        self.m_enqueued.inc(queue=q.name)
        if q.durable and (props.persistent or q.queue_type == "quorum"):
            self.store.write_enqueue(q.name, entry)
            if pending is not None:
                pending.waiting += 1
                entry.confirm = pending
        return True

    def _send_confirm(self, pending: PendingConfirm, result: str, now: float) -> None:
        if pending.done:
            return
        pending.done = True
        ch = pending.channel
        ch.confirms.append((pending.seq, result))
        self.m_confirms.inc(result=result)
        self.m_confirm_latency.observe((now - pending.published_at) / 1000)
        if ch.on_confirm is not None:
            ch.on_confirm(pending.seq, result)

    def _settle(self, entry: QueuedMessage, now: float) -> None:
        """This copy no longer needs the disk to confirm its publish."""
        pending, entry.confirm = entry.confirm, None
        if pending is not None:
            self._count_down(pending, now)

    def _count_down(self, pending: PendingConfirm, now: float) -> None:
        pending.waiting -= 1
        if pending.waiting == 0:
            self._send_confirm(pending, "ack", now)

    def _maybe_flush(self, now: float) -> None:
        if self.store.due(now):
            for entry in self.store.flush(now):
                self._settle(entry, now)

    # ------------------------------------------------------------------ leaving a queue
    def _forget(self, q: Queue, entry: QueuedMessage, now: float) -> None:
        """The copy left ``q`` for good: tell the store, settle its confirm."""
        if q.durable:
            self.store.write_ack(q.name, entry)
        self._settle(entry, now)

    def _dead_letter(self, q: Queue, entry: QueuedMessage, reason: str, now: float) -> None:
        """Republish to the queue's dead-letter exchange with an ``x-death`` entry, or drop."""
        msg = entry.message
        props = msg.properties
        if q.dlx is None or (q.dlx and q.dlx not in self.exchanges):  # "" is the default exchange
            self._forget(q, entry, now)
            self.m_dropped.inc(queue=q.name, reason=reason)
            return
        deaths = [dict(d) for d in props.headers.get("x-death", [])]
        for i, d in enumerate(deaths):
            if d["queue"] == q.name and d["reason"] == reason:
                d["count"] += 1
                d["time"] = now
                deaths.insert(0, deaths.pop(i))
                break
        else:
            d = {"count": 1, "exchange": msg.exchange, "queue": q.name, "reason": reason,
                 "routing-keys": [msg.routing_key], "time": now}
            if props.expiration_ms is not None:
                d["original-expiration"] = props.expiration_ms
            deaths.insert(0, d)
        headers = dict(props.headers)
        headers["x-death"] = deaths
        headers.setdefault("x-first-death-queue", q.name)
        headers.setdefault("x-first-death-reason", reason)
        headers["x-last-death-queue"] = q.name
        headers["x-last-death-reason"] = reason
        # The per-message TTL is not carried over: it would expire again at once in the next queue.
        new = Message(q.dlx, q.dl_routing_key or msg.routing_key, msg.body, props.with_headers(headers, None),
                      next(self._seqs), msg.published_at)
        # The publisher may still wait for this copy's fsync. The dead-letter copies take that wait over:
        # an ack now would promise a message that is only in the write buffer.
        pending, entry.confirm = entry.confirm, None
        self._forget(q, entry, now)
        self.m_dead.inc(queue=q.name, reason=reason)
        self._log("dead_lettered", props.correlation_id or props.message_id, queue=q.name, reason=reason,
                  dead_letter_exchange=q.dlx, count=deaths[0]["count"])
        targets, _ = self._route(q.dlx, new)
        if not targets:
            self.m_dropped.inc(queue=q.name, reason="dead_letter_unroutable")
        for t in targets:
            if self._automatic_cycle(deaths, t):
                self.m_dropped.inc(queue=t, reason="dead_letter_cycle")
                continue
            target = self.queues[t]
            if self._enqueue(target, new, now, pending):
                self._dispatch(target)
            elif target.overflow == "reject-publish":  # reject-publish-dlx has dead-lettered it further
                self.m_dropped.inc(queue=q.name, reason="dead_letter_refused")
        if pending is not None:
            self._count_down(pending, now)

    @staticmethod
    def _automatic_cycle(deaths: list[dict[str, Any]], queue: str) -> bool:
        """Is the message back in ``queue``, where it already died, with no rejection since that death?

        Then no consumer had a say in this round, and TTLs or length limits alone would repeat it
        forever. ``deaths`` is the ``x-death`` list, most recent first. (RabbitMQ documents the same rule:
        a cycle is dropped if there was no rejection in the entire cycle.)
        """
        for d in deaths:
            if d["reason"] == "rejected":
                return False
            if d["queue"] == queue:
                return True
        return False

    def _expire(self, q: Queue, now: float) -> None:
        for entry in q.expire(now):
            self._dead_letter(q, entry, "expired", now)

    def _maintain(self, now: float) -> None:
        self._maybe_flush(now)
        for q in list(self.queues.values()):
            self._expire(q, now)

    def tick(self) -> None:
        """Flush the store if due, expire queue heads, dispatch (the simulation and ``make run`` call this)."""
        with self._lock:
            if not self.alive:
                return
            now = self.clock.now_ms()
            self._maintain(now)
            self._check_alarm()
            for q in list(self.queues.values()):
                self._dispatch(q)

    # ------------------------------------------------------------------ consume
    def consume(self, channel: Channel, queue: str, consumer_tag: str | None = None, auto_ack: bool = False,
                on_delivery: Callable[[Delivery], None] | None = None) -> Consumer:
        """Start a push consumer with the channel's current prefetch."""
        with self._lock:
            self._check_open(channel)
            q = self._queue(queue)
            tag = consumer_tag or f"ctag-{next(self._ctags)}"
            if tag in channel.consumers:
                raise PreconditionFailed(f"consumer tag {tag!r} in use on this channel")
            c = Consumer(tag, queue, channel, channel.prefetch, auto_ack, on_delivery)
            channel.consumers[tag] = c
            q.consumers.append(c)
            self._dispatch(q)
            return c

    def cancel(self, channel: Channel, consumer_tag: str) -> None:
        """Remove a consumer; with single active consumer, the next one takes over."""
        with self._lock:
            c = channel.consumers.pop(consumer_tag, None)
            if c is None:
                return
            c.active = False
            q = self.queues.get(c.queue)
            if q is not None and c in q.consumers:
                q.consumers.remove(c)
                self._dispatch(q)

    def _dispatch(self, q: Queue) -> None:
        """Push ready messages to consumers with room, round robin."""
        if not q.consumers or not q.ready_count:
            return
        now = self.clock.now_ms()
        for entry in q.expire(now, strict=True):  # a TTL of 0 still reaches a ready consumer
            self._dead_letter(q, entry, "expired", now)
        active = q.receivers()
        while q.ready_count:
            picked = None
            n = len(active)
            for k in range(n):
                c = active[(q.rr + k) % n]
                if c.has_capacity():
                    picked = c
                    q.rr = (q.rr + k + 1) % n
                    break
            if picked is None:
                return
            entry = q.take()
            if entry is None:
                return
            self._deliver(picked.channel, q, entry, picked)

    def _deliver(self, ch: Channel, q: Queue, entry: QueuedMessage, consumer: Consumer | None,
                 auto_ack: bool = False) -> Delivery:
        entry.deliveries += 1
        tag = ch.next_tag
        ch.next_tag += 1
        msg = entry.message
        d = Delivery(tag, consumer.tag if consumer else None, q.name, msg.exchange, msg.routing_key, msg.body,
                     msg.properties, entry.redelivered, msg.seq, entry.uid)
        self.m_delivered.inc(queue=q.name)
        self.deliver_rate.mark()
        if entry.redelivered:
            self.m_redelivered.inc(queue=q.name)
        if auto_ack or (consumer is not None and consumer.auto_ack):
            self._forget(q, entry, self.clock.now_ms())  # gone as soon as it is sent: no redelivery possible
        else:
            ch.unacked[tag] = (q, entry, consumer)
            q.unacked_count += 1
            q.unacked_bytes += msg.size
            if consumer is not None:
                consumer.unacked += 1
        if consumer is not None:
            consumer.delivered += 1
            consumer.inbox.append(d)
            if consumer.on_delivery is not None:
                consumer.on_delivery(d)
        return d

    def get(self, channel: Channel, queue: str, auto_ack: bool = False) -> Delivery | None:
        """``basic.get``: one ready message or None (prefetch does not apply)."""
        with self._lock:
            self._check_open(channel)
            q = self._queue(queue)
            now = self.clock.now_ms()
            self._maintain(now)
            entry = q.take()
            if entry is None:
                return None
            d = self._deliver(channel, q, entry, None, auto_ack)
            self._check_alarm()
            return d

    def _settle_tags(self, channel: Channel, tag: int, multiple: bool) -> list[int]:
        if multiple:
            tags = sorted(t for t in channel.unacked if tag == 0 or t <= tag)  # tag 0 = everything
            if not tags and tag != 0:
                raise UnknownDeliveryTag(f"no unacked delivery up to tag {tag}")
            return tags
        if tag not in channel.unacked:
            raise UnknownDeliveryTag(f"unknown delivery tag {tag}")
        return [tag]

    def _release(self, channel: Channel, tag: int) -> tuple[Queue | None, QueuedMessage]:
        q, entry, consumer = channel.unacked.pop(tag)
        if consumer is not None:
            consumer.unacked -= 1
        if self.queues.get(q.name) is not q:  # deleted since (perhaps declared again under the same name)
            return None, entry
        q.unacked_count -= 1
        q.unacked_bytes -= entry.message.size
        return q, entry

    def ack(self, channel: Channel, delivery_tag: int, multiple: bool = False) -> None:
        """``basic.ack``."""
        with self._lock:
            self._check_open(channel)
            now = self.clock.now_ms()
            touched: dict[str, Queue] = {}
            for tag in self._settle_tags(channel, delivery_tag, multiple):
                q, entry = self._release(channel, tag)
                if q is not None:
                    self._forget(q, entry, now)
                    self.m_acked.inc(queue=q.name)
                    touched[q.name] = q
            self._maybe_flush(now)
            self._check_alarm()
            for q in touched.values():
                self._dispatch(q)

    def nack(self, channel: Channel, delivery_tag: int, multiple: bool = False, requeue: bool = True) -> None:
        """``basic.nack`` / ``basic.reject``: requeue (redelivered) or dead-letter with reason ``rejected``."""
        with self._lock:
            self._check_open(channel)
            now = self.clock.now_ms()
            touched: dict[str, Queue] = {}
            for tag in self._settle_tags(channel, delivery_tag, multiple):
                q, entry = self._release(channel, tag)
                if q is None:
                    continue
                if requeue:
                    self._requeue(q, entry, now)
                else:
                    self._dead_letter(q, entry, "rejected", now)
                touched[q.name] = q
            self._check_alarm()
            for q in touched.values():
                self._dispatch(q)

    def _requeue(self, q: Queue, entry: QueuedMessage, now: float) -> None:
        entry.redelivered = True
        entry.returns += 1
        if q.delivery_limit is not None and entry.returns > q.delivery_limit:
            self._dead_letter(q, entry, "delivery_limit", now)
            return
        q.requeue(entry)
        self.m_requeued.inc(queue=q.name)
        self._trim(q, now)

    def _trim(self, q: Queue, now: float) -> None:
        """Hold ``x-max-length`` with ``drop-head`` when messages came back from a consumer or the disk."""
        if q.max_length is None or q.overflow != "drop-head":
            return
        while q.ready_count > q.max_length and (head := q.drop_head()) is not None:
            self._dead_letter(q, head, "maxlen", now)

    def close_channel(self, channel: Channel) -> None:
        """Requeue every unacked message of the channel (in tag order) and drop its consumers."""
        with self._lock:
            if not channel.open:
                return
            channel.open = False
            self.channels.pop(channel.id, None)
            for c in list(channel.consumers.values()):
                c.active = False
                q = self.queues.get(c.queue)
                if q is not None and c in q.consumers:
                    q.consumers.remove(c)
            channel.consumers.clear()
            if not self.alive:
                channel.unacked.clear()
                return
            now = self.clock.now_ms()
            touched: dict[str, Queue] = {}
            for tag in sorted(channel.unacked):
                q, entry = self._release(channel, tag)
                if q is not None:
                    self._requeue(q, entry, now)
                    touched[q.name] = q
            for q in touched.values():
                self._dispatch(q)

    def purge(self, queue: str) -> int:
        """Remove every ready message of a queue; returns how many."""
        with self._lock:
            q = self._queue(queue)
            now = self.clock.now_ms()
            removed = q.purge()
            for e in removed:
                self._forget(q, e, now)
            self._check_alarm()
            return len(removed)

    # ------------------------------------------------------------------ memory alarm
    def memory_used(self) -> int:
        """Bytes of message bodies and headers held (ready and unacked, once per queue copy)."""
        return sum(q.ready_bytes + q.unacked_bytes for q in self.queues.values())

    def _check_alarm(self) -> None:
        if self.memory_high_watermark_bytes is None:
            return
        on = self.memory_used() >= self.memory_high_watermark_bytes
        if on != self.alarm:
            self.alarm = on
            self._log("memory_alarm", None, on=on, used_bytes=self.memory_used(),
                      watermark_bytes=self.memory_high_watermark_bytes)
            for listener in list(self.alarm_listeners):
                listener(on)

    # ------------------------------------------------------------------ crash and restart
    def crash(self) -> None:
        """The node dies: memory and the unflushed store buffer are lost, the disk stays."""
        with self._lock:
            self.alive = False
            self.store.crash()
            for ch in list(self.channels.values()):
                ch.open = False
                ch.unacked.clear()  # the restarted broker hands these out again, on new channels
                for c in ch.consumers.values():
                    c.active = False
            self.channels.clear()
            self._durable_topology = (
                [ex.definition() for ex in self.exchanges.values() if ex.durable],
                [q.definition() for q in self.queues.values() if q.durable],
                [b for b in self.bindings],
            )
            self.exchanges.clear()
            self.queues.clear()
            self.bindings.clear()
            self.alarm = False
            self._log("crashed", None, lost_buffered_writes=self.store.lost_in_crash)

    def restart(self) -> int:
        """Start again from the disk: durable topology and persisted messages. Returns messages recovered."""
        with self._lock:
            exchanges, queues, bindings = getattr(self, "_durable_topology", ([], [], []))
            self.alive = True
            for d in exchanges:
                self.exchanges[d["name"]] = make_exchange(d["name"], d["type"], True, d["alternate_exchange"],
                                                          d.get("hash_header"))
            recovered = 0
            for d in queues:
                q = Queue(d["name"], True, d["arguments"])
                self.queues[q.name] = q
                old_disk = self.store.disk.get(q.name)
                for old in self.store.recover(q.name):
                    e = QueuedMessage(old.uid, 0, old.message, old.enqueued_at, old.expires_at, old.priority,
                                      redelivered=old.redelivered or old.deliveries > 0, on_disk=True)
                    q.push(e)
                    e.pos = old.pos
                    old_disk[e.uid] = e
                    recovered += 1
                q.next_pos = max([e.pos for e in q.ready()], default=-1) + 1
            for ex, queue, key, args in bindings:
                if ex in self.exchanges and queue in self.queues:
                    self.exchanges[ex].bind(queue, key, args)
                    self.bindings.append((ex, queue, key, args))
            now = self.clock.now_ms()
            for q in list(self.queues.values()):
                self._trim(q, now)  # unacked copies come back as ready ones
            self._log("restarted", None, recovered=recovered)
            return recovered

    # ------------------------------------------------------------------ inspection
    def queue_stats(self, name: str) -> dict[str, Any]:
        """Depth, unacked and consumers of one queue."""
        with self._lock:
            return self._queue(name).stats()

    def overview(self) -> dict[str, Any]:
        """Every exchange and queue, for ``GET /overview``."""
        with self._lock:
            return {
                "exchanges": [{**ex.definition(), "bindings": len(ex.bindings)} for ex in self.exchanges.values()],
                "queues": [q.stats() for q in self.queues.values()],
                "memory_used_bytes": self.memory_used(),
                "memory_alarm": self.alarm,
            }
