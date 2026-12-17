"""Integration: Bridge + Observer.

Two remotes (a basic one for the TV, an advanced one for the radio) publish
the device status after every press on one EventBus. A "display" subscriber
shows what happened; it never knows which remote or device produced it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from behavioral.observer import EventBus, RecordingSubscriber
from structural.bridge import AdvancedRemote, BasicRemote, Radio, Tv

pytestmark = pytest.mark.integration


def test_presses_on_any_remote_reach_the_display() -> None:
    bus, log = EventBus(), list[str]()
    bus.subscribe(RecordingSubscriber("display", log), "device.status")
    tv_remote, radio_remote = BasicRemote(Tv()), AdvancedRemote(Radio())

    def press(remote: BasicRemote, button: str, *args: int) -> None:
        getattr(remote, button)(*args)
        bus.publish("device.status", remote.device.status())

    press(tv_remote, "toggle_power")
    press(radio_remote, "toggle_power")
    press(radio_remote, "tune", 4)
    press(tv_remote, "channel_down")
    press(radio_remote, "mute")

    assert log == [
        "display:Tv: on, volume 30, channel 1",
        "display:Radio: on, volume 20, channel 1",
        "display:Radio: on, volume 20, channel 4",
        "display:Tv: on, volume 30, channel 99",
        "display:Radio: on, volume 0, channel 4",
    ]
