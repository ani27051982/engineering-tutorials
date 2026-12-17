"""Unit tests for the Bridge pattern (structural/bridge).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from structural.bridge import VOLUME_STEP, AdvancedRemote, BasicRemote, Radio, Tv

pytestmark = pytest.mark.unit


def test_devices_start_off_with_their_defaults() -> None:
    assert Tv().status() == "Tv: off, volume 30, channel 1"
    assert Radio().status() == "Radio: off, volume 20, channel 1"
    assert (Tv().channel_count(), Radio().channel_count()) == (99, 5)


def test_device_clamps_volume() -> None:
    tv = Tv()
    tv.set_volume(250)
    assert tv.volume == 100
    tv.set_volume(-5)
    assert tv.volume == 0


@pytest.mark.parametrize("channel", [0, 6, -1])
def test_device_rejects_missing_channel_and_keeps_state(channel: int) -> None:
    radio = Radio()
    radio.set_channel(3)
    with pytest.raises(ValueError):
        radio.set_channel(channel)
    assert radio.channel == 3


def test_the_same_remote_class_drives_both_devices() -> None:
    for device in (Tv(), Radio()):
        remote = BasicRemote(device)
        remote.toggle_power()
        remote.volume_up()
        assert device.is_enabled() and device.volume % VOLUME_STEP == 0
        remote.toggle_power()
        assert not device.is_enabled()


def test_buttons_are_ignored_while_off() -> None:
    tv = Tv()
    remote = AdvancedRemote(tv)
    remote.volume_up()
    remote.channel_down()
    remote.mute()
    remote.tune(500)  # not validated while off
    assert tv.status() == "Tv: off, volume 30, channel 1"


def test_channel_wraps_both_ways() -> None:
    radio = Radio()
    remote = BasicRemote(radio)
    remote.toggle_power()
    remote.channel_down()
    assert radio.channel == 5
    remote.channel_up()
    assert radio.channel == 1


def test_advanced_remote_mutes_and_tunes() -> None:
    tv = Tv()
    remote = AdvancedRemote(tv)
    remote.toggle_power()
    remote.mute()
    remote.tune(42)
    assert tv.status() == "Tv: on, volume 0, channel 42"
    with pytest.raises(ValueError):
        remote.tune(100)
    assert tv.channel == 42


def test_power_cycle_keeps_volume_and_channel() -> None:
    radio = Radio()
    remote = BasicRemote(radio)
    remote.toggle_power()
    remote.channel_up()
    remote.volume_up()
    remote.toggle_power()
    remote.toggle_power()
    assert radio.status() == "Radio: on, volume 30, channel 2"
    assert remote.device is radio
