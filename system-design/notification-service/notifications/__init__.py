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
:mod:`notifications.http_api` serves it over HTTP.

Author: Animesh Kumar Dubey
"""

from notifications.channels import Channel, FakeProvider, Message, Priority, ProviderError
from notifications.clock import Clock, FakeClock, SequentialIds, SystemClock
from notifications.dedup import IdempotencyConflict, IdempotencyStore, fingerprint
from notifications.delivery import DeadLetterQueue, DeliveryJob, DeliveryQueue, RetryPolicy
from notifications.preferences import PreferenceStore, UserProfile
from notifications.service import NotificationService
from notifications.templates import Template, TemplateError, TemplateRegistry, render_text, sample_registry
from notifications.throttling import RateLimiter, in_quiet_hours, local_minute, quiet_hours_end

__all__ = [
    "Channel",
    "Clock",
    "DeadLetterQueue",
    "DeliveryJob",
    "DeliveryQueue",
    "FakeClock",
    "FakeProvider",
    "IdempotencyConflict",
    "IdempotencyStore",
    "Message",
    "NotificationService",
    "PreferenceStore",
    "Priority",
    "ProviderError",
    "RateLimiter",
    "RetryPolicy",
    "SequentialIds",
    "SystemClock",
    "Template",
    "TemplateError",
    "TemplateRegistry",
    "UserProfile",
    "fingerprint",
    "in_quiet_hours",
    "local_minute",
    "quiet_hours_end",
    "render_text",
    "sample_registry",
]
