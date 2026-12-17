//go:build integration

// Integration tests: memento command.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"errors"
	"testing"

	"tutorials/designpatterns/behavioral/command"
	"tutorials/designpatterns/behavioral/memento"
)

// snapshotCmd is a command whose Undo restores the memento taken before
// Execute, so no edit needs a hand-written inverse.
type snapshotCmd struct {
	editor *memento.Editor
	apply  func(*memento.Editor) error
	before memento.Snapshot
}

func (c *snapshotCmd) Execute() error {
	before := c.editor.Save()
	if err := c.apply(c.editor); err != nil {
		return err // nothing recorded: History.Execute drops failed commands
	}
	c.before = before
	return nil
}

func (c *snapshotCmd) Undo() error { return c.editor.Restore(c.before) }

func typeCmd(e *memento.Editor, s string) command.Command {
	return &snapshotCmd{editor: e, apply: func(ed *memento.Editor) error { ed.Type(s); return nil }}
}

func moveCmd(e *memento.Editor, pos int) command.Command {
	return &snapshotCmd{editor: e, apply: func(ed *memento.Editor) error { return ed.MoveTo(pos) }}
}

func backspaceCmd(e *memento.Editor, n int) command.Command {
	return &snapshotCmd{editor: e, apply: func(ed *memento.Editor) error { return ed.Backspace(n) }}
}

func expectEditor(t *testing.T, e *memento.Editor, text string, cursor int) {
	t.Helper()
	if e.Text() != text || e.Cursor() != cursor {
		t.Fatalf("editor = %q@%d, want %q@%d", e.Text(), e.Cursor(), text, cursor)
	}
}

func TestCommandHistoryUndoesAndRedoesThroughSnapshots(t *testing.T) {
	e := memento.NewEditor()
	var h command.History
	h.Execute(typeCmd(e, "world"))
	h.Execute(moveCmd(e, 0))
	h.Execute(typeCmd(e, "hello "))
	expectEditor(t, e, "hello world", 6)
	h.Undo()
	expectEditor(t, e, "world", 0)
	h.Undo()
	expectEditor(t, e, "world", 5)
	h.Redo()
	h.Redo()
	expectEditor(t, e, "hello world", 6)
}

func TestFailedCommandIsNotRecordedAndEditorIsUnchanged(t *testing.T) {
	e := memento.NewEditor()
	var h command.History
	h.Execute(typeCmd(e, "abc"))
	if err := h.Execute(moveCmd(e, 99)); !errors.Is(err, memento.ErrInvalidPosition) {
		t.Fatalf("err = %v", err)
	}
	expectEditor(t, e, "abc", 3)
	h.Undo()
	expectEditor(t, e, "", 0)
	if h.CanUndo() {
		t.Fatal("failed command was recorded")
	}
}

func TestBackspacePastTheStartIsUndoneExactly(t *testing.T) {
	e := memento.NewEditor()
	var h command.History
	h.Execute(typeCmd(e, "abc"))
	h.Execute(backspaceCmd(e, 10))
	expectEditor(t, e, "", 0)
	h.Undo()
	expectEditor(t, e, "abc", 3)
}
