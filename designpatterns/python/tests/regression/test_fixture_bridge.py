"""Regression: every case in fixtures/regression/bridge.json, plus named bugs.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from structural.bridge import VOLUME_STEP, AdvancedRemote, BasicRemote, Device, Radio, Tv
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

FIXTURE = load_fixture("bridge")
DEVICES: dict[str, type[Device]] = {"tv": Tv, "radio": Radio}


def run(case: dict[str, Any]) -> list[str]:
    """Press every button of the case on a fresh remote; return the statuses."""
    device = DEVICES[case["device"]]()
    remote = AdvancedRemote(device) if case["remote"] == "advanced" else BasicRemote(device)
    out: list[str] = []
    for button, *args in case["ops"]:
        # A button the remote does not have is an error, like a missing method.
        press = getattr(remote, {"power": "toggle_power"}.get(button, button), None)
        if press is None:
            out.append("error")
            continue
        try:
            press(*args)
        except ValueError:
            out.append("error")
            continue
        out.append(remote.device.status())
    return out


def test_device_defaults_match_the_fixture() -> None:
    assert VOLUME_STEP == FIXTURE["volume_step"]
    for key, spec in FIXTURE["devices"].items():
        device = DEVICES[key]()
        assert (device.name, device.volume, device.channel_count()) == (spec["name"], spec["volume"], spec["channels"])


@pytest.mark.parametrize("case", FIXTURE["cases"], ids=lambda c: c["name"])
def test_bridge_case(case: dict[str, Any]) -> None:
    assert run(case) == case["expected"]


def test_channel_down_from_the_first_channel_wraps_instead_of_reaching_zero() -> None:
    """Bug: ``set_channel(channel - 1)`` without a wrap tried channel 0 (or -1 % n in C-like languages)."""
    radio = Radio()
    remote = BasicRemote(radio)
    remote.toggle_power()
    remote.channel_down()
    assert radio.channel == radio.channel_count()


def test_volume_up_near_the_top_clamps_instead_of_overshooting() -> None:
    """Bug: a remote that added the step itself pushed the volume to 105."""
    tv = Tv()
    tv.set_volume(95)
    remote = BasicRemote(tv)
    remote.toggle_power()
    remote.volume_up()
    assert tv.volume == 100
