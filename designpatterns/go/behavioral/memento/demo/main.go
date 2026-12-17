// Command demo runs the Memento lesson and prints each step.
//
// The Editor hands out opaque Snapshots of its text and cursor; a generic,
// bounded History keeps them for undo without ever looking inside. The demo
// types, saves, edits, undoes twice, shows the size bound dropping the oldest
// snapshot, and the foreign-snapshot, empty-history and bad-cursor errors.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./behavioral/memento/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/behavioral/memento"
)

func main() {
	fmt.Println("== Memento ==")
	ed := memento.NewEditor()
	hist, _ := memento.NewHistory[memento.Snapshot](2) // keeps at most 2 snapshots
	show := func(label string) {
		fmt.Printf("%s -> %q (cursor %d, history %d)\n", label, ed.Text(), ed.Cursor(), hist.Size())
	}

	ed.Type("Hello")
	show("Type(Hello)")
	hist.Push(ed.Save())
	ed.Type(" world")
	show("Save; Type( world)")
	hist.Push(ed.Save())
	_ = ed.MoveTo(5)
	ed.Type(",")
	show("Save; MoveTo(5); Type(,)")
	_ = ed.Backspace(3)
	show("Backspace(3)")

	// Undo = pop the last snapshot and restore it.
	for i := 0; i < 2; i++ {
		s, _ := hist.Pop()
		_ = ed.Restore(s)
		show("Pop + Restore")
	}

	// Edge case: the history is bounded, so the oldest snapshot is dropped.
	for _, w := range []string{"a", "b", "c"} {
		ed.Type(w)
		hist.Push(ed.Save())
	}
	show("Type+Save a, b, c (max 2)")
	s, _ := hist.Pop()
	_ = ed.Restore(s)
	s, _ = hist.Pop()
	_ = ed.Restore(s)
	show("Pop + Restore x2 (snapshot after 'a' was dropped)")

	if _, err := hist.Pop(); err != nil {
		fmt.Printf("Pop() on empty history -> error: %v\n", err)
	}
	other := memento.NewEditor()
	if err := other.Restore(ed.Save()); err != nil {
		fmt.Printf("other.Restore(ed's snapshot) -> error: %v\n", err)
	}
	if err := ed.MoveTo(99); err != nil {
		fmt.Printf("MoveTo(99) -> error: %v\n", err)
	}
	if _, err := memento.NewHistory[memento.Snapshot](0); err != nil {
		fmt.Printf("NewHistory(0) -> error: %v\n", err)
	}
}
