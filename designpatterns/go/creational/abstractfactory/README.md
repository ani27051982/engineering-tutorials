# Abstract Factory (Go)

**What it is.** One interface that creates a whole *family* of related
objects without naming their concrete types. A `WidgetFactory` makes a
`Button` and a `Checkbox` that belong together: `LightThemeFactory` only makes
light widgets, `DarkThemeFactory` only dark ones.

## How it works

* Each *product* is an interface (`Button`, `Checkbox`) with one concrete type
  per family (`LightButton`, `DarkButton`, `LightCheckbox`, `DarkCheckbox`).
  The concrete types embed a shared unexported struct and differ only in the
  theme they fix.
* The *abstract factory* (`WidgetFactory`) has one creation method per
  product: `CreateButton(label)` and `CreateCheckbox(label, checked)`.
* Each *concrete factory* implements those methods for one family.
* The *client* (`LoginDialog`) receives one factory and builds every widget
  through it. It never names a concrete type, so it cannot put a light button
  next to a dark checkbox: the family stays consistent by construction.
* `FactoryFor(theme)` is the one place where a name from configuration becomes
  a concrete factory (trimmed, case-insensitive).

Rendering is plain text so tests can compare it: `[Light Button: OK]`,
`[Dark Checkbox: x Remember me]` (`x` ticked, `_` not). It matches
`fixtures/regression/abstractfactory.json`.

## When to use it

* Several products must be used together and must match (UI themes, a
  database driver's connection/statement/rows, a cloud provider's clients).
* You want to switch a whole family at once, usually from configuration.

## Trade-offs

* Pro: consistency is guaranteed; the client depends only on interfaces.
* Pro: a new family (high contrast) is one new factory and its products; the
  client does not change.
* Con: a new *product* (a slider) changes the `WidgetFactory` interface and so
  every concrete factory.
* Con: more types than a single [factory method](../factorymethod/README.md),
  which is enough when there is only one product.

## API

```go
type Button interface { Theme() string; Label() string; Render() string }
type Checkbox interface { Theme() string; Label() string; IsChecked() bool; Toggle(); Render() string }
type WidgetFactory interface {
    Theme() string
    CreateButton(label string) (Button, error)                  // ErrBlankLabel
    CreateCheckbox(label string, checked bool) (Checkbox, error) // ErrBlankLabel
}
type LightThemeFactory struct{}; type DarkThemeFactory struct{}
func FactoryFor(theme string) (WidgetFactory, error) // ErrUnknownTheme
func Themes() []string                               // ["dark", "light"]
func NewLoginDialog(f WidgetFactory) (*LoginDialog, error)
func (d *LoginDialog) Render() []string // checkbox, "Log in", "Cancel"
func (d *LoginDialog) ToggleRemember()
func (d *LoginDialog) Theme() string
```

Labels are kept verbatim (`" Go "` renders as `[Dark Button:  Go ]`); only an
empty or whitespace-only label is refused.

## Usage

```go
f, err := abstractfactory.FactoryFor("  Dark ")
if err != nil {
    return err
}
d, _ := abstractfactory.NewLoginDialog(f)
d.Render() // [Dark Checkbox: _ Remember me] [Dark Button: Log in] [Dark Button: Cancel]
```

## Common mistakes

* Building one widget directly (`&LightButton{...}`) inside the client: it
  looks fine in light mode and silently mixes themes in dark mode.
* Falling back to a default factory for an unknown name: a configuration typo
  then goes unnoticed. Return `ErrUnknownTheme` instead.
* `switch theme` statements in the client: that is the branching the factory
  exists to remove.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./creational/abstractfactory/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
