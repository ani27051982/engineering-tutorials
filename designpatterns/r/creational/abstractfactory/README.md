# Abstract Factory (R)

**What it is.** One interface that creates a whole *family* of related objects without
naming their concrete classes. A `WidgetFactory` makes a `Button` and a `Checkbox` that
belong together: `LightThemeFactory` only makes light widgets, `DarkThemeFactory` only
dark ones.

## How it works

* Each *product* is an abstract R6 class (`Button`, `Checkbox`) with one subclass per
  family (`LightButton`, `DarkButton`, `LightCheckbox`, `DarkCheckbox`) that only fixes
  `theme()`; rendering is shared.
* The *abstract factory*, `WidgetFactory`, has one creation method per product:
  `create_button(label)` and `create_checkbox(label, checked)`.
* The *client*, `LoginDialog`, receives one factory and builds every widget through it.
  It never calls `LightButton$new()` itself, so it cannot put a light button next to a
  dark checkbox: the family stays consistent by construction.
* `factory_for(theme)` is the one place where a configuration string becomes a family
  (trimmed, case-insensitive).

Rendering is plain text so tests can compare it: `[Light Button: OK]`,
`[Dark Checkbox: x Remember me]` (`x` ticked, `_` not). It matches
`fixtures/regression/abstractfactory.json`.

## When to use it

* Several products must be used together and must match (UI themes, a database driver's
  connection and result classes, a set of plotting defaults).
* You want to switch a whole family at once, usually from configuration.

## Trade-offs

| Pros | Cons |
|---|---|
| Consistency is guaranteed; the client depends only on abstract classes | A new *product* (a slider) changes `WidgetFactory` and every factory |
| A new family is one new factory plus its products; the client does not change | More classes than a single [factory method](../factorymethod/README.md), which is enough for one product |

## API

| Name | Purpose |
|---|---|
| `Button` | `theme()`, `label()`, `render()` |
| `Checkbox` | `theme()`, `label()`, `is_checked()`, `toggle()`, `render()` |
| `WidgetFactory` | `theme()`, `create_button(label)`, `create_checkbox(label, checked = FALSE)` |
| `LightThemeFactory`, `DarkThemeFactory` | The concrete factories |
| `factory_for(theme)` | Lookup; unknown or blank → `unknown_theme_error` |
| `themes()` | `c("dark", "light")` |
| `LoginDialog$new(factory)` | `theme()`, `render()` (checkbox, "Log in", "Cancel"), `toggle_remember()` |

A blank label raises `blank_label_error`; any other label is kept verbatim.

## Usage

```r
dialog <- LoginDialog$new(factory_for("  Dark "))
dialog$render()
# "[Dark Checkbox: _ Remember me]" "[Dark Button: Log in]" "[Dark Button: Cancel]"
dialog$toggle_remember()
```

## Common mistakes

* Calling `LightButton$new("Cancel")` inside the client: fine in light mode, a mixed
  theme in dark mode.
* Falling back to a default factory for an unknown name: a configuration typo then goes
  unnoticed. `factory_for()` fails loudly instead.
* `if (theme == "dark")` branches in the client: exactly what the factory removes.

## How to run

`abstractfactory.R` ends with a demo that exercises this lesson and prints each step; it
sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as
a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript creational/abstractfactory/abstractfactory.R
```
