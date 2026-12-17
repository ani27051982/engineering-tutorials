//go:build regression

// Regression tests: abstractfactory.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"errors"
	"reflect"
	"strings"
	"testing"

	"tutorials/designpatterns/creational/abstractfactory"
)

func TestFixtureAbstractFactory(t *testing.T) {
	var fx struct {
		Themes []string         `json:"themes"`
		Cases  []gof1ScriptCase `json:"cases"`
	}
	loadFixture(t, "abstractfactory", &fx)
	if !reflect.DeepEqual(abstractfactory.Themes(), fx.Themes) {
		t.Fatalf("Themes() = %v, fixture %v", abstractfactory.Themes(), fx.Themes)
	}
	for _, c := range fx.Cases {
		for i, op := range c.Ops {
			checkResult(t, c, i, applyWidgetOp(op))
		}
	}
}

// applyWidgetOp runs one independent op; any error becomes "error".
func applyWidgetOp(op []any) any {
	f, err := abstractfactory.FactoryFor(gof1Str(op, 1))
	if err != nil {
		return errorMarker
	}
	switch gof1Str(op, 0) {
	case "factory":
		return f.Theme()
	case "button":
		b, err := f.CreateButton(gof1Str(op, 2))
		if err != nil {
			return errorMarker
		}
		return b.Render()
	case "checkbox":
		c, err := f.CreateCheckbox(gof1Str(op, 2), op[3].(bool))
		if err != nil {
			return errorMarker
		}
		return c.Render()
	case "dialog":
		d, err := abstractfactory.NewLoginDialog(f)
		if err != nil {
			return errorMarker
		}
		return d.Render()
	}
	panic("unknown op " + gof1Str(op, 0))
}

// Bug: FactoryFor fell back to the light factory for an unknown name, so a
// typo in the configuration ("drak") silently gave the wrong theme.
func TestRegressionAbstractFactoryUnknownThemeDoesNotFallBackToADefault(t *testing.T) {
	f, err := abstractfactory.FactoryFor("drak")
	if f != nil || !errors.Is(err, abstractfactory.ErrUnknownTheme) {
		t.Fatalf("FactoryFor(drak) = %v, %v", f, err)
	}
}

// Bug: the dialog built its Cancel button with a concrete light constructor,
// so in dark mode one light widget appeared among dark ones.
func TestRegressionAbstractFactoryDialogNeverMixesThemes(t *testing.T) {
	for _, theme := range abstractfactory.Themes() {
		f, _ := abstractfactory.FactoryFor(theme)
		d, _ := abstractfactory.NewLoginDialog(f)
		prefix := "[" + strings.ToUpper(theme[:1]) + theme[1:] + " "
		for _, line := range d.Render() {
			if !strings.HasPrefix(line, prefix) {
				t.Errorf("%s dialog rendered %q", theme, line)
			}
		}
	}
}
