// Package command shows the Command pattern: each edit is an object that
// knows how to do itself and how to undo itself. A History (the invoker)
// runs commands and keeps undo and redo stacks without knowing what any
// command does, so the same History can drive a text editor, an order state
// machine (see the integration tests) or anything else.
//
// Behaviour matches fixtures/regression/command.json:
//   - a new command clears the redo stack (the old future is gone);
//   - undo or redo with nothing to undo/redo is a silent no-op.
//
// Author: Animesh Kumar Dubey
package command

import (
	"errors"
	"fmt"
	"unicode/utf8"
)

// ErrNegativeCount is returned when a delete count is negative.
var ErrNegativeCount = errors.New("command: count must be >= 0")

// Command is one reversible action. The receiver (what it acts on) is bound
// when the command is created, so Execute and Undo take no arguments.
//
// Contract: Undo is only called after a successful Execute, and Execute may
// be called again after Undo (that is what redo does).
type Command interface {
	Execute() error
	Undo() error
}

// History is the invoker: it executes commands and remembers them.
// It is not safe for concurrent use.
type History struct {
	undo []Command
	redo []Command
}

// Execute runs c. On success c goes on the undo stack and the redo stack is
// cleared. On failure nothing is recorded, so a failed command can never be
// "undone".
func (h *History) Execute(c Command) error {
	if err := c.Execute(); err != nil {
		return err
	}
	h.undo = append(h.undo, c)
	h.redo = h.redo[:0]
	return nil
}

// Undo reverts the most recent command. With an empty history it does
// nothing and returns nil. If the command's Undo fails, it stays on the undo
// stack so the history still matches the receiver.
func (h *History) Undo() error {
	if len(h.undo) == 0 {
		return nil
	}
	c := h.undo[len(h.undo)-1]
	if err := c.Undo(); err != nil {
		return fmt.Errorf("undo: %w", err)
	}
	h.undo = h.undo[:len(h.undo)-1]
	h.redo = append(h.redo, c)
	return nil
}

// Redo re-executes the most recently undone command (no-op when none).
func (h *History) Redo() error {
	if len(h.redo) == 0 {
		return nil
	}
	c := h.redo[len(h.redo)-1]
	if err := c.Execute(); err != nil {
		return fmt.Errorf("redo: %w", err)
	}
	h.redo = h.redo[:len(h.redo)-1]
	h.undo = append(h.undo, c)
	return nil
}

// CanUndo reports whether Undo would do something.
func (h *History) CanUndo() bool { return len(h.undo) > 0 }

// CanRedo reports whether Redo would do something.
func (h *History) CanRedo() bool { return len(h.redo) > 0 }

// TextBuffer is the receiver: plain text that commands modify.
type TextBuffer struct {
	text string
}

// String returns the current text.
func (b *TextBuffer) String() string { return b.text }

// appendCmd appends text; undo cuts the same number of bytes off the end.
type appendCmd struct {
	buf  *TextBuffer
	text string
}

func (c *appendCmd) Execute() error {
	c.buf.text += c.text
	return nil
}

func (c *appendCmd) Undo() error {
	c.buf.text = c.buf.text[:len(c.buf.text)-len(c.text)]
	return nil
}

// NewAppend returns a command that appends text to buf.
func NewAppend(buf *TextBuffer, text string) Command {
	return &appendCmd{buf: buf, text: text}
}

// deleteCmd removes the last n characters. It saves what it removed during
// Execute, because Undo cannot know it in advance: deleting 10 from "abc"
// removes only 3.
type deleteCmd struct {
	buf     *TextBuffer
	n       int
	removed string
}

func (c *deleteCmd) Execute() error {
	// Step back rune by rune, so a delete never splits a multi-byte character.
	// Converting to []rune and back would replace invalid bytes for good.
	text, cut := c.buf.text, len(c.buf.text)
	for i := 0; i < c.n && cut > 0; i++ {
		_, size := utf8.DecodeLastRuneInString(text[:cut])
		cut -= size
	}
	c.removed = text[cut:]
	c.buf.text = text[:cut]
	return nil
}

func (c *deleteCmd) Undo() error {
	c.buf.text += c.removed
	return nil
}

// NewDelete returns a command that deletes the last n characters of buf
// (all of them if n exceeds the length). n must not be negative.
func NewDelete(buf *TextBuffer, n int) (Command, error) {
	if n < 0 {
		return nil, fmt.Errorf("%w: %d", ErrNegativeCount, n)
	}
	return &deleteCmd{buf: buf, n: n}, nil
}

// Editor is a small convenience client tying a buffer to a history.
type Editor struct {
	buf     TextBuffer
	history History
}

// NewEditor returns an editor with empty text.
func NewEditor() *Editor { return &Editor{} }

// Text returns the current text.
func (e *Editor) Text() string { return e.buf.String() }

// Append appends text as an undoable command.
func (e *Editor) Append(text string) error {
	return e.history.Execute(NewAppend(&e.buf, text))
}

// Delete deletes the last n characters as an undoable command.
func (e *Editor) Delete(n int) error {
	c, err := NewDelete(&e.buf, n)
	if err != nil {
		return err
	}
	return e.history.Execute(c)
}

// Undo reverts the last edit (no-op when there is none).
func (e *Editor) Undo() error { return e.history.Undo() }

// Redo re-applies the last undone edit (no-op when there is none).
func (e *Editor) Redo() error { return e.history.Redo() }
