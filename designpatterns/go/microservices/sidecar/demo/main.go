// Command demo runs the Sidecar lesson and prints each step.
//
// The sidecar sits next to the app and adds the cross-cutting parts so the
// app does not have to: a request id, the platform's auth token, one retry
// for a failed GET (never for a POST, which may not be safe to repeat), and
// per-route metrics and a log. The app here is an in-process handler that
// fails its first GET and always fails one POST.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/sidecar/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"errors"
	"fmt"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/sidecar"
)

func main() {
	fmt.Println("== Sidecar ==")
	appCalls := 0
	app := apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		appCalls++
		switch {
		case r.Path == "/orders" && r.Method == "GET" && appCalls == 1:
			return apigateway.Response{Status: 503, Body: "warming up"}, nil
		case r.Path == "/payments":
			return apigateway.Response{}, errors.New("connection reset")
		}
		// Echo what the app received, to show what the sidecar added.
		return apigateway.Response{Status: 200, Body: fmt.Sprintf("auth=%q id=%q",
			r.Headers[sidecar.AuthorizationHeader], r.Headers[apigateway.RequestIDHeader])}, nil
	})
	sc := sidecar.New(app, sidecar.SidecarConfig{AuthToken: "platform-secret", RetryIdempotent: true}, nil)

	call := func(method, path string, headers map[string]string) {
		before := appCalls
		r, _ := sc.Handle(apigateway.Request{Method: method, Path: path, Headers: headers})
		fmt.Printf("%s %s -> %d %s (app calls %d)\n", method, path, r.Status, r.Body, appCalls-before)
	}
	// The first GET fails with 503 and the sidecar retries it once.
	call("GET", "/orders", nil)
	// The caller's own Authorization is replaced: the platform owns auth.
	call("GET", "/orders", map[string]string{"authorization": "Bearer stolen", "X-Request-Id": "trace-7"})
	// A POST is not retried; an app error becomes a 502.
	call("POST", "/payments", nil)

	// Edge case: config changes at run time, without touching the app.
	sc.Reconfigure(sidecar.SidecarConfig{})
	call("GET", "/orders", nil)

	for _, m := range sc.Metrics() {
		fmt.Printf("metrics %-14s -> count %d, errors %d\n", m.Route, m.Count, m.Errors)
	}
	for _, line := range sc.Log() {
		fmt.Printf("log -> %s\n", line)
	}
}
