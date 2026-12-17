// Command demo runs the API Composition lesson and prints each step.
//
// An order-details view is built from three services. User and order are
// required parts; recommendations are optional, so when that service fails
// the caller still gets the page with the failure listed in Errors. When a
// required part fails, the whole composition fails with a typed
// *CompositionError. The demo uses in-process fake services.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/apicomposition/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"

	ac "tutorials/designpatterns/microservices/apicomposition"
)

type users struct{}

func (users) GetUser(id string) (ac.User, error) {
	if id != "u1" {
		return ac.User{}, fmt.Errorf("user %s not found", id)
	}
	return ac.User{ID: "u1", Name: "Ada"}, nil
}

type orders struct{}

func (orders) GetOrder(id string) (ac.Order, error) {
	return ac.Order{ID: id, UserID: "u1", Items: []ac.OrderLine{
		{SKU: "PEN", Quantity: 3, UnitPriceCents: 150},
		{SKU: "BOOK", Quantity: 1, UnitPriceCents: 2500},
	}}, nil
}

// recs can be switched off to simulate an outage of the optional service.
type recs struct{ down bool }

func (r recs) Recommend(string) ([]string, error) {
	if r.down {
		return nil, errors.New("recommendations timed out")
	}
	return []string{"INK", "BOOKMARK"}, nil
}

func main() {
	fmt.Println("== API composition ==")
	show := func(label string, d ac.OrderDetails, err error) {
		if err != nil {
			fmt.Printf("%s -> error: %v\n", label, err)
			return
		}
		fmt.Printf("%s -> user %s, %d items, total %d cents, recs %v, errors %v\n",
			label, d.UserName, d.ItemCount, d.TotalCents, d.Recommendations, d.Errors)
	}

	healthy := ac.NewOrderDetailsComposer(users{}, orders{}, recs{})
	d, err := healthy.GetOrderDetails("u1", "o-9")
	show("all services up", d, err)

	// Optional part down: a partial response instead of an error page.
	degraded := ac.NewOrderDetailsComposer(users{}, orders{}, recs{down: true})
	d, err = degraded.GetOrderDetails("u1", "o-9")
	show("recommendations down", d, err)

	// Required part down: nothing to show, and the error says which part.
	_, err = healthy.GetOrderDetails("u2", "o-9")
	show("unknown user", ac.OrderDetails{}, err)
	var ce *ac.CompositionError
	if errors.As(err, &ce) {
		fmt.Printf("errors.As(*CompositionError) -> part %q\n", ce.Part)
	}

	// The generic Composer underneath works with any parts.
	c := ac.NewComposer()
	_ = c.AddPart("price", true, func() (any, error) { return 999, nil })
	_ = c.AddPart("stock", false, func() (any, error) { return nil, errors.New("inventory slow") })
	comp, _ := c.Compose()
	fmt.Printf("Composer -> values %v, failures %+v\n", comp.Values, comp.Errors)
	if err := c.AddPart("price", false, nil); err != nil {
		fmt.Printf("AddPart(price again) -> error: %v\n", err)
	}
}
