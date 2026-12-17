# Abstract Factory (Node.js)

**What it is.** One interface that creates a whole *family* of related
objects without naming their concrete classes. A `WidgetFactory` makes a
`Button` and a `Checkbox` that belong together: `LightThemeFactory` only makes
light widgets, `DarkThemeFactory` only dark ones.

## How it works

- Each *product* has an abstract class (`Button`, `Checkbox`) and one concrete
  class per family (`LightButton`, `DarkButton`, `LightCheckbox`, `DarkCheckbox`).
- The *abstract factory* (`WidgetFactory`) has one creation method per product:
  `createButton(label)` and `createCheckbox(label, checked)`.
- Each *concrete factory* implements those methods for one family.
- The *client* (`LoginDialog`) receives one factory and builds every widget
  through it. It never calls a constructor itself, so it cannot put a light
  button next to a dark checkbox: the family stays consistent by construction.
- `factoryFor(theme)` is the one place where a name from configuration becomes
  a concrete factory (trimmed, case-insensitive).

Rendering is plain text so tests can compare it: `[Light Button: OK]`,
`[Dark Checkbox: x Remember me]` (`x` ticked, `_` not). It matches
`../../../fixtures/regression/abstractfactory.json`.

## When to use it

- Several products must be used together and must match (UI themes, database
  drivers with connection/command/reader, cloud SDKs with storage/queue clients).
- You want to switch a whole family at once, usually from configuration.

## Trade-offs

- **Pro:** consistency is guaranteed; the client depends only on abstract types.
- **Pro:** a new family (a high-contrast theme) is one new factory plus its
  products; the client does not change.
- **Con:** a new *product* (a slider) changes the abstract factory and so every
  concrete factory.
- **Con:** more types than a single [Factory Method](../factorymethod/README.md),
  which is enough when there is only one product.

## API

| Member | Description |
|---|---|
| `Button` | `theme`, `label`, `render()` |
| `Checkbox` | `theme`, `label`, `isChecked()`, `toggle()`, `render()` |
| `WidgetFactory` | `theme`, `createButton(label)`, `createCheckbox(label, checked = false)` |
| `LightThemeFactory`, `DarkThemeFactory` | the concrete factories |
| `factoryFor(theme)` | lookup; unknown or blank → `UnknownThemeError` |
| `themes()` | `['dark', 'light']` |
| `LoginDialog(factory)` | `theme`, `render()` (checkbox, "Log in", "Cancel"), `toggleRemember()` |

A blank label throws `InvalidLabelError`; any other label is kept verbatim.

## Usage

```js
import { LoginDialog, factoryFor } from './widget-factory.js';

const dialog = new LoginDialog(factoryFor('dark'));
dialog.render();
// ['[Dark Checkbox: _ Remember me]', '[Dark Button: Log in]', '[Dark Button: Cancel]']
factoryFor('  Light ').createButton('OK').render(); // '[Light Button: OK]'
```

## Common mistakes

- Creating one widget directly (`new LightButton('Cancel')`) inside the
  client: it looks fine in light mode and silently mixes themes in dark mode.
- Falling back to a default factory for an unknown name: a configuration typo
  then goes unnoticed. Fail fast instead.
- Putting `if (theme === 'dark')` checks in the client: that is exactly the
  branching the factory is meant to remove.

## How to run

`widget-factory.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node creational/abstractfactory/widget-factory.js
```
