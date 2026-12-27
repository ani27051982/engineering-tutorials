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

func TestUndoOfADeleteRestoresTheExactBytes(t *testing.T) {
	// Converting to []rune and back turns an invalid byte into U+FFFD (3 bytes).
	e := command.NewEditor()
	e.Append("a\xffb")
	e.Append("c")
	e.Delete(1)
	e.Undo()
	if e.Text() != "a\xffbc" {
		t.Fatalf("text = %q", e.Text())
	}
	e.Delete(3)
	if e.Text() != "a" {
		t.Fatalf("Delete(3) left %q", e.Text())
	}
	e.Undo()
	e.Undo()
	if e.Text() != "a\xffb" {
		t.Fatalf("after undo of the append: %q", e.Text())
	}
}

// flaky fails whenever err is set.
type flaky struct{ err error }

func (f *flaky) Execute() error { return f.err }
func (f *flaky) Undo() error    { return f.err }

func TestFailedUndoOrRedoKeepsTheCommandInTheHistory(t *testing.T) {
	var h command.History
	c, broken := &flaky{}, errors.New("disk full")
	h.Execute(c)

	c.err = broken
	if err := h.Undo(); !errors.Is(err, broken) || !h.CanUndo() || h.CanRedo() {
		t.Fatalf("failed undo: err %v, CanUndo %v, CanRedo %v", err, h.CanUndo(), h.CanRedo())
	}
	c.err = nil
	if err := h.Undo(); err != nil || h.CanUndo() {
		t.Fatalf("repeated undo: err %v, CanUndo %v", err, h.CanUndo())
	}

	c.err = broken
	if err := h.Redo(); !errors.Is(err, broken) || h.CanUndo() || !h.CanRedo() {
		t.Fatalf("failed redo: err %v, CanUndo %v, CanRedo %v", err, h.CanUndo(), h.CanRedo())
	}
	c.err = nil
	if err := h.Redo(); err != nil || !h.CanUndo() {
		t.Fatalf("repeated redo: err %v, CanUndo %v", err, h.CanUndo())
	}
}
