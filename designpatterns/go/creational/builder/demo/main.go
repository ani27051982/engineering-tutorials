// Command demo runs the Builder lesson and prints each step.
//
// It builds a POST request step by step, shows the defaults a minimal GET
// gets, and shows that Build checks every cross-field rule at once and
// reports all problems together (errors.Join) instead of one per run.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./creational/builder/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"
	"strings"
	"time"

	"tutorials/designpatterns/creational/builder"
)

func main() {
	fmt.Println("== Builder ==")

	// Optional parts are added in any order; nothing is validated until Build.
	req, err := builder.NewRequest().
		Method("post").
		URL("https://api.example.com/orders").
		Header("content-type", "application/json").
		Query("dry_run", "true").
		Body(`{"sku":"A1"}`).
		Timeout(5 * time.Second).
		Build()
	if err != nil {
		fmt.Printf("Build() -> error: %v\n", err)
		return
	}
	fmt.Printf("POST build -> %s %s (timeout %v, body %s)\n", req.Method(), req.FullURL(), req.Timeout(), req.Body())
	fmt.Printf("Header(Content-Type) -> %q (names are canonicalised)\n", req.Header("Content-Type"))

	// Edge case: only the URL is required; method and timeout get defaults.
	get, _ := builder.NewRequest().URL("http://localhost/health").Build()
	fmt.Printf("minimal build -> %s %s (timeout %v)\n", get.Method(), get.URL(), get.Timeout())

	// Error path: four broken rules, one Build call, one joined error.
	_, err = builder.NewRequest().
		Method("GET").
		URL("ftp://files").
		Header(" ", "x").
		Body("not allowed on GET").
		Timeout(0).
		Build()
	fmt.Printf("broken build -> error: %s\n", strings.ReplaceAll(err.Error(), "\n", "; "))
	fmt.Printf("errors.Is(err, ErrBodyNotAllowed) -> %v\n", errors.Is(err, builder.ErrBodyNotAllowed))

	if _, err := builder.NewRequest().Build(); err != nil {
		fmt.Printf("no URL -> error: %v\n", err)
	}
}
