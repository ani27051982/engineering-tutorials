"""Abstract Factory: create a whole *family* of related objects through one interface.

A UI kit has two themes. Each theme needs a button and a checkbox that look
alike. ``WidgetFactory`` is the abstract factory: one ``create_*`` method per
product. ``LightThemeFactory`` and ``DarkThemeFactory`` are the concrete
factories, and each one only ever makes products of its own theme.

The client (``LoginDialog``) receives *one* factory and builds every widget
through it. It never names a concrete class, so it cannot put a light button
next to a dark checkbox: consistency is guaranteed by construction, not by
discipline.

Rendering is plain text so the fixtures can compare it:
``[Light Button: OK]`` and ``[Dark Checkbox: x Remember me]`` (``x`` checked,
``_`` unchecked). See ``designpatterns/contracts/gof1.md``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from abc import ABC, abstractmethod


class UnknownThemeError(LookupError):
    """Raised by :func:`factory_for` for an unknown or blank theme name."""


def _require_label(label: str) -> str:
    # The label is kept verbatim (no trimming): what the caller passed is what
    # the user sees. Only an invisible label is refused.
    if not label.strip():
        raise ValueError("a widget label must not be blank")
    return label


class Button(ABC):
    """Abstract product A: a clickable button."""

    def __init__(self, label: str) -> None:
        """Create a button with a non-blank ``label`` (``ValueError`` otherwise)."""
        self._label = _require_label(label)

    @property
    @abstractmethod
    def theme(self) -> str:
        """Theme of the family this product belongs to: ``"light"`` or ``"dark"``."""

    @property
    def label(self) -> str:
        """The label, exactly as given."""
        return self._label

    def render(self) -> str:
        """Text rendering, e.g. ``[Light Button: OK]``."""
        return f"[{self.theme.capitalize()} Button: {self._label}]"


class Checkbox(ABC):
    """Abstract product B: a checkbox with a label and a checked state."""

    def __init__(self, label: str, checked: bool = False) -> None:
        """Create a checkbox with a non-blank ``label`` (``ValueError`` otherwise)."""
        self._label = _require_label(label)
        self._checked = checked

    @property
    @abstractmethod
    def theme(self) -> str:
        """Theme of the family this product belongs to."""

    @property
    def label(self) -> str:
        """The label, exactly as given."""
        return self._label

    def is_checked(self) -> bool:
        """Return whether the box is ticked."""
        return self._checked

    def toggle(self) -> None:
        """Tick an unticked box or untick a ticked one."""
        self._checked = not self._checked

    def render(self) -> str:
        """Text rendering, e.g. ``[Dark Checkbox: x Remember me]``."""
        mark = "x" if self._checked else "_"
        return f"[{self.theme.capitalize()} Checkbox: {mark} {self._label}]"


class LightButton(Button):
    """Concrete product: a button of the light theme."""

    @property
    def theme(self) -> str:
        """Always ``"light"``."""
        return "light"


class LightCheckbox(Checkbox):
    """Concrete product: a checkbox of the light theme."""

    @property
    def theme(self) -> str:
        """Always ``"light"``."""
        return "light"


class DarkButton(Button):
    """Concrete product: a button of the dark theme."""

    @property
    def theme(self) -> str:
        """Always ``"dark"``."""
        return "dark"


class DarkCheckbox(Checkbox):
    """Concrete product: a checkbox of the dark theme."""

    @property
    def theme(self) -> str:
        """Always ``"dark"``."""
        return "dark"


class WidgetFactory(ABC):
    """The abstract factory: one creation method per product of the family."""

    #: Theme of every product this factory makes.
    theme: str = ""

    @abstractmethod
    def create_button(self, label: str) -> Button:
        """Return a new button of this factory's theme."""

    @abstractmethod
    def create_checkbox(self, label: str, checked: bool = False) -> Checkbox:
        """Return a new checkbox of this factory's theme."""


class LightThemeFactory(WidgetFactory):
    """Concrete factory: makes only light widgets."""

    theme = "light"

    def create_button(self, label: str) -> Button:
        """Return a :class:`LightButton`."""
        return LightButton(label)

    def create_checkbox(self, label: str, checked: bool = False) -> Checkbox:
        """Return a :class:`LightCheckbox`."""
        return LightCheckbox(label, checked)


class DarkThemeFactory(WidgetFactory):
    """Concrete factory: makes only dark widgets."""

    theme = "dark"

    def create_button(self, label: str) -> Button:
        """Return a :class:`DarkButton`."""
        return DarkButton(label)

    def create_checkbox(self, label: str, checked: bool = False) -> Checkbox:
        """Return a :class:`DarkCheckbox`."""
        return DarkCheckbox(label, checked)


# Theme name -> factory class. Classes, not instances: factories are cheap and
# stateless here, but a fresh object per lookup keeps callers independent.
_FACTORIES: dict[str, type[WidgetFactory]] = {"light": LightThemeFactory, "dark": DarkThemeFactory}


def themes() -> list[str]:
    """Return the known theme names, sorted: ``["dark", "light"]``."""
    return sorted(_FACTORIES)


def factory_for(theme: str) -> WidgetFactory:
    """Return the factory for ``theme`` (trimmed, case-insensitive).

    This is the only place that maps a name to a concrete factory, typically
    called once at start-up with a value from configuration.

    Raises:
        UnknownThemeError: for an unknown, empty or whitespace-only name.
    """
    key = theme.strip().lower()
    if key not in _FACTORIES:
        raise UnknownThemeError(f"unknown theme {theme!r}; known: {', '.join(themes())}")
    return _FACTORIES[key]()


class LoginDialog:
    """The client: builds a small login form from whatever factory it is given.

    It knows only :class:`WidgetFactory`, :class:`Button` and :class:`Checkbox`,
    so switching the whole dialog to another theme is a different factory, not
    a code change here.
    """

    def __init__(self, factory: WidgetFactory) -> None:
        """Create the dialog's widgets, all through ``factory``."""
        self._factory = factory
        self._remember = factory.create_checkbox("Remember me", False)
        self._buttons = [factory.create_button("Log in"), factory.create_button("Cancel")]

    @property
    def theme(self) -> str:
        """Theme of the factory the dialog was built with."""
        return self._factory.theme

    def toggle_remember(self) -> None:
        """Tick or untick the "Remember me" checkbox."""
        self._remember.toggle()

    def render(self) -> list[str]:
        """Return one line per widget: the checkbox, then "Log in", then "Cancel"."""
        return [self._remember.render(), *(b.render() for b in self._buttons)]


def main() -> None:
    """Demo: the same ``LoginDialog`` built from the light and the dark factory.

    Run from ``designpatterns/python``::

        python3 -m creational.abstractfactory.widgets
    """
    print("== Abstract Factory (themed widgets) ==")
    print(f"themes() -> {themes()}")
    for theme in ("light", " DARK "):
        # The dialog is the same code each time; only the factory differs,
        # so every widget in it is guaranteed to share one theme.
        dialog = LoginDialog(factory_for(theme))
        print(f"LoginDialog(factory_for({theme!r})) -> theme {dialog.theme}")
        for line in dialog.render():
            print(f"  {line}")
    dark = LoginDialog(DarkThemeFactory())
    dark.toggle_remember()
    print(f"dark dialog after toggle_remember() -> {dark.render()[0]}")
    button = LightThemeFactory().create_button("OK")
    print(f"LightThemeFactory().create_button('OK') -> {button.render()} ({type(button).__name__})")
    try:
        factory_for("solarized")
    except UnknownThemeError as exc:
        print(f"factory_for('solarized') -> error: {exc}")
    try:
        DarkThemeFactory().create_button("   ")
    except ValueError as exc:
        print(f"create_button('   ') -> error: {exc}")


if __name__ == "__main__":
    main()
