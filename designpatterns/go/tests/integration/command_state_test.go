//go:build integration

// Integration tests: command state.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"errors"
	"testing"

	"tutorials/designpatterns/behavioral/command"
	"tutorials/designpatterns/behavioral/state"
)

// transition is a Command that fires one event on an order. It saves a
// memento before executing so Undo can put the order back exactly as it
// was, without the state machine needing "reverse" transitions.
type transition struct {
	order  *state.Order
	event  string
	before state.Memento
}

func (c *transition) Execute() error {
	c.before = c.order.Save()
	return c.order.Apply(c.event)
}

func (c *transition) Undo() error { return c.order.Restore(c.before) }

func fire(t *testing.T, h *command.History, o *state.Order, event string) error {
	t.Helper()
	return h.Execute(&transition{order: o, event: event})
}

func expectStatus(t *testing.T, o *state.Order, want state.Status) {
	t.Helper()
	if o.Status() != want {
		t.Fatalf("status = %s, want %s", o.Status(), want)
	}
}

func TestCommandsDriveStateMachineWithUndo(t *testing.T) {
	var h command.History
	o := state.NewOrder("o-1")

	fire(t, &h, o, "pay")
	fire(t, &h, o, "ship")
	expectStatus(t, o, state.Shipped)

	h.Undo()
	expectStatus(t, o, state.Paid)
	h.Undo()
	expectStatus(t, o, state.New)
	h.Undo() // empty history: no-op
	expectStatus(t, o, state.New)

	h.Redo()
	h.Redo()
	expectStatus(t, o, state.Shipped)
}

func TestRejectedTransitionIsNotRecorded(t *testing.T) {
	var h command.History
	o := state.NewOrder("o-2")
	if err := fire(t, &h, o, "deliver"); !errors.Is(err, state.ErrInvalidTransition) {
		t.Fatalf("err = %v", err)
	}
	if h.CanUndo() {
		t.Fatal("a failed command landed on the undo stack")
	}
	expectStatus(t, o, state.New)
}

func TestUndoThenNewCommandDropsRedo(t *testing.T) {
	var h command.History
	o := state.NewOrder("o-3")
	fire(t, &h, o, "pay")
	fire(t, &h, o, "ship")
	h.Undo() // back to PAID
	if err := fire(t, &h, o, "cancel"); err != nil {
		t.Fatal(err)
	}
	expectStatus(t, o, state.Cancelled)
	if h.CanRedo() {
		t.Fatal("redo should be cleared by the cancel command")
	}
	h.Undo()
	expectStatus(t, o, state.Paid)
}
