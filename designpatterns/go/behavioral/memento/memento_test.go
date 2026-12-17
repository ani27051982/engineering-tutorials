// Unit tests for memento.go in the memento package.
//
// Author: Animesh Kumar Dubey

package memento_test

import (
	"errors"
	"testing"

	"tutorials/designpatterns/behavioral/memento"
)

func state(e *memento.Editor) (string, int) { return e.Text(), e.Cursor() }

func TestTypeInsertsAtCursor(t *testing.T) {
	e := memento.NewEditor()
	e.Type("held")
	e.MoveTo(2)
	e.Type("LLO WOR")
	if txt, c := state(e); txt != "heLLO WORld" || c != 9 {
		t.Fatalf("got %q %d", txt, c)
	}
}

func TestMoveToBounds(t *testing.T) {
	e := memento.NewEditor()
	e.Type("abc")
	if e.MoveTo(0) != nil || e.MoveTo(3) != nil {
		t.Fatal("valid moves failed")
	}
	for _, bad := range []int{-1, 4} {
		if err := e.MoveTo(bad); !errors.Is(err, memento.ErrInvalidPosition) {
			t.Fatalf("MoveTo(%d) err = %v", bad, err)
		}
	}
	if e.Cursor() != 3 {
		t.Fatalf("cursor %d", e.Cursor())
	}
}

func TestBackspaceDeletesBeforeCursorAndClamps(t *testing.T) {
	e := memento.NewEditor()
	e.Type("abcdef")
	e.MoveTo(4)
	e.Backspace(2)
	if txt, c := state(e); txt != "abef" || c != 2 {
		t.Fatalf("got %q %d", txt, c)
	}
	e.Backspace(10)
	if txt, c := state(e); txt != "ef" || c != 0 {
		t.Fatalf("got %q %d", txt, c)
	}
	if err := e.Backspace(-1); !errors.Is(err, memento.ErrNegativeCount) {
		t.Fatalf("err = %v", err)
	}
}

func TestPositionsCountCharactersNotBytes(t *testing.T) {
	e := memento.NewEditor()
	e.Type("café")
	if e.Cursor() != 4 {
		t.Fatalf("cursor %d", e.Cursor())
	}
	e.Backspace(1)
	if e.Text() != "caf" {
		t.Fatalf("text %q", e.Text())
	}
}

func TestSaveAndRestore(t *testing.T) {
	e := memento.NewEditor()
	e.Type("Hello")
	e.MoveTo(1)
	snap := e.Save()
	e.Type("XYZ")
	if err := e.Restore(snap); err != nil {
		t.Fatal(err)
	}
	if txt, c := state(e); txt != "Hello" || c != 1 {
		t.Fatalf("got %q %d", txt, c)
	}
}

func TestForeignOrZeroSnapshotIsRejected(t *testing.T) {
	a, b := memento.NewEditor(), memento.NewEditor()
	a.Type("mine")
	if err := b.Restore(a.Save()); !errors.Is(err, memento.ErrForeignSnapshot) {
		t.Fatalf("err = %v", err)
	}
	if err := b.Restore(memento.Snapshot{}); !errors.Is(err, memento.ErrForeignSnapshot) {
		t.Fatalf("err = %v", err)
	}
	if b.Text() != "" {
		t.Fatal("b changed")
	}
}

func TestHistoryIsLIFOAndDropsTheOldest(t *testing.T) {
	h, _ := memento.NewHistory[memento.Snapshot](2)
	e := memento.NewEditor()
	for _, w := range []string{"a", "b", "c"} {
		e.Type(w)
		h.Push(e.Save())
	}
	if h.Size() != 2 {
		t.Fatalf("size %d", h.Size())
	}
	for _, want := range []string{"abc", "ab"} {
		s, err := h.Pop()
		if err != nil {
			t.Fatal(err)
		}
		e.Restore(s)
		if e.Text() != want {
			t.Fatalf("restored %q, want %q", e.Text(), want)
		}
	}
	if !h.IsEmpty() {
		t.Fatal("not empty")
	}
}

func TestPopOnEmptyHistoryIsAnError(t *testing.T) {
	h, _ := memento.NewHistory[memento.Snapshot](1)
	if _, err := h.Pop(); !errors.Is(err, memento.ErrEmptyHistory) {
		t.Fatalf("err = %v", err)
	}
}

func TestHistoryRejectsSizeBelowOne(t *testing.T) {
	if _, err := memento.NewHistory[memento.Snapshot](0); !errors.Is(err, memento.ErrInvalidMaxSize) {
		t.Fatalf("err = %v", err)
	}
}

func TestHistoryIsGenericAndNeverInspectsItsItems(t *testing.T) {
	type token struct{ id int }
	h, _ := memento.NewHistory[token](3)
	h.Push(token{7})
	if got, _ := h.Pop(); got.id != 7 {
		t.Fatalf("got %v", got)
	}
}
