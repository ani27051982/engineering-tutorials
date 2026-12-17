"""Regression: every case in fixtures/regression/abstractfactory.json, plus named bugs.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from typing import Any

import pytest

from creational.abstractfactory import LoginDialog, UnknownThemeError, factory_for, themes
from tests.fixture_loader import load_fixture

pytestmark = pytest.mark.regression

FIXTURE = load_fixture("abstractfactory")


def apply(op: list[Any]) -> Any:
    """Run one independent op; expected failures become ``"error"``."""
    kind, theme, *args = op
    try:
        factory = factory_for(theme)
        if kind == "factory":
            return factory.theme
        if kind == "button":
            return factory.create_button(args[0]).render()
        if kind == "checkbox":
            return factory.create_checkbox(args[0], args[1]).render()
        if kind == "dialog":
            return LoginDialog(factory).render()
    except (UnknownThemeError, ValueError):
        return "error"
    raise ValueError(f"unknown op {kind!r}")


def test_known_themes_match_the_fixture() -> None:
    assert themes() == FIXTURE["themes"]


@pytest.mark.parametrize("case", FIXTURE["cases"], ids=lambda c: c["name"])
def test_abstractfactory_case(case: dict[str, Any]) -> None:
    assert [apply(op) for op in case["ops"]] == case["expected"]


def test_factory_lookup_must_not_fall_back_to_a_default_theme() -> None:
    """Bug: ``FACTORIES.get(name, LightThemeFactory)`` silently gave typos the light theme."""
    with pytest.raises(UnknownThemeError):
        factory_for("drak")


def test_dialog_widgets_must_all_come_from_the_given_factory() -> None:
    """Bug: a dialog that built its Cancel button with ``LightButton(...)`` mixed themes in dark mode."""
    lines = LoginDialog(factory_for("dark")).render()
    assert all(line.startswith("[Dark ") for line in lines)
