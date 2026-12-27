"""Small shared types: stays, nights, request fingerprints, money in cents.

A stay from ``check_in`` to ``check_out`` occupies every *night* from the
check-in date up to, but not including, the check-out date: 2027-04-30 to
2027-05-02 is two nights (Friday and Saturday). Inventory, prices and
availability are all kept per night, so every operation starts by turning a
stay into its list of nights. Dates are ISO strings (``YYYY-MM-DD``), which
sort and compare correctly as text in sqlite3 and in Python.

Money is always an integer number of cents: no floats anywhere near a price.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import hashlib
import json
from datetime import date, timedelta

#: The longest stay the API accepts (a guard against a 10,000-night hold).
MAX_NIGHTS = 30


class InvalidStay(ValueError):
    """A stay whose dates are not valid (bad format, check-out not after check-in, too long)."""


def parse_day(value: str) -> date:
    """Parse ``YYYY-MM-DD``; anything else is an :class:`InvalidStay`."""
    try:
        if not isinstance(value, str) or len(value) != 10:
            raise ValueError(value)
        day = date.fromisoformat(value)
        if day.isoformat() != value:  # fromisoformat also takes week dates such as 2027-W17-5 (10 characters too)
            raise ValueError(value)
        return day
    except ValueError:
        raise InvalidStay(f"not a date (YYYY-MM-DD): {value!r}") from None


def nights(check_in: str, check_out: str) -> list[str]:
    """Every night of the stay as an ISO date, check-in included, check-out excluded."""
    start, end = parse_day(check_in), parse_day(check_out)
    n = (end - start).days
    if n < 1:
        raise InvalidStay(f"check_out {check_out} must be after check_in {check_in}")
    if n > MAX_NIGHTS:
        raise InvalidStay(f"at most {MAX_NIGHTS} nights, asked for {n}")
    return [(start + timedelta(days=i)).isoformat() for i in range(n)]


def add_days(day: str, n: int) -> str:
    """``day`` plus ``n`` days, as an ISO date."""
    return (parse_day(day) + timedelta(days=n)).isoformat()


def days_between(a: str, b: str) -> int:
    """Whole days from ``a`` to ``b`` (negative when ``b`` is earlier)."""
    return (parse_day(b) - parse_day(a)).days


def fingerprint(body: dict) -> str:
    """A stable hash of a request body: same fields and values give the same fingerprint.

    Used by idempotency keys: the same key with the same body is a retry
    (replay the stored answer); the same key with another body is a client
    bug (422), never a second booking.
    """
    canonical = json.dumps(body, sort_keys=True, separators=(",", ":"), default=str)
    return hashlib.sha256(canonical.encode()).hexdigest()[:32]


def money(cents: int) -> str:
    """``12345`` -> ``"123.45"`` (for log lines and the demo output)."""
    sign = "-" if cents < 0 else ""
    cents = abs(cents)
    return f"{sign}{cents // 100}.{cents % 100:02d}"
