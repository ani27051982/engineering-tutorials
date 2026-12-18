// The order and its state machine.
//
//	placed -> accepted -> preparing -> ready -> picked_up -> delivered
//	   \          \            \          \          \
//	    +----------+------------+----------+----------+--> cancelled -> refunded
//
// "placed" covers the payment step (payment pending, then captured). A
// cancelled order with no money taken is terminal; one with a capture (or a
// payment whose outcome is unknown) moves on to refunded once the refund is
// confirmed. Every change bumps Version, which is what optimistic writes and
// the tracking long-poll compare against.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"errors"
	"fmt"
	"time"
)

// State is an order state.
type State string

// Order states.
const (
	Placed    State = "placed"
	Accepted  State = "accepted"
	Preparing State = "preparing"
	Ready     State = "ready"
	PickedUp  State = "picked_up"
	Delivered State = "delivered"
	Cancelled State = "cancelled"
	Refunded  State = "refunded"
)

// AllStates in lifecycle order.
var AllStates = []State{Placed, Accepted, Preparing, Ready, PickedUp, Delivered, Cancelled, Refunded}

var transitions = map[State][]State{
	Placed:    {Accepted, Cancelled},
	Accepted:  {Preparing, Cancelled},
	Preparing: {Ready, Cancelled},
	Ready:     {PickedUp, Cancelled},
	PickedUp:  {Delivered, Cancelled},
	Cancelled: {Refunded},
}

// CanMove reports whether from -> to is a legal transition.
func CanMove(from, to State) bool {
	for _, s := range transitions[from] {
		if s == to {
			return true
		}
	}
	return false
}

// ErrIllegalTransition is returned for a move the state machine forbids.
var ErrIllegalTransition = errors.New("illegal state transition")

// Payment states inside the order.
const (
	PayPending       = "pending"
	PayCaptured      = "captured"
	PayFailed        = "failed"
	PayRefundPending = "refund_pending"
	PayRefunded      = "refunded"
	PayNone          = "none" // nothing to refund (cancelled before any charge could exist)
)

// Transition is one entry of an order's history.
type Transition struct {
	AtSec  float64 `json:"at_s"` // seconds after the order was placed
	From   State   `json:"from"`
	To     State   `json:"to"`
	Reason string  `json:"reason,omitempty"`
}

// Order is one customer order.
type Order struct {
	ID           string       `json:"id"`
	City         string       `json:"city"`
	CustomerID   string       `json:"customer_id"`
	RestaurantID string       `json:"restaurant_id"`
	Lines        []Line       `json:"lines"`
	Drop         Point        `json:"drop"`
	Quote        Quote        `json:"quote"`
	State        State        `json:"state"`
	Payment      string       `json:"payment"`
	ChargeID     string       `json:"charge_id,omitempty"`
	RefundID     string       `json:"refund_id,omitempty"`
	PayAttempts  int          `json:"payment_attempts"`
	RiderID      string       `json:"rider_id,omitempty"`
	BundleWith   string       `json:"batched_with,omitempty"`
	Reason       string       `json:"cancel_reason,omitempty"`
	Version      int          `json:"version"`
	PlacedAt     time.Time    `json:"placed_at"`
	ETA          time.Time    `json:"eta"`
	ExpectReady  time.Time    `json:"expected_ready_at,omitempty"`
	History      []Transition `json:"history"`

	nextPayAt      time.Time
	paidAt         time.Time
	acceptDeadline time.Time
	acceptedAt     time.Time
	readyAt        time.Time
	assignedAt     time.Time
	pickedAt       time.Time
	deliveredAt    time.Time
	eligibleAt     time.Time // when it started waiting for a rider
	dispatchAfter  time.Time // the rider re-search after a reassignment waits until then
	predictedMin   float64   // predicted placed->delivered minutes at placement
	predictedRaw   float64   // the same without the learned bias correction
	paying         bool      // a gateway call for this order is in flight
	pooledAt       time.Time // when dispatch first considered it (assignment latency starts)
}

// Terminal reports whether nothing more will happen to the order.
func (o *Order) Terminal() bool {
	switch o.State {
	case Delivered, Refunded:
		return true
	case Cancelled:
		return o.Payment == PayFailed || o.Payment == PayNone
	}
	return false
}

// move applies a legal transition and records it.
func (o *Order) move(to State, now time.Time, reason string) error {
	if !CanMove(o.State, to) {
		return fmt.Errorf("%w: %s -> %s", ErrIllegalTransition, o.State, to)
	}
	o.History = append(o.History, Transition{AtSec: round1(now.Sub(o.PlacedAt).Seconds()), From: o.State, To: to, Reason: reason})
	o.State = to
	o.Version++
	return nil
}

func (o *Order) copy() Order {
	c := *o
	c.Lines = append([]Line(nil), o.Lines...)
	c.History = append([]Transition(nil), o.History...)
	c.Quote.Lines = append([]QuoteLine(nil), o.Quote.Lines...)
	return c
}
