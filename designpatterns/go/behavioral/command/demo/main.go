// Command demo runs the Command lesson and prints each step.
//
// Every edit is a Command object with Execute and Undo, kept on a History,
// so the editor gets undo and redo for free. The demo edits, undoes, redoes,
// shows that a new edit clears the redo stack, that undo on an empty history
// is a no-op, and the negative-count error.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./behavioral/command/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/behavioral/command"
)

func main() {
	fmt.Println("== Command ==")
	e := command.NewEditor()
	step := func(label string, err error) {
		if err != nil {
			fmt.Printf("%s -> error: %v\n", label, err)
			return
		}
		fmt.Printf("%s -> %q\n", label, e.Text())
	}

	step("Append(\"Hello\")", e.Append("Hello"))
	step("Append(\", world\")", e.Append(", world"))
	step("Delete(5)", e.Delete(5))
	step("Undo()", e.Undo())
	step("Undo()", e.Undo())
	step("Redo()", e.Redo())
	// A new command after an undo makes the old redo branch impossible.
	step("Append(\"!\")", e.Append("!"))
	step("Redo() (stack cleared)", e.Redo())

	// The same History drives any Command, not just the editor's.
	var buf command.TextBuffer
	var h command.History
	_ = h.Execute(command.NewAppend(&buf, "abc"))
	del, _ := command.NewDelete(&buf, 10) // more than the text: deletes it all
	_ = h.Execute(del)
	fmt.Printf("History on a raw TextBuffer: Append(abc), Delete(10) -> %q; CanUndo %v\n", buf.String(), h.CanUndo())
	_ = h.Undo()
	fmt.Printf("Undo() -> %q; CanRedo %v\n", buf.String(), h.CanRedo())

	// Edge case: undo with nothing to undo is a no-op, not an error.
	fresh := command.NewEditor()
	fmt.Printf("fresh editor Undo() -> err %v, text %q\n", fresh.Undo(), fresh.Text())

	step("Delete(-1)", e.Delete(-1))
}
