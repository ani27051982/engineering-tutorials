"""Unit tests for the Abstract Factory pattern (creational/abstractfactory).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import pytest

from creational.abstractfactory import (
    Button,
    Checkbox,
    DarkThemeFactory,
    LightButton,
    LightThemeFactory,
    LoginDialog,
    UnknownThemeError,
    WidgetFactory,
    factory_for,
    themes,
)

pytestmark = pytest.mark.unit


def test_light_factory_makes_only_light_products() -> None:
    factory = LightThemeFactory()
    button, box = factory.create_button("OK"), factory.create_checkbox("Remember me", True)
    assert (button.theme, box.theme, factory.theme) == ("light", "light", "light")
    assert button.render() == "[Light Button: OK]"
    assert box.render() == "[Light Checkbox: x Remember me]"


def test_dark_factory_makes_only_dark_products() -> None:
    factory = DarkThemeFactory()
    assert factory.create_button("OK").render() == "[Dark Button: OK]"
    assert factory.create_checkbox("Subscribe").render() == "[Dark Checkbox: _ Subscribe]"


def test_checkbox_toggle_flips_the_mark() -> None:
    box = DarkThemeFactory().create_checkbox("Remember me", False)
    box.toggle()
    assert box.is_checked() and box.render() == "[Dark Checkbox: x Remember me]"
    box.toggle()
    assert not box.is_checked()


def test_factory_for_trims_and_ignores_case() -> None:
    assert isinstance(factory_for("  Dark "), DarkThemeFactory)
    assert isinstance(factory_for("LIGHT"), LightThemeFactory)
    assert themes() == ["dark", "light"]


@pytest.mark.parametrize("name", ["blue", "", "   "])
def test_factory_for_rejects_unknown_or_blank_theme(name: str) -> None:
    with pytest.raises(UnknownThemeError):
        factory_for(name)


def test_labels_are_kept_verbatim_but_blank_labels_fail() -> None:
    assert LightButton(" Go ").label == " Go "
    with pytest.raises(ValueError):
        LightThemeFactory().create_button("")
    with pytest.raises(ValueError):
        DarkThemeFactory().create_checkbox("  ", True)


def test_login_dialog_uses_one_family() -> None:
    dialog = LoginDialog(factory_for("dark"))
    assert dialog.theme == "dark"
    dialog.toggle_remember()
    assert dialog.render() == ["[Dark Checkbox: x Remember me]", "[Dark Button: Log in]", "[Dark Button: Cancel]"]


def test_a_new_family_needs_no_change_in_the_client() -> None:
    class ContrastButton(Button):
        @property
        def theme(self) -> str:
            return "contrast"

    class ContrastCheckbox(Checkbox):
        @property
        def theme(self) -> str:
            return "contrast"

    class ContrastFactory(WidgetFactory):
        theme = "contrast"

        def create_button(self, label: str) -> Button:
            return ContrastButton(label)

        def create_checkbox(self, label: str, checked: bool = False) -> Checkbox:
            return ContrastCheckbox(label, checked)

    assert LoginDialog(ContrastFactory()).render() == [
        "[Contrast Checkbox: _ Remember me]",
        "[Contrast Button: Log in]",
        "[Contrast Button: Cancel]",
    ]
