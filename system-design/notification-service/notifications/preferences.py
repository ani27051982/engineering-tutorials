"""Example 2: user profiles, preferences and opt-outs per channel and category.

Users decide what reaches them. An opt-out can name

* a channel ("no SMS at all"),
* a category ("no marketing on any channel"), or
* both ("no marketing by SMS, but email is fine").

Checks happen on every send, against the latest preferences, never against a
copy taken when a campaign was scheduled. Ignoring an opt-out is not just bad
manners: email and SMS marketing laws in many countries require honouring
unsubscribes.

Some categories are *mandatory*: security notices such as "your password was
changed" go out even to users who opted out of everything, because they
protect the user. (They still respect channel addresses: no phone, no SMS.)

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from dataclasses import asdict, dataclass

from notifications.channels import Channel

#: Categories that opt-outs cannot silence.
DEFAULT_MANDATORY = frozenset({"security"})


@dataclass(frozen=True)
class UserProfile:
    """Where and when a user can be reached.

    Quiet hours are minutes of the user's *local* day (``22 * 60`` to ``7 * 60``
    is 22:00 to 07:00 and wraps past midnight); ``utc_offset_minutes`` turns
    UTC into local time. ``None`` means no quiet hours.
    """

    user_id: str
    email: str | None = None
    phone: str | None = None
    push_token: str | None = None
    utc_offset_minutes: int = 0
    quiet_start_minute: int | None = None
    quiet_end_minute: int | None = None

    def __post_init__(self) -> None:
        if not self.user_id or "/" in self.user_id:
            raise ValueError(f"invalid user id {self.user_id!r}")
        for name in ("email", "phone", "push_token"):
            if not isinstance(getattr(self, name), str | None):
                raise ValueError(f"{name} must be a string")
        for name in ("utc_offset_minutes", "quiet_start_minute", "quiet_end_minute"):
            value = getattr(self, name)
            optional = name != "utc_offset_minutes"
            if isinstance(value, bool) or not (isinstance(value, int) or (optional and value is None)):
                raise ValueError(f"{name} must be a whole number of minutes")
        if (self.quiet_start_minute is None) != (self.quiet_end_minute is None):
            raise ValueError("quiet hours need both a start and an end")
        for m in (self.quiet_start_minute, self.quiet_end_minute):
            if m is not None and not 0 <= m < 1_440:
                raise ValueError("quiet hours are minutes of the day, 0 to 1439")
        if not -14 * 60 <= self.utc_offset_minutes <= 14 * 60:
            raise ValueError("UTC offsets run from -14:00 to +14:00")

    def address(self, channel: Channel) -> str | None:
        """The address for ``channel``, or None if the user has none."""
        return {Channel.EMAIL: self.email, Channel.SMS: self.phone, Channel.PUSH: self.push_token}[channel]

    def as_dict(self) -> dict:
        """JSON-friendly form."""
        return asdict(self)


def _rule(channel: Channel | str | None, category: str | None) -> tuple[str | None, str | None]:
    """A checked opt-out rule. ``None`` means "all"; an empty string is a mistake, not a wildcard."""
    if channel is None and category is None:
        raise ValueError("name a channel, a category or both")
    if category is not None and (not isinstance(category, str) or not category):
        raise ValueError("category must be a non-empty string")
    return (None if channel is None else Channel(channel).value, category)


class PreferenceStore:
    """Profiles and opt-outs. Thread-safe."""

    def __init__(self, mandatory_categories: frozenset[str] = DEFAULT_MANDATORY) -> None:
        """Opt-outs never apply to ``mandatory_categories``."""
        self.mandatory = mandatory_categories
        self._profiles: dict[str, UserProfile] = {}
        # (channel or None, category or None); None is the wildcard.
        self._opt_outs: dict[str, set[tuple[str | None, str | None]]] = {}
        self._lock = threading.Lock()

    def set_profile(self, profile: UserProfile) -> None:
        """Create or replace a user's profile."""
        with self._lock:
            self._profiles[profile.user_id] = profile

    def profile(self, user_id: str) -> UserProfile:
        """Return the profile or raise ``KeyError``."""
        with self._lock:
            return self._profiles[user_id]

    def opt_out(self, user_id: str, channel: Channel | None = None, category: str | None = None) -> None:
        """Stop ``category`` on ``channel``; either may be None, meaning "all"."""
        rule = _rule(channel, category)
        with self._lock:
            self._opt_outs.setdefault(user_id, set()).add(rule)

    def opt_in(self, user_id: str, channel: Channel | None = None, category: str | None = None) -> bool:
        """Remove exactly that opt-out; return False if it did not exist."""
        rule = _rule(channel, category)
        with self._lock:
            rules = self._opt_outs.get(user_id, set())
            if rule not in rules:
                return False
            rules.remove(rule)
            return True

    def opt_outs(self, user_id: str) -> list[dict]:
        """The user's opt-outs, sorted for stable output."""
        with self._lock:
            rules = sorted(self._opt_outs.get(user_id, set()), key=lambda r: (r[0] or "", r[1] or ""))
        return [{"channel": ch, "category": cat} for ch, cat in rules]

    def allows(self, user_id: str, channel: Channel, category: str) -> bool:
        """True if ``category`` may be sent to ``user_id`` on ``channel``."""
        if category in self.mandatory:
            return True
        with self._lock:
            rules = self._opt_outs.get(user_id, set())
        ch = Channel(channel).value
        return not any(r in rules for r in ((ch, None), (None, category), (ch, category)))
