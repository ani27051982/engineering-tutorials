// Edge cases of the OT client: operations that do not fit the text, gaps in
// the server's stream, empty undo and redo stacks, a bounded undo history,
// and rebasing with nothing or with a buffered edit pending.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"errors"
	"testing"
)

func TestClientRejectsOpsThatDoNotFit(t *testing.T) {
	c := NewClient("a", 0, "abc")
	if _, err := c.Local(InsertAt(10, 0, "x")); err == nil {
		t.Error("Local accepted an op for a 10-character text on a 3-character one")
	}
	if _, err := c.Receive(2, "b", 1, InsertAt(3, 0, "x")); !errors.Is(err, ErrRevisionGap) {
		t.Errorf("Receive with a gap = %v, want ErrRevisionGap", err)
	}
	if _, err := c.Receive(1, "b", 1, InsertAt(10, 0, "x")); err == nil {
		t.Error("Receive accepted a remote op that does not fit the text")
	}
	if c.Pending() != nil {
		t.Error("an idle client has something pending")
	}
	if out, err := c.Undo(); out != nil || err != nil {
		t.Errorf("Undo with nothing to undo = %v, %v", out, err)
	}
	if out, err := c.Redo(); out != nil || err != nil {
		t.Errorf("Redo with nothing to redo = %v, %v", out, err)
	}
	// Waiting and buffered: a remote op that does not fit fails the transform.
	if _, err := c.Local(InsertAt(3, 3, "d")); err != nil {
		t.Fatal(err)
	}
	if _, err := c.Receive(1, "b", 1, InsertAt(10, 0, "x")); err == nil {
		t.Error("Receive accepted a remote op that cannot be transformed past the outstanding one")
	}
	if _, err := c.Local(InsertAt(4, 4, "e")); err != nil {
		t.Fatal(err)
	}
	if _, err := c.Local(InsertAt(5, 5, "f")); err != nil {
		t.Fatal(err)
	}
	if string(c.Text) != "abcdef" {
		t.Fatalf("text %q", string(c.Text))
	}
}

func TestClientUndoHistoryIsBounded(t *testing.T) {
	c := NewClient("a", 0, "")
	c.UndoLimit = 2
	for i, s := range []string{"x", "y", "z"} {
		if _, err := c.Local(InsertAt(i, i, s)); err != nil {
			t.Fatal(err)
		}
	}
	n := 0
	for c.CanUndo() {
		if _, err := c.Undo(); err != nil {
			t.Fatal(err)
		}
		n++
	}
	if n != 2 || string(c.Text) != "x" {
		t.Errorf("undid %d edits to %q, want 2 to \"x\"", n, string(c.Text))
	}
	if _, err := c.Redo(); err != nil || string(c.Text) != "xy" {
		t.Errorf("redo = %q, %v", string(c.Text), err)
	}
}

func TestClientRebaseCases(t *testing.T) {
	// Nothing pending: the client simply takes the server's text.
	c := NewClient("a", 3, "old")
	if out, err := c.Rebase(9, "new text"); out != nil || err != nil || string(c.Text) != "new text" || c.Rev != 9 {
		t.Errorf("Rebase with nothing pending = %v, %v, %q rev %d", out, err, string(c.Text), c.Rev)
	}
	// Outstanding and buffered edits are composed and kept.
	c = NewClient("a", 3, "abc")
	if _, err := c.Local(InsertAt(3, 3, "1")); err != nil {
		t.Fatal(err)
	}
	if _, err := c.Local(InsertAt(4, 4, "2")); err != nil {
		t.Fatal(err)
	}
	out, err := c.Rebase(9, "Xabc")
	if err != nil || out == nil || string(c.Text) != "Xabc12" || out.BaseRev != 9 || out.Seq != 1 {
		t.Errorf("Rebase with buffered work = %+v, %v, %q", out, err, string(c.Text))
	}
	if p := c.Pending(); p == nil || p.Seq != 1 {
		t.Errorf("Pending after Rebase = %+v", p)
	}
}
