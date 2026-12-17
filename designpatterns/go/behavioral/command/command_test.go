// Unit tests for command.go in the command package.
//
// Author: Animesh Kumar Dubey

package command_test

import (
	"errors"
	"testing"

	"tutorials/designpatterns/behavioral/command"
)

func expect(t *testing.T, e *command.Editor, want string) {
	t.Helper()
	if e.Text() != want {
		t.Fatalf("text = %q, want %q", e.Text(), want)
	}
}

func TestAppendUndoRedo(t *testing.T) {
	e := command.NewEditor()
	e.Append("Hello")
	e.Append(" World")
	expect(t, e, "Hello World")
	e.Undo()
	expect(t, e, "Hello")
	e.Redo()
	expect(t, e, "Hello World")
}

func TestUndoRedoOnEmptyHistoryIsNoOp(t *testing.T) {
	e := command.NewEditor()
	if err := e.Undo(); err != nil {
		t.Fatal(err)
	}
	if err := e.Redo(); err != nil {
		t.Fatal(err)
	}
	expect(t, e, "")
}

func TestNewCommandClearsRedo(t *testing.T) {
	e := command.NewEditor()
	e.Append("x")
	e.Undo()
	e.Append("y")
	e.Redo() // nothing to redo: "x" is gone for good
	expect(t, e, "y")
}

func TestDeleteRemembersWhatItRemoved(t *testing.T) {
	e := command.NewEditor()
	e.Append("abc")
	e.Delete(2)
	expect(t, e, "a")
	e.Delete(10) // more than the length deletes everything
	expect(t, e, "")
	e.Undo()
	expect(t, e, "a")
	e.Undo()
	expect(t, e, "abc")
}

func TestDeleteIsRuneSafe(t *testing.T) {
	e := command.NewEditor()
	e.Append("héé")
	e.Delete(1)
	expect(t, e, "hé")
	e.Undo()
	expect(t, e, "héé")
}

func TestNegativeDeleteRejected(t *testing.T) {
	e := command.NewEditor()
	if err := e.Delete(-1); !errors.Is(err, command.ErrNegativeCount) {
		t.Fatalf("err = %v", err)
	}
}

// failing is a command whose Execute fails, to test the History contract.
type failing struct{}

func (failing) Execute() error { return errors.New("boom") }
func (failing) Undo() error    { return nil }

func TestFailedCommandIsNotRecorded(t *testing.T) {
	var h command.History
	if err := h.Execute(failing{}); err == nil {
		t.Fatal("expected error")
	}
	if h.CanUndo() {
		t.Fatal("failed command was recorded")
	}
	var buf command.TextBuffer
	h.Execute(command.NewAppend(&buf, "a"))
	if !h.CanUndo() || h.CanRedo() {
		t.Fatal("unexpected stack state")
	}
	h.Undo()
	if h.CanUndo() || !h.CanRedo() {
		t.Fatal("unexpected stack state after undo")
	}
}
