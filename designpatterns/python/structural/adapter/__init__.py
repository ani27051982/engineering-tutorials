"""Adapter pattern: ``FahrenheitToCelsiusAdapter`` fits a legacy sensor to ``TemperatureSensor``."""

from structural.adapter.temperature import (
    CelsiusSensor,
    FahrenheitToCelsiusAdapter,
    LegacyFahrenheitSensor,
    TemperatureSensor,
    average_celsius,
)

__all__ = [
    "CelsiusSensor",
    "FahrenheitToCelsiusAdapter",
    "LegacyFahrenheitSensor",
    "TemperatureSensor",
    "average_celsius",
]
