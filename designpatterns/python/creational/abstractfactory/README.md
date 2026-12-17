# Abstract Factory

**Create families of related objects through one interface, without naming
their concrete classes.** A `WidgetFactory` makes a `Button` and a `Checkbox`
that belong together: `LightThemeFactory` only makes light widgets,
`DarkThemeFactory` only dark ones.

## How it works

- Each *product* has an abstract type (`Button`, `Checkbox`) and one concrete
  class per family (`LightButton`, `DarkButton`, ...).
- The *abstract factory* (`WidgetFactory`) has one creation method per product:
  `create_button(label)` and `create_checkbox(label, checked)`.
- Each *concrete factory* implements those methods for one family.
- The *client* (`LoginDialog`) receives one factory and builds every widget
  through it. Because it never calls a constructor itself, it cannot put a
  light button next to a dark checkbox: the family stays consistent by
  construction.
- `factory_for(theme)` is the one place where a name from configuration
  becomes a concrete factory.

Rendering is plain text so tests can compare it: `[Light Button: OK]`,
`[Dark Checkbox: x Remember me]` (`x` ticked, `_` not).

## When to use it

- Several products must be used together and must match (themes, database
  drivers with their connection/command/reader, cloud providers with their
  storage/queue/compute clients).
- You want to switch a whole family at once, typically from configuration.

## Trade-offs

- Pro: consistency is guaranteed; the client depends only on abstract types.
- Pro: a new family (a high-contrast theme) is one new factory plus its
  products; the client does not change.
- Con: a new *product* (a slider) changes the abstract factory and therefore
  every concrete factory.
- Con: more types than a simple factory method; for one product, a Factory
  Method is enough.

Compared with [Factory Method](../factorymethod/README.md): a factory method
creates *one* product; an abstract factory groups several factory methods so
their products agree.

## API

| Member | Meaning |
|---|---|
| `Button` | `theme`, `label`, `render()` |
| `Checkbox` | `theme`, `label`, `is_checked()`, `toggle()`, `render()` |
| `WidgetFactory` | `theme`, `create_button(label)`, `create_checkbox(label, checked=False)` |
| `LightThemeFactory`, `DarkThemeFactory` | concrete factories |
| `factory_for(theme)` | trimmed, case-insensitive lookup; unknown or blank -> `UnknownThemeError` (a `LookupError`) |
| `themes()` | `["dark", "light"]` |
| `LoginDialog(factory)` | `theme`, `render()` (checkbox, "Log in", "Cancel"), `toggle_remember()` |

A blank label raises `ValueError`; any other label is kept verbatim.

## Usage

```python
from creational.abstractfactory import LoginDialog, factory_for

dialog = LoginDialog(factory_for("dark"))
assert dialog.render() == [
    "[Dark Checkbox: _ Remember me]",
    "[Dark Button: Log in]",
    "[Dark Button: Cancel]",
]
```

## Common mistakes

- Creating one widget directly (`LightButton("Cancel")`) inside the client:
  it works in light mode and silently mixes themes in dark mode.
- Falling back to a default factory for an unknown name: a typo in the
  configuration then goes unnoticed. Fail fast instead.
- Putting `if theme == "dark"` checks in the client: that is exactly the
  branching the factory is meant to remove.

## How to run

The `main()` at the end of [widgets.py](widgets.py) is a runnable demo (the
same `LoginDialog` built from the light and the dark factory); run it from the
language folder:

```bash
cd designpatterns/python
python3 -m creational.abstractfactory.widgets
```
