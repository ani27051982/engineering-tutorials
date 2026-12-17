// Command demo runs the Abstract Factory lesson and prints each step.
//
// It picks a WidgetFactory per theme, builds the same LoginDialog with each
// (so every widget in a dialog always matches), toggles the checkbox, and
// shows the two error paths: an unknown theme and a blank widget label.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./creational/abstractfactory/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/creational/abstractfactory"
)

func main() {
	fmt.Println("== Abstract factory ==")
	fmt.Printf("Themes() -> %v\n", abstractfactory.Themes())

	// The dialog code is identical for both themes; only the factory differs.
	for _, theme := range abstractfactory.Themes() {
		f, _ := abstractfactory.FactoryFor(theme)
		d, err := abstractfactory.NewLoginDialog(f)
		if err != nil {
			fmt.Printf("NewLoginDialog(%s) -> error: %v\n", theme, err)
			continue
		}
		fmt.Printf("LoginDialog(%s).Render() -> %v\n", d.Theme(), d.Render())
		d.ToggleRemember()
		fmt.Printf("ToggleRemember() -> %v\n", d.Render())
	}

	// Edge case: FactoryFor trims and lower-cases the theme name.
	f, _ := abstractfactory.FactoryFor("  Dark ")
	b, _ := f.CreateButton("OK")
	c, _ := f.CreateCheckbox("Subscribe", true)
	fmt.Printf("FactoryFor(\"  Dark \") -> %s factory; button %s, checkbox %s\n", f.Theme(), b.Render(), c.Render())

	// Error paths.
	if _, err := abstractfactory.FactoryFor("neon"); err != nil {
		fmt.Printf("FactoryFor(neon) -> error: %v\n", err)
	}
	if _, err := f.CreateButton("   "); err != nil {
		fmt.Printf("CreateButton(blank) -> error: %v\n", err)
	}
}
