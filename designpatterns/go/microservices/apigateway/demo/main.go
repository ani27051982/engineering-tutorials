// Command demo runs the API Gateway lesson and prints each step.
//
// One Gateway sits in front of in-process services: it picks a service by
// the longest matching path prefix, adds a request id when the caller sent
// none, and maps failures to 404 / 502 / 503. The last step goes through
// ServeHTTP with net/http/httptest's recorder, which exercises the HTTP
// adapter without opening a socket.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/apigateway/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"
	"net/http/httptest"
	"strings"

	"tutorials/designpatterns/microservices/apigateway"
)

func echo(name string) apigateway.Handler {
	return apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		return apigateway.Response{Body: fmt.Sprintf("%s handled %s %s", name, r.Method, r.Path)}, nil
	})
}

func main() {
	fmt.Println("== API gateway ==")
	router := apigateway.NewRouter()
	_ = router.Add("/users", "users")
	_ = router.Add("/users/admin", "admin")
	_ = router.Add("/orders", "orders")
	_ = router.Add("/reports", "reports") // routed, but no handler registered
	fmt.Printf("Routes() -> %v\n", router.Routes())

	// Prefixes match whole path segments, and the longest one wins.
	for _, p := range []string{"/users/7", "/users/admin/audit", "/usersx", "/"} {
		fmt.Printf("Resolve(%s) -> %s\n", p, router.Resolve(p))
	}

	gw := apigateway.NewGateway(router, nil) // nil: ids req-1, req-2, ...
	gw.Register("users", echo("users"))
	gw.Register("admin", echo("admin"))
	gw.Register("orders", apigateway.HandlerFunc(func(apigateway.Request) (apigateway.Response, error) {
		return apigateway.Response{}, errors.New("connection refused")
	}))

	call := func(path string, headers map[string]string) {
		r := gw.Handle(apigateway.Request{Method: "GET", Path: path, Headers: headers})
		fmt.Printf("Handle(GET %s) -> %d %q (%s %s)\n", path, r.Status, r.Body,
			apigateway.RequestIDHeader, r.Headers[apigateway.RequestIDHeader])
	}
	call("/users/7", nil)
	// Edge case: a caller-supplied id is kept, so one id follows the request
	// through every hop (header names are case-insensitive).
	call("/users/admin/audit", map[string]string{"x-request-id": "trace-abc"})
	call("/catalog", nil)    // no route -> 404
	call("/reports/q1", nil) // route but no handler -> 502
	call("/orders/1", nil)   // handler error -> 503

	if err := router.Add("/bad/", "x"); err != nil {
		fmt.Printf("Add(/bad/) -> error: %v\n", err)
	}

	rec := httptest.NewRecorder()
	gw.ServeHTTP(rec, httptest.NewRequest("POST", "/users", strings.NewReader("{}")))
	fmt.Printf("ServeHTTP(POST /users) -> %d %q (%s %s)\n", rec.Code, rec.Body.String(),
		apigateway.RequestIDHeader, rec.Header().Get(apigateway.RequestIDHeader))
}
