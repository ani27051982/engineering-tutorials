# Abstract Factory (Rust)

**What it is.** One interface that creates a whole *family* of related
objects without naming their concrete types. A `WidgetFactory` makes a
`Button` and a `Checkbox` that belong together: `LightThemeFactory` only makes
light widgets, `DarkThemeFactory` only dark ones.

## How it works

* Each *product* is a trait (`Button`, `Checkbox`) with one concrete struct
  per family (`LightButton`, `DarkButton`, `LightCheckbox`, `DarkCheckbox`).
  A `family!` macro generates a family's three types, so the light and dark
  families cannot drift apart.
* The *abstract factory* is the `WidgetFactory` trait, with one creation
  method per product: `create_button(label)` and
  `create_checkbox(label, checked)`, both returning `Box<dyn ...>`.
* The *client* (`LoginDialog`) receives one `&dyn WidgetFactory` and builds
  every widget through it. It never names a concrete type, so it cannot put a
  light button next to a dark checkbox.
* `factory_for(theme)` is the one place where a configuration string becomes
  a factory (trimmed, case-insensitive). The factories have no state, so it
  hands out `&'static` references to two `static` instances.

Rendering is plain text so tests can compare it: `[Light Button: OK]`,
`[Dark Checkbox: x Remember me]` (`x` ticked, `_` not). It matches
`designpatterns/fixtures/regression/abstractfactory.json`.

## When to use it

* Several products must be used together and must match (UI themes, a
  database driver's connection/statement/rows, a cloud SDK's clients).
* You want to switch a whole family at once, usually from configuration.

## Trade-offs

* Pro: consistency is guaranteed; the client depends only on traits.
* Pro: a new family (high contrast) is one more `family!` line; the client
  does not change.
* Con: a new *product* (a slider) changes the `WidgetFactory` trait and so
  every factory.
* Con: trait objects mean a heap allocation and dynamic dispatch per widget;
  a generic `LoginDialog<F: WidgetFactory>` would avoid that at the cost of
  choosing the theme at compile time.
* For one product a [factory method](../factorymethod/README.md) is enough.

## API

| Item | Meaning |
|---|---|
| `trait Button` | `theme()`, `label()`, `render()` |
| `trait Checkbox` | `theme()`, `label()`, `is_checked()`, `toggle(&mut self)`, `render()` |
| `trait WidgetFactory` | `theme()`, `create_button(label)`, `create_checkbox(label, checked)` → `Result<Box<dyn ...>, WidgetError>` |
| `LightThemeFactory`, `DarkThemeFactory` | the concrete factories (unit structs) |
| `factory_for(theme)` | `Result<&'static dyn WidgetFactory, WidgetError>` |
| `themes()` | `["dark", "light"]` |
| `LoginDialog::new(factory)` | `theme()`, `render()` (checkbox, "Log in", "Cancel"), `toggle_remember()` |
| `WidgetError` | `UnknownTheme(name)`, `BlankLabel` |

Labels are kept verbatim (`" Go "` renders as `[Dark Button:  Go ]`); only an
empty or whitespace-only label is refused.

## Usage

```rust
use designpatterns::creational::abstractfactory::{factory_for, LoginDialog};

let mut dialog = LoginDialog::new(factory_for("  Dark ")?)?;
dialog.toggle_remember();
assert_eq!(dialog.render()[0], "[Dark Checkbox: x Remember me]");
```

## Common mistakes

* Building one widget directly (`Box::new(LightButton { .. })`) inside the
  client: fine in light mode, a mixed theme in dark mode. (Here the fields are
  private, so only the factories can build widgets.)
* Falling back to a default factory for an unknown name: a configuration typo
  then goes unnoticed. Return `WidgetError::UnknownTheme` instead.
* `match theme { ... }` in the client: that is the branching the factory
  exists to remove.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example creational_abstractfactory
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
