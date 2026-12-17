// Package state shows the State pattern with an order lifecycle:
//
//	NEW --pay--> PAID --ship--> SHIPPED --deliver--> DELIVERED
//	 |            |
//	 +--cancel----+--cancel--> CANCELLED
//
// Each state is its own type that knows only the events it accepts. The
// Order (the context) delegates every event to its current state object and
// swaps that object on success. There is no central switch over
// (state, event): adding a state means adding a type, not editing a table
// that every state shares.
//
// An invalid event returns an error and leaves the state unchanged, as in
// fixtures/regression/state.json.
//
// Author: Animesh Kumar Dubey
package state

import (
	"errors"
	"fmt"
)

// Status is the externally visible name of a state.
type Status string

// The order statuses.
const (
	New       Status = "NEW"
	Paid      Status = "PAID"
	Shipped   Status = "SHIPPED"
	Delivered Status = "DELIVERED"
	Cancelled Status = "CANCELLED"
)

// Sentinel errors.
var (
	// ErrInvalidTransition: the event is not allowed in the current state.
	ErrInvalidTransition = errors.New("state: invalid transition")
	// ErrUnknownEvent: Apply got an event name it does not know.
	ErrUnknownEvent = errors.New("state: unknown event")
	// ErrInvalidMemento: Restore got a zero Memento.
	ErrInvalidMemento = errors.New("state: invalid memento")
)

// TransitionError says which event was refused in which state.
// errors.Is(err, ErrInvalidTransition) is true for every TransitionError.
type TransitionError struct {
	From  Status
	Event string
}

// Error implements error.
func (e *TransitionError) Error() string {
	return fmt.Sprintf("state: cannot %s an order that is %s", e.Event, e.From)
}

// Unwrap lets errors.Is match ErrInvalidTransition.
func (e *TransitionError) Unwrap() error { return ErrInvalidTransition }

// orderState is the State interface. Each method returns the next state.
// Methods are unexported so only this package can drive transitions; the
// public API is the Order.
type orderState interface {
	status() Status
	pay() (orderState, error)
	ship() (orderState, error)
	deliver() (orderState, error)
	cancel() (orderState, error)
}

// refuseAll rejects every event. Concrete states embed it and override only
// the events they accept: Go's embedding gives us "default methods".
type refuseAll struct{ s Status }

func (r refuseAll) status() Status { return r.s }
func (r refuseAll) refuse(event string) (orderState, error) {
	return nil, &TransitionError{From: r.s, Event: event}
}
func (r refuseAll) pay() (orderState, error)     { return r.refuse("pay") }
func (r refuseAll) ship() (orderState, error)    { return r.refuse("ship") }
func (r refuseAll) deliver() (orderState, error) { return r.refuse("deliver") }
func (r refuseAll) cancel() (orderState, error)  { return r.refuse("cancel") }

type newState struct{ refuseAll }

func (newState) pay() (orderState, error)    { return paidState{refuseAll{Paid}}, nil }
func (newState) cancel() (orderState, error) { return cancelledState{refuseAll{Cancelled}}, nil }

type paidState struct{ refuseAll }

func (paidState) ship() (orderState, error)   { return shippedState{refuseAll{Shipped}}, nil }
func (paidState) cancel() (orderState, error) { return cancelledState{refuseAll{Cancelled}}, nil }

type shippedState struct{ refuseAll }

func (shippedState) deliver() (orderState, error) { return deliveredState{refuseAll{Delivered}}, nil }

// Terminal states accept nothing, so they add no methods at all.
type deliveredState struct{ refuseAll }
type cancelledState struct{ refuseAll }

// Order is the context. It is not safe for concurrent use.
type Order struct {
	ID    string
	state orderState
}

// NewOrder returns an order in state NEW.
func NewOrder(id string) *Order {
	return &Order{ID: id, state: newState{refuseAll{New}}}
}

// Status returns the current status.
func (o *Order) Status() Status { return o.state.status() }

// transition applies a state method and swaps state only on success, which
// is what guarantees "invalid event leaves the state unchanged".
func (o *Order) transition(step func() (orderState, error)) error {
	next, err := step()
	if err != nil {
		return err
	}
	o.state = next
	return nil
}

// Pay moves NEW -> PAID.
func (o *Order) Pay() error { return o.transition(o.state.pay) }

// Ship moves PAID -> SHIPPED.
func (o *Order) Ship() error { return o.transition(o.state.ship) }

// Deliver moves SHIPPED -> DELIVERED.
func (o *Order) Deliver() error { return o.transition(o.state.deliver) }

// Cancel moves NEW or PAID -> CANCELLED.
func (o *Order) Cancel() error { return o.transition(o.state.cancel) }

// Apply dispatches an event by name ("pay", "ship", "deliver", "cancel"),
// which is handy when events arrive as data (queues, fixtures).
func (o *Order) Apply(event string) error {
	switch event {
	case "pay":
		return o.Pay()
	case "ship":
		return o.Ship()
	case "deliver":
		return o.Deliver()
	case "cancel":
		return o.Cancel()
	}
	return fmt.Errorf("%w: %q", ErrUnknownEvent, event)
}

// Memento is an opaque snapshot of an order's state (the Memento pattern).
// Only Order can create or read one, so callers can save and restore state
// (e.g. for undo) without being able to forge an arbitrary state.
type Memento struct {
	s orderState
}

// Save returns a snapshot of the current state.
func (o *Order) Save() Memento { return Memento{s: o.state} }

// Restore puts the order back into a previously saved state.
func (o *Order) Restore(m Memento) error {
	if m.s == nil {
		return ErrInvalidMemento
	}
	o.state = m.s
	return nil
}
