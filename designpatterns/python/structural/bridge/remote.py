"""Bridge: split one hierarchy into two that vary independently.

Without the pattern, remotes and devices multiply: ``BasicTvRemote``,
``BasicRadioRemote``, ``AdvancedTvRemote``, ... one class per combination.
The Bridge splits them:

* the **implementation** side, :class:`Device` (``Tv``, ``Radio``), knows how
  to switch on, hold a volume and tune a channel;
* the **abstraction** side, :class:`BasicRemote` and :class:`AdvancedRemote`,
  holds a reference to *some* device (the bridge) and builds user-facing
  buttons out of the device's primitive operations only.

Adding a remote or a device is one new class; every remote works with every
device. Behaviour (status format, clamping, wrapping) is fixed by
``designpatterns/contracts/gof1.md`` and ``fixtures/regression/bridge.json``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

#: How much one press of volume up/down changes the volume.
VOLUME_STEP = 10


class Device:
    """The implementation interface, with the state every device shares.

    Subclasses only choose a name, a starting volume and how many channels
    exist. Invariants: ``0 <= volume <= 100`` and ``1 <= channel <= channel_count``.
    """

    #: Display name used by :meth:`status`.
    NAME = "Device"
    #: Volume a new device starts with.
    START_VOLUME = 50
    #: Channels are numbered 1..CHANNELS.
    CHANNELS = 1

    def __init__(self) -> None:
        """A new device is off, at its start volume, on channel 1."""
        self._enabled = False
        self._volume = self.START_VOLUME
        self._channel = 1

    @property
    def name(self) -> str:
        """Display name, e.g. ``"Tv"``."""
        return self.NAME

    def is_enabled(self) -> bool:
        """Return whether the device is switched on."""
        return self._enabled

    def enable(self) -> None:
        """Switch on (no-op when already on)."""
        self._enabled = True

    def disable(self) -> None:
        """Switch off (no-op when already off). Volume and channel are kept."""
        self._enabled = False

    @property
    def volume(self) -> int:
        """Current volume, 0..100."""
        return self._volume

    def set_volume(self, volume: int) -> None:
        """Set the volume, clamped to 0..100.

        The device clamps because the physical range is the device's business;
        remotes may ask for anything and never check.
        """
        self._volume = max(0, min(100, volume))

    @property
    def channel(self) -> int:
        """Current channel, 1..channel_count."""
        return self._channel

    def channel_count(self) -> int:
        """Return how many channels the device has."""
        return self.CHANNELS

    def set_channel(self, channel: int) -> None:
        """Tune to ``channel``.

        Raises:
            ValueError: if ``channel`` is not in ``1..channel_count()``; nothing changes.
        """
        if not 1 <= channel <= self.channel_count():
            raise ValueError(f"{self.name} has no channel {channel} (1..{self.channel_count()})")
        self._channel = channel

    def status(self) -> str:
        """Return e.g. ``"Tv: on, volume 30, channel 1"``."""
        power = "on" if self._enabled else "off"
        return f"{self.name}: {power}, volume {self._volume}, channel {self._channel}"


class Tv(Device):
    """Concrete implementation: a TV with 99 channels, starting at volume 30."""

    NAME = "Tv"
    START_VOLUME = 30
    CHANNELS = 99


class Radio(Device):
    """Concrete implementation: a radio with 5 preset stations, starting at volume 20."""

    NAME = "Radio"
    START_VOLUME = 20
    CHANNELS = 5


class BasicRemote:
    """The abstraction: buttons built only from :class:`Device` operations.

    While the device is off every button except power is ignored, as on a
    real remote. That rule lives here, in the abstraction, so every device
    gets it for free.
    """

    def __init__(self, device: Device) -> None:
        """Bridge this remote to ``device`` (any :class:`Device`)."""
        self._device = device

    @property
    def device(self) -> Device:
        """The device this remote controls."""
        return self._device

    def toggle_power(self) -> None:
        """Switch the device on if it is off, off if it is on."""
        if self._device.is_enabled():
            self._device.disable()
        else:
            self._device.enable()

    def volume_up(self) -> None:
        """Raise the volume by :data:`VOLUME_STEP` (the device clamps at 100)."""
        if self._device.is_enabled():
            self._device.set_volume(self._device.volume + VOLUME_STEP)

    def volume_down(self) -> None:
        """Lower the volume by :data:`VOLUME_STEP` (the device clamps at 0)."""
        if self._device.is_enabled():
            self._device.set_volume(self._device.volume - VOLUME_STEP)

    def channel_up(self) -> None:
        """Next channel; after the last one comes channel 1."""
        if self._device.is_enabled():
            d = self._device
            d.set_channel(1 if d.channel == d.channel_count() else d.channel + 1)

    def channel_down(self) -> None:
        """Previous channel; before channel 1 comes the last one."""
        if self._device.is_enabled():
            d = self._device
            # Written out instead of a modulo: other languages' % keeps the sign of
            # a negative operand, and the explicit wrap reads the same everywhere.
            d.set_channel(d.channel_count() if d.channel == 1 else d.channel - 1)


class AdvancedRemote(BasicRemote):
    """A refined abstraction: extends the remote, still works with any device."""

    def mute(self) -> None:
        """Set the volume to 0 (ignored while the device is off)."""
        if self._device.is_enabled():
            self._device.set_volume(0)

    def tune(self, channel: int) -> None:
        """Jump straight to ``channel`` (ignored while the device is off).

        Raises:
            ValueError: if the device has no such channel.
        """
        if self._device.is_enabled():
            self._device.set_channel(channel)


def main() -> None:
    """Demo: both remotes drive both devices; clamping, wrapping and an invalid channel.

    Run from ``designpatterns/python``::

        python3 -m structural.bridge.remote
    """
    print("== Bridge (remotes x devices) ==")
    tv = Tv()
    remote = BasicRemote(tv)
    print(f"new Tv -> {tv.status()}")
    # While the device is off, only the power button does anything.
    remote.volume_up()
    print(f"volume_up() while off -> {tv.status()}")
    remote.toggle_power()
    remote.volume_up()
    remote.channel_down()
    print(f"power on, volume_up, channel_down (wraps 1 -> 99) -> {tv.status()}")

    radio = Radio()
    advanced = AdvancedRemote(radio)  # the same remote classes work with any Device
    advanced.toggle_power()
    advanced.tune(5)
    advanced.channel_up()
    print(f"Radio: power on, tune(5), channel_up (wraps 5 -> 1) -> {radio.status()}")
    for _ in range(10):
        advanced.volume_up()
    print(f"volume_up() x10 (device clamps at 100) -> {radio.status()}")
    advanced.mute()
    print(f"mute() -> {radio.status()}")
    try:
        advanced.tune(7)
    except ValueError as exc:
        print(f"tune(7) -> error: {exc}; {radio.status()}")


if __name__ == "__main__":
    main()
