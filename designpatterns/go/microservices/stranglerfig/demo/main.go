// Command demo runs the Strangler Fig lesson and prints each step.
//
// A legacy monolith is replaced route by route. A route is first shadowed
// (legacy still answers, the modern service gets a copy of each GET and any
// difference is logged), then migrated (modern answers), and can be rolled
// back in one call. Both systems are in-process handlers.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/stranglerfig/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/stranglerfig"
)

func main() {
	fmt.Println("== Strangler fig ==")
	// Both systems give the same answer; the X-Served-By header only shows
	// who answered (shadow mode compares status and body, not headers).
	legacy := apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		return apigateway.Response{Status: 200, Body: "data for " + r.Path,
			Headers: map[string]string{"X-Served-By": "legacy"}}, nil
	})
	modern := apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		if r.Path == "/invoices/2" { // a bug the shadow phase should catch
			return apigateway.Response{Status: 500, Body: "nil pointer"}, nil
		}
		return apigateway.Response{Status: 200, Body: "data for " + r.Path,
			Headers: map[string]string{"X-Served-By": "modern"}}, nil
	})
	router := stranglerfig.New(legacy, modern)

	get := func(path string) {
		r, _ := router.Handle(apigateway.Request{Method: "GET", Path: path})
		fmt.Printf("GET %s -> Route %s; answered by %s: %d %q\n", path, router.Route(path), r.Headers["X-Served-By"], r.Status, r.Body)
	}

	_ = router.Shadow("/invoices")
	fmt.Printf("Shadow(/invoices); Routes() -> %v\n", router.Routes())
	get("/invoices/1")
	get("/invoices/2") // legacy answers the user; the difference is only logged
	fmt.Printf("Mismatches() -> %q\n", router.Mismatches())

	// Once the shadow log is clean (bug fixed), switch the route over.
	_ = router.Migrate("/invoices")
	_ = router.Migrate("/users")
	fmt.Printf("Migrate(/invoices, /users); Routes() -> %v\n", router.Routes())
	get("/invoices/1")
	get("/users/7")
	// Edge case: prefixes match whole segments, so /usersettings stays on legacy.
	get("/usersettings")

	_ = router.Rollback("/users")
	fmt.Printf("Rollback(/users) -> Route(/users/7) = %s\n", router.Route("/users/7"))

	if err := router.Rollback("/catalog"); err != nil {
		fmt.Printf("Rollback(/catalog) -> error: %v\n", err)
	}
	if err := router.Migrate("/invoices"); err != nil {
		fmt.Printf("Migrate(/invoices again) -> error: %v\n", err)
	}
	if err := router.Shadow("reports"); err != nil {
		fmt.Printf("Shadow(reports) -> error: %v\n", err)
	}
}
