// Unit tests for state.go in the state package.
//
// Author: Animesh Kumar Dubey

package state_test

import (
	"errors"
	"testing"

	"tutorials/designpatterns/behavioral/state"
)

func TestHappyPath(t *testing.T) {
	o := state.NewOrder("o1")
	if o.Status() != state.New {
		t.Fatalf("initial = %s", o.Status())
	}
	steps := []struct {
		do   func() error
		want state.Status
	}{{o.Pay, state.Paid}, {o.Ship, state.Shipped}, {o.Deliver, state.Delivered}}
	for _, s := range steps {
		if err := s.do(); err != nil {
			t.Fatal(err)
		}
		if o.Status() != s.want {
			t.Fatalf("status = %s, want %s", o.Status(), s.want)
		}
	}
}

func TestCancelFromNewAndPaid(t *testing.T) {
	a := state.NewOrder("a")
	if err := a.Cancel(); err != nil || a.Status() != state.Cancelled {
		t.Fatalf("cancel from NEW: %v %s", err, a.Status())
	}
	b := state.NewOrder("b")
	b.Pay()
	if err := b.Cancel(); err != nil || b.Status() != state.Cancelled {
		t.Fatalf("cancel from PAID: %v %s", err, b.Status())
	}
}

func TestInvalidEventLeavesStateUnchanged(t *testing.T) {
	o := state.NewOrder("o")
	err := o.Ship()
	var te *state.TransitionError
	if !errors.As(err, &te) || te.From != state.New || te.Event != "ship" {
		t.Fatalf("err = %v", err)
	}
	if !errors.Is(err, state.ErrInvalidTransition) {
		t.Fatal("TransitionError should match ErrInvalidTransition")
	}
	if o.Status() != state.New {
		t.Fatalf("state changed to %s", o.Status())
	}
}

func TestTerminalStatesRejectEverything(t *testing.T) {
	for _, path := range [][]string{{"pay", "ship", "deliver"}, {"cancel"}} {
		o := state.NewOrder("o")
		for _, e := range path {
			if err := o.Apply(e); err != nil {
				t.Fatal(err)
			}
		}
		final := o.Status()
		for _, e := range []string{"pay", "ship", "deliver", "cancel"} {
			if err := o.Apply(e); !errors.Is(err, state.ErrInvalidTransition) {
				t.Errorf("%s accepted %s: %v", final, e, err)
			}
		}
		if o.Status() != final {
			t.Fatalf("terminal state changed to %s", o.Status())
		}
	}
}

func TestApplyUnknownEvent(t *testing.T) {
	if err := state.NewOrder("o").Apply("refund"); !errors.Is(err, state.ErrUnknownEvent) {
		t.Fatalf("err = %v", err)
	}
}

func TestMementoRestore(t *testing.T) {
	o := state.NewOrder("o")
	saved := o.Save()
	o.Pay()
	o.Ship()
	if err := o.Restore(saved); err != nil || o.Status() != state.New {
		t.Fatalf("restore: %v %s", err, o.Status())
	}
	if err := o.Restore(state.Memento{}); !errors.Is(err, state.ErrInvalidMemento) {
		t.Fatalf("zero memento: %v", err)
	}
}
