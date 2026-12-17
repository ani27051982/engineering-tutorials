// Unit tests for abstractfactory.go in the abstractfactory package.
//
// Author: Animesh Kumar Dubey

package abstractfactory_test

import (
	"errors"
	"reflect"
	"strings"
	"testing"

	"tutorials/designpatterns/creational/abstractfactory"
)

func mustFactory(t *testing.T, theme string) abstractfactory.WidgetFactory {
	t.Helper()
	f, err := abstractfactory.FactoryFor(theme)
	if err != nil {
		t.Fatalf("FactoryFor(%q): %v", theme, err)
	}
	return f
}

func TestEachFactoryMakesOneFamily(t *testing.T) {
	for _, theme := range []string{"light", "dark"} {
		f := mustFactory(t, theme)
		b, err := f.CreateButton("OK")
		if err != nil {
			t.Fatal(err)
		}
		c, err := f.CreateCheckbox("Remember me", true)
		if err != nil {
			t.Fatal(err)
		}
		if f.Theme() != theme || b.Theme() != theme || c.Theme() != theme {
			t.Fatalf("%s factory made %s button and %s checkbox", f.Theme(), b.Theme(), c.Theme())
		}
	}
}

func TestConcreteProductTypes(t *testing.T) {
	b, _ := abstractfactory.LightThemeFactory{}.CreateButton("OK")
	if _, ok := b.(*abstractfactory.LightButton); !ok {
		t.Fatalf("light button is %T", b)
	}
	c, _ := abstractfactory.DarkThemeFactory{}.CreateCheckbox("x", false)
	if _, ok := c.(*abstractfactory.DarkCheckbox); !ok {
		t.Fatalf("dark checkbox is %T", c)
	}
}

func TestRendering(t *testing.T) {
	light, dark := mustFactory(t, "light"), mustFactory(t, "dark")
	b, _ := light.CreateButton("OK")
	if got := b.Render(); got != "[Light Button: OK]" {
		t.Fatalf("button = %q", got)
	}
	c, _ := dark.CreateCheckbox("Remember me", true)
	if got := c.Render(); got != "[Dark Checkbox: x Remember me]" {
		t.Fatalf("checkbox = %q", got)
	}
	c.Toggle()
	if c.IsChecked() || c.Render() != "[Dark Checkbox: _ Remember me]" {
		t.Fatalf("after toggle: %v %q", c.IsChecked(), c.Render())
	}
}

func TestLabelsAreVerbatimButNotBlank(t *testing.T) {
	f := mustFactory(t, "dark")
	b, err := f.CreateButton(" Go ")
	if err != nil || b.Label() != " Go " || b.Render() != "[Dark Button:  Go ]" {
		t.Fatalf("%v %q %q", err, b.Label(), b.Render())
	}
	for _, label := range []string{"", "   ", "\t"} {
		if _, err := f.CreateButton(label); !errors.Is(err, abstractfactory.ErrBlankLabel) {
			t.Errorf("button %q: err = %v", label, err)
		}
		if _, err := f.CreateCheckbox(label, true); !errors.Is(err, abstractfactory.ErrBlankLabel) {
			t.Errorf("checkbox %q: err = %v", label, err)
		}
	}
}

func TestFactoryForTrimsAndIgnoresCase(t *testing.T) {
	for _, name := range []string{"Dark", "  dark ", "DARK"} {
		if f := mustFactory(t, name); f.Theme() != "dark" {
			t.Fatalf("%q -> %s", name, f.Theme())
		}
	}
}

func TestFactoryForUnknownOrBlank(t *testing.T) {
	for _, name := range []string{"blue", "", "   ", "lightdark"} {
		f, err := abstractfactory.FactoryFor(name)
		if f != nil || !errors.Is(err, abstractfactory.ErrUnknownTheme) {
			t.Errorf("%q: %v %v", name, f, err)
		}
	}
	_, err := abstractfactory.FactoryFor("neon")
	if !strings.Contains(err.Error(), "dark, light") {
		t.Fatalf("error should list the known themes: %v", err)
	}
}

func TestThemesSorted(t *testing.T) {
	if got := abstractfactory.Themes(); !reflect.DeepEqual(got, []string{"dark", "light"}) {
		t.Fatalf("Themes() = %v", got)
	}
}

func TestLoginDialog(t *testing.T) {
	d, err := abstractfactory.NewLoginDialog(mustFactory(t, "light"))
	if err != nil {
		t.Fatal(err)
	}
	want := []string{"[Light Checkbox: _ Remember me]", "[Light Button: Log in]", "[Light Button: Cancel]"}
	if got := d.Render(); !reflect.DeepEqual(got, want) || d.Theme() != "light" {
		t.Fatalf("render = %v", got)
	}
	d.ToggleRemember()
	if got := d.Render()[0]; got != "[Light Checkbox: x Remember me]" {
		t.Fatalf("after toggle = %q", got)
	}
}

// rejectingFactory refuses every label, to show that the dialog passes a
// factory's error on instead of hiding it.
type rejectingFactory struct {
	abstractfactory.LightThemeFactory
}

func (rejectingFactory) CreateButton(string) (abstractfactory.Button, error) {
	return nil, abstractfactory.ErrBlankLabel
}

func TestLoginDialogPassesFactoryErrorsOn(t *testing.T) {
	if _, err := abstractfactory.NewLoginDialog(rejectingFactory{}); !errors.Is(err, abstractfactory.ErrBlankLabel) {
		t.Fatalf("err = %v", err)
	}
}
