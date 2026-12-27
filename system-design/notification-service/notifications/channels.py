"""Example 1 (part 1): one interface for email, SMS and push, backed by fake providers.

Every channel looks the same to the service: a :class:`Message` goes in, the
provider either accepts it or raises :class:`ProviderError`. Real providers
(an email API, an SMS gateway, APNs / FCM for push) differ wildly in their
APIs, but hiding them behind one ``send`` method is what lets the queue, the
retries and the dead letter queue be written once.

:class:`FakeProvider` records what it was asked to send and can be scripted
to fail, which is how the retry and dead-letter tests run without a network.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from dataclasses import asdict, dataclass
from enum import IntEnum, StrEnum

from notifications.clock import Clock


class Channel(StrEnum):
    """Delivery channels, in the order the service tries them."""

    EMAIL = "email"
    SMS = "sms"
    PUSH = "push"


class Priority(IntEnum):
    """Lower value = served first. Only ``URGENT`` may break quiet hours."""

    URGENT = 0
    HIGH = 1
    NORMAL = 2
    LOW = 3

    @classmethod
    def parse(cls, value: str | int | Priority) -> Priority:
        """Accept ``"urgent"``, ``"normal"``, ... or the enum itself."""
        if isinstance(value, Priority):
            return value
        try:
            return cls[str(value).upper()]
        except KeyError:
            raise ValueError(f"unknown priority {value!r}") from None


@dataclass(frozen=True)
class Message:
    """One rendered message for one channel, ready to hand to a provider."""

    notification_id: str
    user_id: str
    channel: Channel
    to: str
    subject: str | None
    body: str

    def as_dict(self) -> dict:
        """JSON-friendly form."""
        return {**asdict(self), "channel": self.channel.value}


class ProviderError(Exception):
    """A provider refused or failed to send.

    ``permanent`` distinguishes errors that retrying cannot fix (an invalid
    phone number, an unregistered push token) from transient ones (timeouts,
    HTTP 503, throttling). Permanent errors go straight to the dead letter
    queue instead of burning retries. ``ambiguous`` marks a transient error
    after which the message may have gone out anyway (a read timeout, a
    connection lost before the answer): it is not safe to hand the message to
    another provider at once.
    """

    def __init__(self, message: str, permanent: bool = False, ambiguous: bool = False) -> None:
        """Create an error; ``permanent`` disables retries, ``ambiguous`` holds back a failover."""
        super().__init__(message)
        self.permanent = permanent
        self.ambiguous = ambiguous


class FakeProvider:
    """An in-memory provider that records sends and fails on a script.

    ``fail_next(n)`` makes the next ``n`` attempts fail with a transient error;
    ``always_fail`` makes every attempt fail (a provider that is down).
    """

    def __init__(self, channel: Channel, clock: Clock) -> None:
        """A provider for ``channel`` that stamps sends with ``clock``."""
        self.channel = channel
        self.clock = clock
        self.sent: list[dict] = []
        self.attempts = 0
        self.always_fail = False
        self.permanent_failures: set[str] = set()  # addresses that always fail permanently
        self._fail_next = 0
        self._lock = threading.Lock()

    def fail_next(self, n: int) -> None:
        """Make the next ``n`` attempts fail with a transient error."""
        with self._lock:
            self._fail_next += n

    def send(self, message: Message) -> str:
        """Deliver (record) ``message`` and return the provider's message id, or raise :class:`ProviderError`."""
        with self._lock:
            self.attempts += 1
            if message.channel != self.channel:
                raise ProviderError(f"{self.channel} provider cannot send {message.channel}", permanent=True)
            if message.to in self.permanent_failures:
                raise ProviderError(f"invalid address {message.to}", permanent=True)
            if self.always_fail:
                raise ProviderError(f"{self.channel} provider unavailable")
            if self._fail_next:
                self._fail_next -= 1
                raise ProviderError(f"{self.channel} provider answered 503")
            self.sent.append({"at": self.clock.now_ms(), **message.as_dict()})
            # Real providers answer with their own id (a Twilio SID, an SES MessageId); delivery
            # receipts refer to it. The record above stays as it was.
            return f"{getattr(self, 'name', self.channel.value)}-{len(self.sent)}"
