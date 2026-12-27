// Package apicomposition shows the API Composition pattern: one query is
// answered by calling several services and joining their results in memory.
//
// Two rules make a composer predictable:
//
//   - Every part is called exactly once, in registration order, whatever
//     happened to the others. In production the calls are a parallel fan-out
//     (in Go: one goroutine per part and a sync.WaitGroup, so the latency is
//     the slowest call, not the sum). This version runs them one after
//     another so tests are deterministic, with the same semantics: failures
//     are judged only after every call has returned.
//   - Required vs optional. A failed required part fails the request with a
//     *CompositionError naming the first failed required part. A failed
//     optional part gives a partial result: it is absent from Values and
//     listed in Errors.
//
// Behaviour matches fixtures/regression/apicomposition.json.
//
// Author: Animesh Kumar Dubey
package apicomposition

import (
	"errors"
	"fmt"
)

// ErrDuplicatePart is returned by AddPart for a name already in use.
var ErrDuplicatePart = errors.New("apicomposition: duplicate part")

// CompositionError reports that a required part failed. It unwraps to the
// downstream error.
type CompositionError struct {
	Part  string
	Cause error
}

// Error implements error.
func (e *CompositionError) Error() string {
	return fmt.Sprintf("apicomposition: required part %q failed: %v", e.Part, e.Cause)
}

// Unwrap returns the downstream error, for errors.Is / errors.As.
func (e *CompositionError) Unwrap() error { return e.Cause }

// PartFailure is one optional part that failed, and why.
type PartFailure struct {
	Part    string
	Message string
}

// Composition is the result of Compose: values by part name (failed
// optional parts absent) and the failed optional parts, in part order.
type Composition struct {
	Values map[string]any
	Errors []PartFailure
}

type part struct {
	name     string
	required bool
	fetch    func() (any, error)
}

// Composer is the generic composer: add parts, then Compose them.
type Composer struct {
	parts []part
}

// NewComposer returns a composer with no parts.
func NewComposer() *Composer { return &Composer{} }

// AddPart adds a part; fetch calls one downstream service.
func (c *Composer) AddPart(name string, required bool, fetch func() (any, error)) error {
	for _, p := range c.parts {
		if p.name == name {
			return fmt.Errorf("%w: %q", ErrDuplicatePart, name)
		}
	}
	c.parts = append(c.parts, part{name, required, fetch})
	return nil
}

// Compose calls every part once, in order, then judges the failures.
func (c *Composer) Compose() (Composition, error) {
	result := Composition{Values: make(map[string]any)}
	errs := make([]error, len(c.parts))
	for i, p := range c.parts {
		// No early return: a parallel fan-out has already sent every request
		// by the time the first one fails.
		v, err := p.fetch()
		if err != nil {
			errs[i] = err
			continue
		}
		result.Values[p.name] = v
	}
	for i, p := range c.parts {
		if errs[i] != nil && p.required {
			return Composition{}, &CompositionError{Part: p.name, Cause: errs[i]}
		}
	}
	for i, p := range c.parts {
		if errs[i] != nil {
			result.Errors = append(result.Errors, PartFailure{p.name, errs[i].Error()})
		}
	}
	return result, nil
}

// User is a customer, owned by the user service.
type User struct {
	ID   string
	Name string
}

// OrderLine is one line of an order. Money is in cents.
type OrderLine struct {
	SKU            string
	Quantity       int
	UnitPriceCents int64
}

// Order is owned by the order service.
type Order struct {
	ID     string
	UserID string
	Items  []OrderLine
}

// UserService is the user profile service.
type UserService interface {
	GetUser(userID string) (User, error)
}

// OrderService is the order service.
type OrderService interface {
	GetOrder(orderID string) (Order, error)
}

// RecommendationService suggests products (nice to have).
type RecommendationService interface {
	Recommend(userID string) ([]string, error)
}

// OrderDetails is the composed response. Recommendations is nil when that
// optional part failed (and Errors names it); an empty non-nil slice means
// "nothing to recommend", which is a success.
type OrderDetails struct {
	OrderID         string
	UserName        string
	Items           []OrderLine
	TotalCents      int64
	ItemCount       int
	Recommendations []string
	Errors          []string
}

// OrderDetailsComposer is the order-details endpoint: user (required) +
// order (required) + recommendations (optional).
type OrderDetailsComposer struct {
	users           UserService
	orders          OrderService
	recommendations RecommendationService
}

// NewOrderDetailsComposer wires the three downstream services.
func NewOrderDetailsComposer(users UserService, orders OrderService, recs RecommendationService) *OrderDetailsComposer {
	return &OrderDetailsComposer{users, orders, recs}
}

// GetOrderDetails composes the details of orderID for userID. The three calls
// are independent (each needs only the request's ids), which is what makes a
// parallel fan-out possible. The error is a *CompositionError.
func (o *OrderDetailsComposer) GetOrderDetails(userID, orderID string) (OrderDetails, error) {
	c := NewComposer()
	// Names are distinct constants, so AddPart cannot fail here.
	_ = c.AddPart("user", true, func() (any, error) { return o.users.GetUser(userID) })
	_ = c.AddPart("order", true, func() (any, error) { return o.ownOrder(userID, orderID) })
	_ = c.AddPart("recommendations", false, func() (any, error) { return o.recommendations.Recommend(userID) })
	comp, err := c.Compose()
	if err != nil {
		return OrderDetails{}, err
	}
	user := comp.Values["user"].(User)
	order := comp.Values["order"].(Order)
	d := OrderDetails{OrderID: orderID, UserName: user.Name, Items: append([]OrderLine(nil), order.Items...), Errors: []string{}}
	for _, l := range order.Items {
		d.TotalCents += int64(l.Quantity) * l.UnitPriceCents
		d.ItemCount += l.Quantity
	}
	if recs, ok := comp.Values["recommendations"].([]string); ok {
		// Copy into a non-nil slice: nil must keep meaning "the part failed".
		d.Recommendations = append(make([]string, 0, len(recs)), recs...)
	}
	for _, f := range comp.Errors {
		d.Errors = append(d.Errors, f.Part)
	}
	return d, nil
}

// ownOrder fetches the order and checks that it is the user's. Order ids can be
// guessed, so being signed in is not enough. The answer is the same as for an
// unknown order: it must not confirm that the id exists.
func (o *OrderDetailsComposer) ownOrder(userID, orderID string) (Order, error) {
	order, err := o.orders.GetOrder(orderID)
	if err == nil && order.UserID != userID {
		return Order{}, fmt.Errorf("no order %s", orderID)
	}
	return order, err
}
