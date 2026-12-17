// Command demo runs the Fallback lesson and prints each step.
//
// Chain.Get tries the primary source; on failure it serves the last known
// good value for that key; if there is none, a default. Every result says
// where it came from. When every step fails, the error lists why each one
// failed. The primary here is an in-process fake that can be switched off.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/fallback/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"

	"tutorials/designpatterns/microservices/fallback"
)

func main() {
	fmt.Println("== Fallback ==")
	up := true
	prices := map[string]int{"PEN": 150, "BOOK": 2500}
	primary := func(sku string) (int, error) {
		if !up {
			return 0, errors.New("pricing service timed out")
		}
		p, ok := prices[sku]
		if !ok {
			return 0, fmt.Errorf("no price for %s", sku)
		}
		return p, nil
	}
	chain := fallback.New(primary, func() (int, error) { return 999, nil }) // list price

	get := func(c *fallback.Chain[int], sku string) {
		r, err := c.Get(sku)
		if err != nil {
			fmt.Printf("Get(%s) -> error: %v\n", sku, err)
			return
		}
		fmt.Printf("Get(%s) -> %d from %s\n", sku, r.Value, r.Source)
	}

	get(chain, "PEN") // primary answers and the value is remembered
	up = false
	get(chain, "PEN")  // primary down: last known good value
	get(chain, "BOOK") // never cached: the default

	// Edge case: every primary success refreshes the cache, so an outage
	// serves the newest good value, not the first one ever seen.
	up = true
	prices["PEN"] = 175
	get(chain, "PEN")
	up = false
	get(chain, "PEN")

	// Error path: no default configured, so a cache miss has nowhere to go.
	strict := fallback.New[int](primary, nil)
	_, err := strict.Get("PEN")
	fmt.Printf("strict Get(PEN) -> error: %v\n", err)
	var nf *fallback.NoFallbackLeftError
	if errors.As(err, &nf) {
		fmt.Printf("errors.As -> %d failures; errors.Is(ErrNoFallbackLeft) %v\n", len(nf.Failures), errors.Is(err, fallback.ErrNoFallbackLeft))
	}
}
