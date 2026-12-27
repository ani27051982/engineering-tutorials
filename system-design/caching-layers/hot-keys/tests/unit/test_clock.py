"""Unit tests for the injected clocks.

Author: Animesh Kumar Dubey
"""

import time

import pytest

from hotkeys.clock import FakeClock, SystemClock

pytestmark = pytest.mark.unit


def test_system_clock_starts_at_wall_time_and_ignores_a_wall_clock_set_back(monkeypatch):
    clock = SystemClock()
    first = clock.now_ms()
    assert abs(first - time.time() * 1000) < 60_000
    monkeypatch.setattr(time, "time_ns", lambda: 0)  # time synchronisation sets the wall clock back
    assert clock.now_ms() >= first


def test_fake_clock_never_goes_back():
    clock = FakeClock(10)
    clock.set(12.5)
    clock.advance(1)
    assert clock.now_ms() == 13.5
    with pytest.raises(ValueError):
        clock.set(13)
    with pytest.raises(ValueError):
        clock.advance(-1)
