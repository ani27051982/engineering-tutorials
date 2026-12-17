# Abstract Factory

Package `creational.abstractfactory` · tests: `tests/unit/creational/abstractfactory/`, plus the integration and regression suites.

## How to run

`LoginDialog.java` has a `main` that runs this lesson on a small example and prints one line per step: the same `LoginDialog` code is built with the light and the dark factory and always gets a matching family of widgets; toggling the checkbox re-renders it; an unknown theme and a blank label are rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=creational.abstractfactory.LoginDialog
# or without make:
mvn -q compile && java -cp target/classes creational.abstractfactory.LoginDialog
```

## Concept
Creates *families* of related objects through one interface, without naming their concrete classes. A `WidgetFactory` makes a `Button` and a `Checkbox` that belong together: `LightThemeFactory` makes only `LightButton`/`LightCheckbox`, `DarkThemeFactory` only the dark ones. Renderings match `fixtures/regression/abstractfactory.json`: `[Light Button: OK]`, `[Dark Checkbox: x Remember me]` (`x` ticked, `_` empty).

## How it works
- Each product has an interface (`Button`, `Checkbox`) and one class per family.
- The abstract factory has one creation method per product: `createButton(label)`, `createCheckbox(label, checked)`.
- The client, `LoginDialog`, receives one factory and builds every widget through it. It never calls a constructor, so it cannot put a light button next to a dark checkbox: consistency holds by construction.
- `WidgetFactories.factoryFor(theme)` is the one place where a name from configuration becomes a concrete factory (trimmed, case-insensitive, no silent default).

## When to use it
- Several products must be used together and must match: UI themes, database drivers (connection + statement + result set), cloud SDKs (storage + queue + compute).
- A whole family should be switched at once, usually from configuration.

## Trade-offs
| Pro | Con |
|---|---|
| Products of one family always match | A new *product* (a slider) changes the interface and every factory |
| Clients depend only on interfaces | More types than a single factory method |
| A new family is one factory plus its products; clients are untouched | Overkill when there is only one product |

A [Factory Method](../factorymethod/README.md) creates one product; an abstract factory groups several factory methods so that their products agree.

## API
| Member | Meaning |
|---|---|
| `Button` | `theme()`, `label()`, `render()` |
| `Checkbox` | `theme()`, `label()`, `isChecked()`, `toggle()`, `render()` |
| `WidgetFactory` | `theme()`, `createButton(label)`, `createCheckbox(label, checked)`; blank label: `IllegalArgumentException` |
| `LightThemeFactory`, `DarkThemeFactory` | concrete factories |
| `WidgetFactories.factoryFor(theme)` | lookup; unknown or blank: `UnknownThemeException` (an `IllegalArgumentException`) |
| `WidgetFactories.themes()` | `[dark, light]` |
| `LoginDialog(factory)` | `theme()`, `render()` (checkbox, "Log in", "Cancel"), `toggleRemember()` |

Labels are kept verbatim: `" Go "` renders as `[Dark Button:  Go ]`.

## Usage
```java
LoginDialog dialog = new LoginDialog(WidgetFactories.factoryFor(settings.theme()));
dialog.render(); // [[Dark Checkbox: _ Remember me], [Dark Button: Log in], [Dark Button: Cancel]]
```

## Common mistakes
- Creating one widget directly (`new LightButton("Cancel")`) inside the client: fine in light mode, mixed themes in dark mode.
- `getOrDefault(name, LightThemeFactory::new)`: a typo in the configuration silently becomes the light theme.
- `if (theme.equals("dark"))` in the client: exactly the branching the factory removes.
