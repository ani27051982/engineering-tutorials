"""Unit tests for example 4: per-user rate limits and quiet hours.

Author: Animesh Kumar Dubey
"""

import pytest

from notifications import FakeClock, RateLimiter, UserProfile, in_quiet_hours, local_minute, quiet_hours_end

pytestmark = pytest.mark.unit

MIN = 60_000
DAY0 = 1_767_571_200_000  # 2026-01-05 00:00 UTC


def at(hh, mm=0):
    return DAY0 + (hh * 60 + mm) * MIN


def test_sliding_window_allows_limit_then_refuses():
    clock = FakeClock(0)
    rl = RateLimiter(clock, limit=3, window_ms=60 * MIN)
    assert [rl.allow(("ana", "sms")) for _ in range(4)] == [True, True, True, False]
    assert rl.remaining(("ana", "sms")) == 0
    assert rl.allow(("ana", "email")) and rl.allow(("bo", "sms"))  # keys are independent


def test_window_slides_rather_than_resetting_on_the_hour():
    clock = FakeClock(0)
    rl = RateLimiter(clock, limit=2, window_ms=60 * MIN)
    rl.allow("k")
    clock.advance(59 * MIN)
    rl.allow("k")
    clock.advance(MIN - 1)
    assert not rl.allow("k")  # first event is 1 ms short of leaving the window
    clock.advance(1)
    assert rl.allow("k")


def test_refused_events_are_not_counted():
    clock = FakeClock(0)
    rl = RateLimiter(clock, limit=1, window_ms=10)
    rl.allow("k")
    for _ in range(5):
        assert not rl.allow("k")
    clock.advance(10)
    assert rl.allow("k")


def test_rate_limiter_validation():
    with pytest.raises(ValueError):
        RateLimiter(FakeClock(), limit=0)


def test_local_minute_with_offsets():
    assert local_minute(UserProfile("a", utc_offset_minutes=0), at(1, 30)) == 90
    assert local_minute(UserProfile("a", utc_offset_minutes=-300), at(1, 30)) == 1_440 - 210  # 20:30 previous day
    assert local_minute(UserProfile("a", utc_offset_minutes=330), at(23)) == 270  # 04:30 next day


def test_quiet_hours_inside_one_day():
    p = UserProfile("a", quiet_start_minute=13 * 60, quiet_end_minute=14 * 60)
    assert not in_quiet_hours(p, at(12, 59))
    assert in_quiet_hours(p, at(13))
    assert not in_quiet_hours(p, at(14))
    assert quiet_hours_end(p, at(13, 20)) == at(14)


def test_quiet_hours_wrapping_midnight():
    p = UserProfile("a", quiet_start_minute=22 * 60, quiet_end_minute=7 * 60)
    assert in_quiet_hours(p, at(23)) and in_quiet_hours(p, at(3)) and not in_quiet_hours(p, at(12))
    assert quiet_hours_end(p, at(23)) == at(31)  # 07:00 the next day
    assert quiet_hours_end(p, at(6, 59)) == at(7)
    assert quiet_hours_end(p, at(12)) == at(12)  # not quiet: unchanged


def test_quiet_hours_end_rounds_to_the_minute():
    p = UserProfile("a", quiet_start_minute=0, quiet_end_minute=60)
    assert quiet_hours_end(p, at(0, 30) + 12_345) == at(1)


def test_quiet_hours_follow_the_users_time_zone():
    # 22:00-07:00 in New York (UTC-5): 03:00 UTC is 22:00 local -> quiet until 12:00 UTC.
    p = UserProfile("a", utc_offset_minutes=-300, quiet_start_minute=22 * 60, quiet_end_minute=7 * 60)
    assert not in_quiet_hours(p, at(2, 59))
    assert quiet_hours_end(p, at(3)) == at(12)


def test_no_or_empty_quiet_hours():
    assert not in_quiet_hours(UserProfile("a"), at(3))
    assert not in_quiet_hours(UserProfile("a", quiet_start_minute=60, quiet_end_minute=60), at(1))
