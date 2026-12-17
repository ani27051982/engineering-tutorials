"""Adapter: make a legacy Fahrenheit sensor fit a Celsius interface.

New code expects a ``TemperatureSensor`` with ``read_celsius()``. An old
vendor class only offers ``get_temperature_f()`` and we cannot change it. The
adapter wraps the old object and translates calls and units, so client code
stays unaware that the legacy class exists.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Protocol, runtime_checkable


@runtime_checkable
class TemperatureSensor(Protocol):
    """Target interface: a sensor that reports degrees Celsius."""

    def read_celsius(self) -> float:
        """Return the current temperature in degrees Celsius."""
        ...


class LegacyFahrenheitSensor:
    """Adaptee: third-party code with an incompatible interface (do not modify).

    Readings are set by the test or simulation through :meth:`set_reading`.
    """

    def __init__(self, fahrenheit: float) -> None:
        """Create a sensor whose current reading is ``fahrenheit``."""
        self._fahrenheit = fahrenheit

    def get_temperature_f(self) -> float:
        """Return the current reading in degrees Fahrenheit."""
        return self._fahrenheit

    def set_reading(self, fahrenheit: float) -> None:
        """Simulate the physical temperature changing."""
        self._fahrenheit = fahrenheit


class FahrenheitToCelsiusAdapter:
    """Adapter: exposes a :class:`LegacyFahrenheitSensor` as a :class:`TemperatureSensor`.

    It uses composition (it *has* a legacy sensor) rather than inheritance, so
    it works with any object that has ``get_temperature_f()``.
    """

    def __init__(self, legacy: LegacyFahrenheitSensor) -> None:
        """Wrap ``legacy``."""
        self._legacy = legacy

    def read_celsius(self) -> float:
        """Read the legacy sensor and convert: C = (F - 32) * 5 / 9."""
        return (self._legacy.get_temperature_f() - 32.0) * 5.0 / 9.0


class CelsiusSensor:
    """A modern sensor that already speaks Celsius (no adapter needed)."""

    def __init__(self, celsius: float) -> None:
        """Create a sensor whose current reading is ``celsius``."""
        self._celsius = celsius

    def read_celsius(self) -> float:
        """Return the current reading in degrees Celsius."""
        return self._celsius


def average_celsius(sensors: list[TemperatureSensor]) -> float:
    """Client code: average several sensors, whatever their origin.

    Raises:
        ValueError: if ``sensors`` is empty.
    """
    if not sensors:
        raise ValueError("need at least one sensor")
    return sum(s.read_celsius() for s in sensors) / len(sensors)


def main() -> None:
    """Demo: a legacy Fahrenheit sensor used, through the adapter, by Celsius-only client code.

    Run from ``designpatterns/python``::

        python3 -m structural.adapter.temperature
    """
    print("== Adapter (Fahrenheit -> Celsius) ==")
    legacy = LegacyFahrenheitSensor(212.0)
    adapter = FahrenheitToCelsiusAdapter(legacy)
    print(f"legacy.get_temperature_f() -> {legacy.get_temperature_f()} F")
    print(f"adapter.read_celsius() -> {adapter.read_celsius():.1f} C")
    # The adapter reads through to the live object, so later changes show up.
    legacy.set_reading(32.0)
    print(f"legacy.set_reading(32.0); adapter.read_celsius() -> {adapter.read_celsius():.1f} C")
    print(f"adapter fits the TemperatureSensor protocol -> {isinstance(adapter, TemperatureSensor)}")
    print(f"legacy sensor fits it without the adapter -> {isinstance(legacy, TemperatureSensor)}")
    # The client mixes old and new sensors without knowing which is which.
    cold = FahrenheitToCelsiusAdapter(LegacyFahrenheitSensor(-40.0))
    sensors: list[TemperatureSensor] = [CelsiusSensor(20.0), adapter, cold]
    print(f"average_celsius([20 C, 32 F, -40 F]) -> {average_celsius(sensors):.2f} C")
    try:
        average_celsius([])
    except ValueError as exc:
        print(f"average_celsius([]) -> error: {exc}")


if __name__ == "__main__":
    main()
