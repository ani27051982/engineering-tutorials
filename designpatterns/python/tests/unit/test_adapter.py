"""Unit tests for the Adapter pattern (structural/adapter).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from structural.adapter import (
    CelsiusSensor,
    FahrenheitToCelsiusAdapter,
    LegacyFahrenheitSensor,
    TemperatureSensor,
    average_celsius,
)

pytestmark = pytest.mark.unit


@pytest.mark.parametrize(
    ("fahrenheit", "celsius"),
    [(32.0, 0.0), (212.0, 100.0), (-40.0, -40.0), (98.6, 37.0)],
)
def test_adapter_converts_fahrenheit_to_celsius(fahrenheit: float, celsius: float) -> None:
    adapter = FahrenheitToCelsiusAdapter(LegacyFahrenheitSensor(fahrenheit))
    assert adapter.read_celsius() == pytest.approx(celsius)


def test_adapter_reads_live_values_not_a_snapshot() -> None:
    legacy = LegacyFahrenheitSensor(32.0)
    adapter = FahrenheitToCelsiusAdapter(legacy)
    legacy.set_reading(212.0)
    assert adapter.read_celsius() == pytest.approx(100.0)


def test_adapter_satisfies_the_target_protocol() -> None:
    adapter = FahrenheitToCelsiusAdapter(LegacyFahrenheitSensor(50.0))
    assert isinstance(adapter, TemperatureSensor)
    # The legacy class does NOT fit the interface on its own; that is why we adapt.
    assert not isinstance(LegacyFahrenheitSensor(50.0), TemperatureSensor)


def test_client_mixes_adapted_and_native_sensors() -> None:
    sensors: list[TemperatureSensor] = [
        CelsiusSensor(20.0),
        FahrenheitToCelsiusAdapter(LegacyFahrenheitSensor(86.0)),  # 30 C
    ]
    assert average_celsius(sensors) == pytest.approx(25.0)


def test_average_of_no_sensors_is_an_error() -> None:
    with pytest.raises(ValueError):
        average_celsius([])
