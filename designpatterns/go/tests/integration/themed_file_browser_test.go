//go:build integration

// Integration tests: themed file browser.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"errors"
	"fmt"
	"reflect"
	"strings"
	"testing"

	"tutorials/designpatterns/behavioral/observer"
	"tutorials/designpatterns/creational/abstractfactory"
	"tutorials/designpatterns/structural/composite"
)

// fileBrowser shows the text files of a composite tree as checkboxes plus an
// "Open" button, all made by one abstract factory. A "theme.changed" event on
// the observer bus swaps the factory, so no widget of the old theme survives.
type fileBrowser struct {
	root     composite.Node
	factory  abstractfactory.WidgetFactory
	selected map[string]bool
	lastErr  error // an EventBus subscriber cannot return an error, so keep it
}

func (b *fileBrowser) onThemeChanged(_, theme string) {
	f, err := abstractfactory.FactoryFor(theme)
	if err != nil {
		b.lastErr = err // keep the old factory: a half-switched UI is worse
		return
	}
	b.factory, b.lastErr = f, nil
}

func (b *fileBrowser) render(t *testing.T) []string {
	t.Helper()
	open, err := b.factory.CreateButton(fmt.Sprintf("Open (%d files, %d B)", b.root.FileCount(), b.root.Size()))
	if err != nil {
		t.Fatal(err)
	}
	lines := []string{open.Render()}
	for _, path := range b.root.FindByExtension("txt") {
		c, err := b.factory.CreateCheckbox(path, b.selected[path])
		if err != nil {
			t.Fatal(err)
		}
		lines = append(lines, c.Render())
	}
	return lines
}

func buildHome(t *testing.T) composite.Node {
	t.Helper()
	home, _ := composite.NewDirectory("home")
	notes, _ := composite.NewDirectory("notes")
	todo, _ := composite.NewFile("todo.txt", 12)
	ideas, _ := composite.NewFile("ideas.md", 30)
	plan, _ := composite.NewFile("plan.txt", 8)
	for _, step := range []struct{ parent, child composite.Node }{{notes, todo}, {notes, ideas}, {home, notes}, {home, plan}} {
		if err := step.parent.Add(step.child); err != nil {
			t.Fatal(err)
		}
	}
	return home
}

// TestThemedFileBrowserFollowsThemeEvents combines Composite (the tree),
// Abstract Factory (the widgets) and Observer (the theme event).
func TestThemedFileBrowserFollowsThemeEvents(t *testing.T) {
	light, _ := abstractfactory.FactoryFor("light")
	browser := &fileBrowser{root: buildHome(t), factory: light, selected: map[string]bool{"home/plan.txt": true}}
	bus := observer.NewEventBus()
	bus.Subscribe(observer.NewSubscriber("browser", browser.onThemeChanged), "theme.changed")

	want := []string{"[Light Button: Open (3 files, 50 B)]", "[Light Checkbox: _ home/notes/todo.txt]",
		"[Light Checkbox: x home/plan.txt]"}
	if got := browser.render(t); !reflect.DeepEqual(got, want) {
		t.Fatalf("light render %q", got)
	}

	if n := bus.Publish("theme.changed", "Dark"); n != 1 {
		t.Fatalf("delivered to %d", n)
	}
	lines := browser.render(t)
	for _, l := range lines {
		if !strings.HasPrefix(l, "[Dark ") {
			t.Fatalf("mixed themes after switch: %q", lines)
		}
	}
	if lines[2] != "[Dark Checkbox: x home/plan.txt]" {
		t.Fatalf("selection lost: %q", lines[2])
	}
}

func TestThemedFileBrowserKeepsThemeOnUnknownEvent(t *testing.T) {
	dark, _ := abstractfactory.FactoryFor("dark")
	browser := &fileBrowser{root: buildHome(t), factory: dark, selected: map[string]bool{}}
	bus := observer.NewEventBus()
	bus.Subscribe(observer.NewSubscriber("browser", browser.onThemeChanged), "theme.changed")
	bus.Publish("theme.changed", "neon")
	if !errors.Is(browser.lastErr, abstractfactory.ErrUnknownTheme) {
		t.Fatalf("lastErr = %v", browser.lastErr)
	}
	if got := browser.render(t)[0]; !strings.HasPrefix(got, "[Dark Button") {
		t.Fatalf("theme changed anyway: %q", got)
	}
}
