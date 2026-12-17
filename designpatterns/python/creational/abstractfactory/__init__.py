"""Abstract Factory pattern: a themed widget kit that never mixes light and dark widgets.

Author: Animesh Kumar Dubey
"""

from creational.abstractfactory.widgets import (
    Button,
    Checkbox,
    DarkButton,
    DarkCheckbox,
    DarkThemeFactory,
    LightButton,
    LightCheckbox,
    LightThemeFactory,
    LoginDialog,
    UnknownThemeError,
    WidgetFactory,
    factory_for,
    themes,
)

__all__ = [
    "Button",
    "Checkbox",
    "DarkButton",
    "DarkCheckbox",
    "DarkThemeFactory",
    "LightButton",
    "LightCheckbox",
    "LightThemeFactory",
    "LoginDialog",
    "UnknownThemeError",
    "WidgetFactory",
    "factory_for",
    "themes",
]
