"""Example 4: per-user rate limits and quiet hours, on an injected clock.

**Rate limit.** A bug in one caller (or a flash sale with five campaigns) can
bury a user in messages, and SMS costs money per message. Each
``(user, channel)`` pair gets a sliding-window log: at most ``limit`` messages
in any ``window_ms``. A sliding log, not a fixed window, because a fixed
"3 per clock hour" lets 6 through in two minutes around the hour boundary
(see ``rate-limiting/`` for the comparison). Over-limit messages are dropped
with status ``rate_limited``: a notification that arrives an hour late is
usually worse than none. The service asks when a request is *accepted*, so the
limit counts accepted messages, not deliveries: messages accepted over several
hours of a quiet night all arrive when it ends.

The limit applies to every priority, *including urgent*. Urgent messages are
things like login codes, and an attacker who can trigger them (by typing a
victim's phone number into "forgot password") must not be able to flood the
victim or run up an SMS bill.

**Quiet hours.** Non-urgent messages that would arrive between, say, 22:00 and
07:00 in the user's local time are not dropped but *deferred* to the end of
the quiet period. Urgent messages ignore quiet hours. Windows may wrap past
midnight (22:00 to 07:00), which is the case most often gotten wrong. The
user's local time comes from a fixed UTC offset here; a production profile
should store an IANA time zone (``zoneinfo``), because a fixed offset is an
hour off after a daylight saving change.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import threading
from collections import deque

from notifications.clock import Clock
from notifications.preferences import UserProfile

MINUTE_MS = 60_000
DAY_MINUTES = 1_440


class RateLimiter:
    """Sliding-window log: at most ``limit`` events per key in any ``window_ms``."""

    def __init__(self, clock: Clock, limit: int = 5, window_ms: int = 60 * MINUTE_MS) -> None:
        """Allow ``limit`` events per ``window_ms`` per key."""
        if limit < 1 or window_ms < 1:
            raise ValueError("limit and window must be positive")
        self.clock = clock
        self.limit = limit
        self.window_ms = window_ms
        self._logs: dict[tuple, deque[int]] = {}  # least recently used first, so idle keys can be dropped
        self._lock = threading.Lock()

    def allow(self, key: tuple) -> bool:
        """Record and allow an event for ``key``, or refuse it (nothing recorded)."""
        now = self.clock.now_ms()
        with self._lock:
            self._drop_idle(now)
            log = self._logs.get(key) or deque()
            # An event exactly window_ms old has left the window.
            while log and log[0] <= now - self.window_ms:
                log.popleft()
            if len(log) >= self.limit:
                return False
            log.append(now)
            self._logs.pop(key, None)
            self._logs[key] = log  # to the end: the most recent event of all keys
            return True

    def _drop_idle(self, now: int) -> None:
        """Forget keys whose last event has left the window; without this every user ever seen stays in memory."""
        while self._logs:
            key, log = next(iter(self._logs.items()))
            if log[-1] > now - self.window_ms:
                return
            del self._logs[key]

    def remaining(self, key: tuple) -> int:
        """How many more events ``key`` may have right now."""
        now = self.clock.now_ms()
        with self._lock:
            log = self._logs.get(key, deque())
            return self.limit - sum(1 for t in log if t > now - self.window_ms)


def local_minute(profile: UserProfile, now_ms: int) -> int:
    """Minute of the user's local day (0..1439) at ``now_ms``."""
    return (now_ms // MINUTE_MS + profile.utc_offset_minutes) % DAY_MINUTES


def in_quiet_hours(profile: UserProfile, now_ms: int) -> bool:
    """True if ``now_ms`` falls in the user's quiet hours (start inclusive, end exclusive)."""
    start, end = profile.quiet_start_minute, profile.quiet_end_minute
    if start is None or start == end:
        return False
    m = local_minute(profile, now_ms)
    if start < end:
        return start <= m < end
    return m >= start or m < end  # the window wraps past midnight


def quiet_hours_end(profile: UserProfile, now_ms: int) -> int:
    """When quiet hours end, if ``now_ms`` is inside them; otherwise ``now_ms`` itself.

    The result is on a whole minute: the first minute after the window.
    """
    if not in_quiet_hours(profile, now_ms):
        return now_ms
    minutes_left = (profile.quiet_end_minute - local_minute(profile, now_ms)) % DAY_MINUTES
    return (now_ms // MINUTE_MS + minutes_left) * MINUTE_MS
