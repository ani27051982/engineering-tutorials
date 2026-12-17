// Package chainofresponsibility shows the Chain of Responsibility pattern:
// an expense claim walks a chain of approvers until one of them approves it.
//
//   - Approver is the handler interface. Each handler knows only its own
//     successor and decides only for itself.
//   - TeamLead, Manager and Director are concrete handlers with limits of
//     100000, 500000 and 2000000 cents (inclusive).
//   - Approve(head, amount) starts the walk and returns who approved and
//     every handler that was asked.
//
// Go note: embedding is not inheritance. A method on an embedded base type
// cannot call an override defined on the outer type, so the walk is a
// function over the Approver interface rather than a base-class method. That
// keeps overrides working (see the unit test with a handler that never
// approves).
//
// Behaviour matches fixtures/regression/chainofresponsibility.json.
//
// Author: Animesh Kumar Dubey
package chainofresponsibility

import (
	"errors"
	"fmt"
)

// Rejected is Result.ApprovedBy when nobody in the chain could approve.
const Rejected = "rejected"

// ErrNegativeAmount is returned by Approve for an amount below zero.
var ErrNegativeAmount = errors.New("chainofresponsibility: amount must not be negative")

// Approver is one handler in the chain.
type Approver interface {
	// Name identifies the handler in results.
	Name() string
	// LimitCents is the highest amount this handler may approve.
	LimitCents() int64
	// CanApprove reports whether this handler approves amountCents itself.
	CanApprove(amountCents int64) bool
	// SetNext links a successor and returns it, so links can be chained:
	// lead.SetNext(manager).SetNext(director).
	SetNext(next Approver) Approver
	// NextHandler returns the successor, or nil at the end of the chain.
	NextHandler() Approver
}

// Result is the outcome of one claim.
type Result struct {
	ApprovedBy string   // handler name, or Rejected
	Path       []string // every handler that looked at the claim, in order
}

// Approved reports whether some handler approved the claim.
func (r Result) Approved() bool { return r.ApprovedBy != Rejected }

// link holds what every concrete handler shares. It is embedded, so the
// concrete types get Name, LimitCents, CanApprove, SetNext and NextHandler.
type link struct {
	name  string
	limit int64
	next  Approver
}

func (l *link) Name() string                      { return l.name }
func (l *link) LimitCents() int64                 { return l.limit }
func (l *link) CanApprove(amountCents int64) bool { return amountCents <= l.limit }
func (l *link) NextHandler() Approver             { return l.next }

func (l *link) SetNext(next Approver) Approver {
	l.next = next
	return next
}

// TeamLead approves claims up to 1,000.00 (100000 cents).
type TeamLead struct{ link }

// Manager approves claims up to 5,000.00 (500000 cents).
type Manager struct{ link }

// Director approves claims up to 20,000.00 (2000000 cents).
type Director struct{ link }

// NewTeamLead returns a TeamLead with no successor.
func NewTeamLead() *TeamLead { return &TeamLead{link{name: "TeamLead", limit: 100_000}} }

// NewManager returns a Manager with no successor.
func NewManager() *Manager { return &Manager{link{name: "Manager", limit: 500_000}} }

// NewDirector returns a Director with no successor.
func NewDirector() *Director { return &Director{link{name: "Director", limit: 2_000_000}} }

// DefaultChain builds TeamLead -> Manager -> Director and returns the head.
func DefaultChain() Approver {
	head := NewTeamLead()
	head.SetNext(NewManager()).SetNext(NewDirector())
	return head
}

// Approve walks the chain starting at start. Each handler adds its name to
// the path, approves if it can, and otherwise hands the claim to its
// successor. If the last handler cannot approve, the result is Rejected with
// the full path. The amount is validated once, before any handler sees it.
func Approve(start Approver, amountCents int64) (Result, error) {
	if amountCents < 0 {
		return Result{}, fmt.Errorf("%w: %d", ErrNegativeAmount, amountCents)
	}
	var path []string
	for h := start; h != nil; h = h.NextHandler() {
		path = append(path, h.Name())
		if h.CanApprove(amountCents) {
			return Result{ApprovedBy: h.Name(), Path: path}, nil
		}
	}
	return Result{ApprovedBy: Rejected, Path: path}, nil
}
