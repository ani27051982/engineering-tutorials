"""Factory Method: create the right ``Notifier`` from a channel name.

Callers ask the factory for ``"email"``, ``"sms"`` or ``"push"`` and get back
an object that satisfies the ``Notifier`` interface. They never import or
name the concrete classes, so adding a new channel touches only the factory's
registry (open for extension, closed for modification).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from abc import ABC, abstractmethod
from collections.abc import Callable


class UnknownChannelError(ValueError):
    """Raised when the factory is asked for a channel it does not know."""


class Notifier(ABC):
    """Product interface: something that can deliver a message to a recipient."""

    #: Channel name this notifier serves, e.g. ``"email"``.
    channel: str = ""

    def send(self, to: str, message: str) -> str:
        """Deliver ``message`` to ``to`` and return a human-readable receipt.

        This is a *template method*: validation is shared, formatting is left
        to subclasses through :meth:`_format`.

        Raises:
            ValueError: if the recipient is blank.
        """
        if not to.strip():
            raise ValueError(f"{self.channel}: recipient must not be empty")
        return self._format(to, message)

    @abstractmethod
    def _format(self, to: str, message: str) -> str:
        """Return the receipt string for a validated message."""


class EmailNotifier(Notifier):
    """Sends e-mail. Receipt: ``EMAIL to <to>: <message>``."""

    channel = "email"

    def _format(self, to: str, message: str) -> str:
        return f"EMAIL to {to}: {message}"


class SmsNotifier(Notifier):
    """Sends SMS. Messages longer than 160 characters are cut, as carriers do."""

    channel = "sms"
    #: Classic single-SMS length limit.
    MAX_LENGTH = 160

    def _format(self, to: str, message: str) -> str:
        return f"SMS to {to}: {message[: self.MAX_LENGTH]}"


class PushNotifier(Notifier):
    """Sends a mobile push notification. Receipt: ``PUSH to <device>: <message>``."""

    channel = "push"

    def _format(self, to: str, message: str) -> str:
        return f"PUSH to {to}: {message}"


class NotificationFactory:
    """Creates notifiers by channel name.

    The registry maps a channel to a *creator* callable rather than to an
    instance, so every :meth:`create` call returns a fresh notifier.
    """

    def __init__(self) -> None:
        """Start with the three built-in channels registered."""
        self._creators: dict[str, Callable[[], Notifier]] = {
            "email": EmailNotifier,
            "sms": SmsNotifier,
            "push": PushNotifier,
        }

    @staticmethod
    def _normalize(channel: str) -> str:
        # " Email " and "email" are the same channel; normalising once here
        # means register() and create() can never disagree.
        return channel.strip().lower()

    def register(self, channel: str, creator: Callable[[], Notifier]) -> None:
        """Add or replace the creator for ``channel``.

        Raises:
            ValueError: if ``channel`` is blank.
        """
        key = self._normalize(channel)
        if not key:
            raise ValueError("channel name must not be empty")
        self._creators[key] = creator

    def create(self, channel: str) -> Notifier:
        """Return a new notifier for ``channel`` (case-insensitive).

        Raises:
            UnknownChannelError: if no creator is registered for ``channel``.
        """
        creator = self._creators.get(self._normalize(channel))
        if creator is None:
            known = ", ".join(sorted(self._creators))
            raise UnknownChannelError(f"unknown channel {channel!r}; known: {known}")
        return creator()

    def channels(self) -> list[str]:
        """Return the registered channel names in sorted order."""
        return sorted(self._creators)
