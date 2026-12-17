"""Notification-service tutorial: five worked examples behind one ``send`` API.

* :mod:`notifications.channels` and :mod:`notifications.templates` - one
  interface for email, SMS and push (fake providers that record sends), with
  templates and variables.
* :mod:`notifications.preferences` - user profiles and opt-outs per channel and category.
* :mod:`notifications.dedup` - deduplication by idempotency key.
* :mod:`notifications.throttling` - per-user rate limits and quiet hours on an injected clock.
* :mod:`notifications.delivery` - a priority queue, retries with exponential
  back-off and a dead letter queue.

:class:`notifications.service.NotificationService` combines them and
:mod:`notifications.http_api` serves it over HTTP (with ``GET /metrics``).

Going deeper (running it at scale, see the README):

* :mod:`notifications.partitioning` - stable hash partitions, per-user ordered
  queues, consumer-group rebalancing with fencing, skew reports.
* :mod:`notifications.providers` - several providers per channel: weighted
  health routing, circuit breakers, concurrency limits, Retry-After, failover.
* :mod:`notifications.receipts` - delivery receipts from provider callbacks
  (out of order, duplicated), merged monotonically; provider-side dedup.
* :mod:`notifications.campaigns` - broadcast fan-out in batches with
  checkpoints, a token-bucket throttle and AIMD on 429s.
* :mod:`notifications.pipeline` and :mod:`notifications.simulation` - the
  delivery tier on a virtual clock and the load test built on it.
* :mod:`notifications.metrics` - counters, gauges, histograms, Prometheus text
  and structured logs; :mod:`notifications.loadtest` runs ``make load-test``.

Author: Animesh Kumar Dubey
"""

from notifications.channels import Channel, FakeProvider, Message, Priority, ProviderError
from notifications.clock import Clock, FakeClock, SequentialIds, SystemClock
from notifications.dedup import IdempotencyConflict, IdempotencyStore, fingerprint
from notifications.delivery import DeadLetterQueue, DeliveryJob, DeliveryQueue, RetryPolicy
from notifications.campaigns import AimdRate, Campaign, CampaignFanout, TokenBucket
from notifications.metrics import Counter, Gauge, Histogram, Registry
from notifications.partitioning import ConsumerGroup, KeyedQueue, partition_for, stable_hash
from notifications.preferences import PreferenceStore, UserProfile
from notifications.providers import CircuitBreaker, ProviderRouter, ProviderState, RoutedProvider, ScriptedProvider
from notifications.receipts import ReceiptTracker
from notifications.service import NotificationService
from notifications.templates import Template, TemplateError, TemplateRegistry, render_text, sample_registry
from notifications.throttling import RateLimiter, in_quiet_hours, local_minute, quiet_hours_end

__all__ = [
    "AimdRate",
    "Campaign",
    "CampaignFanout",
    "Channel",
    "CircuitBreaker",
    "Clock",
    "ConsumerGroup",
    "Counter",
    "DeadLetterQueue",
    "DeliveryJob",
    "DeliveryQueue",
    "FakeClock",
    "FakeProvider",
    "Gauge",
    "Histogram",
    "IdempotencyConflict",
    "IdempotencyStore",
    "KeyedQueue",
    "Message",
    "NotificationService",
    "PreferenceStore",
    "Priority",
    "ProviderError",
    "ProviderRouter",
    "ProviderState",
    "RateLimiter",
    "ReceiptTracker",
    "Registry",
    "RetryPolicy",
    "RoutedProvider",
    "ScriptedProvider",
    "SequentialIds",
    "SystemClock",
    "Template",
    "TemplateError",
    "TemplateRegistry",
    "TokenBucket",
    "UserProfile",
    "fingerprint",
    "in_quiet_hours",
    "local_minute",
    "partition_for",
    "quiet_hours_end",
    "render_text",
    "sample_registry",
    "stable_hash",
]
