// Package memento shows the Memento pattern: save and restore an editor's
// state without exposing it.
//
//   - Editor is the originator: it creates snapshots of itself and is the only
//     code that reads them back.
//   - Snapshot is the memento. Its fields are unexported, so code outside this
//     package (including any caretaker you write) cannot read or change them.
//   - History[S] is the caretaker: a bounded undo stack. It is generic over the
//     snapshot type, so even inside this package it cannot depend on what a
//     snapshot holds; it only pushes and pops.
//
// Positions count characters (runes), not bytes.
//
// Behaviour matches fixtures/regression/memento.json. Not safe for
// concurrent use.
//
// Author: Animesh Kumar Dubey
package memento

import (
	"errors"
	"fmt"
)

var (
	// ErrInvalidPosition is returned by MoveTo outside 0..len(text).
	ErrInvalidPosition = errors.New("memento: cursor position out of range")
	// ErrNegativeCount is returned by Backspace for a negative count.
	ErrNegativeCount = errors.New("memento: count must not be negative")
	// ErrForeignSnapshot is returned by Restore for a snapshot from another editor.
	ErrForeignSnapshot = errors.New("memento: snapshot belongs to a different editor")
	// ErrEmptyHistory is returned by Pop when nothing was saved.
	ErrEmptyHistory = errors.New("memento: nothing to restore, the history is empty")
	// ErrInvalidMaxSize is returned by NewHistory for a size below 1.
	ErrInvalidMaxSize = errors.New("memento: history size must be at least 1")
)

// Snapshot is an opaque record of an editor's text and cursor. A Go string is
// immutable, so a snapshot can never see later edits.
type Snapshot struct {
	owner  *Editor
	text   string
	cursor int
}

// Editor is the originator: a text buffer with a cursor. The zero value is
// an empty editor.
type Editor struct {
	text   string
	cursor int // in runes
}

// NewEditor returns an empty editor.
func NewEditor() *Editor { return &Editor{} }

// Text returns the current text.
func (e *Editor) Text() string { return e.text }

// Cursor returns the cursor position in characters (0 = before the first).
func (e *Editor) Cursor() int { return e.cursor }

// Type inserts s at the cursor and moves the cursor past it.
func (e *Editor) Type(s string) {
	r := []rune(e.text)
	ins := []rune(s)
	out := make([]rune, 0, len(r)+len(ins))
	out = append(append(append(out, r[:e.cursor]...), ins...), r[e.cursor:]...)
	e.text = string(out)
	e.cursor += len(ins)
}

// MoveTo puts the cursor at position, which must be in 0..len(text).
func (e *Editor) MoveTo(position int) error {
	if n := len([]rune(e.text)); position < 0 || position > n {
		return fmt.Errorf("%w: %d not in 0..%d", ErrInvalidPosition, position, n)
	}
	e.cursor = position
	return nil
}

// Backspace deletes up to count characters before the cursor.
func (e *Editor) Backspace(count int) error {
	if count < 0 {
		return fmt.Errorf("%w: %d", ErrNegativeCount, count)
	}
	r := []rune(e.text)
	start := max(0, e.cursor-count)
	e.text = string(append(append([]rune{}, r[:start]...), r[e.cursor:]...))
	e.cursor = start
	return nil
}

// Save captures text and cursor.
func (e *Editor) Save() Snapshot {
	return Snapshot{owner: e, text: e.text, cursor: e.cursor}
}

// Restore puts text and cursor back exactly as they were when s was taken.
// A snapshot from another editor (or a zero Snapshot) is rejected.
func (e *Editor) Restore(s Snapshot) error {
	if s.owner != e {
		return ErrForeignSnapshot
	}
	e.text, e.cursor = s.text, s.cursor
	return nil
}

// History is the caretaker: a bounded LIFO stack of snapshots of any type S.
type History[S any] struct {
	stack   []S
	maxSize int
}

// NewHistory keeps at most maxSize snapshots.
func NewHistory[S any](maxSize int) (*History[S], error) {
	if maxSize < 1 {
		return nil, fmt.Errorf("%w: %d", ErrInvalidMaxSize, maxSize)
	}
	return &History[S]{maxSize: maxSize}, nil
}

// Push stores s; when full, the oldest snapshot is dropped, never the newest.
func (h *History[S]) Push(s S) {
	h.stack = append(h.stack, s)
	if len(h.stack) > h.maxSize {
		// Copy rather than reslice so the dropped element is not kept alive
		// by the backing array forever.
		h.stack = append([]S(nil), h.stack[1:]...)
	}
}

// Pop removes and returns the newest snapshot, or ErrEmptyHistory.
func (h *History[S]) Pop() (S, error) {
	var zero S
	if len(h.stack) == 0 {
		return zero, ErrEmptyHistory
	}
	s := h.stack[len(h.stack)-1]
	h.stack[len(h.stack)-1] = zero // release the reference
	h.stack = h.stack[:len(h.stack)-1]
	return s, nil
}

// Size returns how many snapshots are stored.
func (h *History[S]) Size() int { return len(h.stack) }

// IsEmpty reports whether nothing is stored.
func (h *History[S]) IsEmpty() bool { return len(h.stack) == 0 }
