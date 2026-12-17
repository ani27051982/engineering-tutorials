// Package abstractfactory shows the Abstract Factory pattern with a themed
// UI widget kit. A WidgetFactory creates a whole family of matching products,
// a Button and a Checkbox: LightThemeFactory makes only light widgets and
// DarkThemeFactory only dark ones. A client (LoginDialog) receives one
// factory and builds every widget through it, so it can never put a light
// button next to a dark checkbox.
//
// Renderings are plain text and match fixtures/regression/abstractfactory.json:
// "[Light Button: OK]", "[Dark Checkbox: x Remember me]" ("x" ticked, "_" not).
//
// Author: Animesh Kumar Dubey
package abstractfactory

import (
	"errors"
	"fmt"
	"sort"
	"strings"
)

// ErrUnknownTheme is returned by FactoryFor for an unknown or blank theme.
var ErrUnknownTheme = errors.New("abstractfactory: unknown theme")

// ErrBlankLabel is returned when a widget label is empty or only whitespace.
var ErrBlankLabel = errors.New("abstractfactory: blank widget label")

// Button is abstract product A.
type Button interface {
	// Theme returns "light" or "dark".
	Theme() string
	// Label returns the label exactly as given.
	Label() string
	// Render returns e.g. "[Light Button: OK]".
	Render() string
}

// Checkbox is abstract product B.
type Checkbox interface {
	// Theme returns "light" or "dark".
	Theme() string
	// Label returns the label exactly as given.
	Label() string
	// IsChecked reports whether the box is ticked.
	IsChecked() bool
	// Toggle flips the ticked state.
	Toggle()
	// Render returns e.g. "[Dark Checkbox: x Remember me]".
	Render() string
}

// WidgetFactory is the abstract factory: one creation method per product.
// Every product a factory returns belongs to the same theme.
type WidgetFactory interface {
	// Theme returns the theme of every product this factory makes.
	Theme() string
	// CreateButton returns a button of this factory's theme, or ErrBlankLabel.
	CreateButton(label string) (Button, error)
	// CreateCheckbox returns a checkbox of this factory's theme, or ErrBlankLabel.
	CreateCheckbox(label string, checked bool) (Checkbox, error)
}

// checkLabel keeps a label verbatim (what the caller passed is what the user
// sees) and refuses only one that would render as nothing.
func checkLabel(label string) error {
	if strings.TrimSpace(label) == "" {
		return fmt.Errorf("%w: %q", ErrBlankLabel, label)
	}
	return nil
}

// button holds what every concrete button shares; the concrete types below
// only fix the theme, which is what makes them members of one family.
type button struct {
	theme, title, label string
}

func (b button) Theme() string  { return b.theme }
func (b button) Label() string  { return b.label }
func (b button) Render() string { return fmt.Sprintf("[%s Button: %s]", b.title, b.label) }

// checkbox is the shared part of every concrete checkbox.
type checkbox struct {
	theme, title, label string
	checked             bool
}

func (c *checkbox) Theme() string   { return c.theme }
func (c *checkbox) Label() string   { return c.label }
func (c *checkbox) IsChecked() bool { return c.checked }
func (c *checkbox) Toggle()         { c.checked = !c.checked }
func (c *checkbox) Render() string {
	mark := "_"
	if c.checked {
		mark = "x"
	}
	return fmt.Sprintf("[%s Checkbox: %s %s]", c.title, mark, c.label)
}

// LightButton is the light family's Button.
type LightButton struct{ button }

// DarkButton is the dark family's Button.
type DarkButton struct{ button }

// LightCheckbox is the light family's Checkbox.
type LightCheckbox struct{ checkbox }

// DarkCheckbox is the dark family's Checkbox.
type DarkCheckbox struct{ checkbox }

// LightThemeFactory makes only light widgets.
type LightThemeFactory struct{}

// Theme returns "light".
func (LightThemeFactory) Theme() string { return "light" }

// CreateButton returns a *LightButton.
func (LightThemeFactory) CreateButton(label string) (Button, error) {
	if err := checkLabel(label); err != nil {
		return nil, err
	}
	return &LightButton{button{"light", "Light", label}}, nil
}

// CreateCheckbox returns a *LightCheckbox.
func (LightThemeFactory) CreateCheckbox(label string, checked bool) (Checkbox, error) {
	if err := checkLabel(label); err != nil {
		return nil, err
	}
	return &LightCheckbox{checkbox{"light", "Light", label, checked}}, nil
}

// DarkThemeFactory makes only dark widgets.
type DarkThemeFactory struct{}

// Theme returns "dark".
func (DarkThemeFactory) Theme() string { return "dark" }

// CreateButton returns a *DarkButton.
func (DarkThemeFactory) CreateButton(label string) (Button, error) {
	if err := checkLabel(label); err != nil {
		return nil, err
	}
	return &DarkButton{button{"dark", "Dark", label}}, nil
}

// CreateCheckbox returns a *DarkCheckbox.
func (DarkThemeFactory) CreateCheckbox(label string, checked bool) (Checkbox, error) {
	if err := checkLabel(label); err != nil {
		return nil, err
	}
	return &DarkCheckbox{checkbox{"dark", "Dark", label, checked}}, nil
}

// factories is the only place that maps a configuration name to a family.
var factories = map[string]WidgetFactory{
	"light": LightThemeFactory{},
	"dark":  DarkThemeFactory{},
}

// Themes returns the known theme names, sorted: ["dark", "light"].
func Themes() []string {
	names := make([]string, 0, len(factories))
	for name := range factories {
		names = append(names, name)
	}
	sort.Strings(names) // map order is random; callers get a stable list
	return names
}

// FactoryFor returns the factory for a theme name. The name is trimmed and
// compared case-insensitively ("  Dark " works). An unknown or blank name is
// ErrUnknownTheme: falling back to a default would hide configuration typos.
func FactoryFor(theme string) (WidgetFactory, error) {
	f, ok := factories[strings.ToLower(strings.TrimSpace(theme))]
	if !ok {
		return nil, fmt.Errorf("%w: %q (known: %s)", ErrUnknownTheme, theme, strings.Join(Themes(), ", "))
	}
	return f, nil
}

// LoginDialog is the client. It only knows WidgetFactory, Button and
// Checkbox, never a concrete type, so all of its widgets share one theme.
type LoginDialog struct {
	factory  WidgetFactory
	remember Checkbox
	login    Button
	cancel   Button
}

// NewLoginDialog builds the dialog's widgets through factory. It fails only
// if the factory rejects one of the dialog's fixed labels.
func NewLoginDialog(factory WidgetFactory) (*LoginDialog, error) {
	remember, err := factory.CreateCheckbox("Remember me", false)
	if err != nil {
		return nil, err
	}
	login, err := factory.CreateButton("Log in")
	if err != nil {
		return nil, err
	}
	cancel, err := factory.CreateButton("Cancel")
	if err != nil {
		return nil, err
	}
	return &LoginDialog{factory: factory, remember: remember, login: login, cancel: cancel}, nil
}

// Theme returns the theme of the factory the dialog was built with.
func (d *LoginDialog) Theme() string { return d.factory.Theme() }

// ToggleRemember flips the "Remember me" checkbox.
func (d *LoginDialog) ToggleRemember() { d.remember.Toggle() }

// Render returns the checkbox, the "Log in" button and the "Cancel" button,
// in that order.
func (d *LoginDialog) Render() []string {
	return []string{d.remember.Render(), d.login.Render(), d.cancel.Render()}
}
