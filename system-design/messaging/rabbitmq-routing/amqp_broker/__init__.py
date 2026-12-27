"""An in-process AMQP 0-9-1 style broker (RabbitMQ-like routing) for the rabbitmq-routing lesson.

Exchanges (direct, topic with a trie matcher, fanout, headers,
consistent-hash), bindings, alternate exchanges and ``mandatory``; queues
with prefetch, manual ack/nack/reject, redelivery, TTLs, max-length
overflow, priorities and dead-lettering with ``x-death``; publisher confirms,
durable queues and persistent messages with a modelled disk; a Raft-like
quorum queue against classic mirroring; the memory alarm; metrics, an HTTP
API and a virtual-clock simulation. Standard library only.

Author: Animesh Kumar Dubey
"""

from amqp_broker.broker import Broker, Channel, Consumer
from amqp_broker.clock import FakeClock, SystemClock
from amqp_broker.model import (
    PERSISTENT,
    TRANSIENT,
    BrokerDown,
    ChannelClosed,
    Conflict,
    ConnectionBlocked,
    Delivery,
    NotFound,
    PreconditionFailed,
    Properties,
    PublishResult,
    UnknownDeliveryTag,
)
from amqp_broker.replication import MirroredQueue, QuorumQueue, Unavailable

__all__ = [
    "PERSISTENT", "TRANSIENT", "Broker", "BrokerDown", "Channel", "ChannelClosed", "Conflict", "ConnectionBlocked",
    "Consumer", "Delivery", "FakeClock", "MirroredQueue", "NotFound", "PreconditionFailed", "Properties", "PublishResult",
    "QuorumQueue", "SystemClock", "Unavailable", "UnknownDeliveryTag",
]
