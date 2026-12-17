//go:build integration

// Integration tests: strangler gateway breaker.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"errors"
	"net/http"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/circuitbreaker"
	"tutorials/designpatterns/microservices/stranglerfig"
)

// TestStranglerBehindGatewayWithBreaker wires
// gateway -> strangler router -> circuit breaker -> new orders service.
// When the new service fails the breaker opens and the gateway answers 503
// without calling it; the operator rolls the route back to legacy (200
// again), and once the service is healthy the route is migrated again and a
// half-open trial closes the breaker.
func TestStranglerBehindGatewayWithBreaker(t *testing.T) {
	clock := &fakeClock{t: time.UnixMilli(0)}
	breaker, err := circuitbreaker.New(2, time.Second, clock.Now)
	if err != nil {
		t.Fatal(err)
	}
	healthy, calls := true, 0
	service := func(r apigateway.Request) (apigateway.Response, error) {
		calls++
		if !healthy {
			return apigateway.Response{}, errors.New("orders-v2 unreachable")
		}
		return apigateway.Response{Status: 200, Body: "new " + r.Path}, nil
	}
	modern := apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		var resp apigateway.Response
		err := breaker.Call(func() error {
			var callErr error
			resp, callErr = service(r)
			return callErr
		})
		return resp, err
	})
	legacy := apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		return apigateway.Response{Status: 200, Body: "legacy " + r.Path}, nil
	})
	router := stranglerfig.New(legacy, modern)
	routes := apigateway.NewRouter()
	routes.Add("/", "shop")
	gateway := apigateway.NewGateway(routes, nil)
	gateway.Register("shop", router)
	get := func() apigateway.Response {
		return gateway.Handle(apigateway.Request{Method: "GET", Path: "/orders/1"})
	}

	router.Migrate("/orders")
	if resp := get(); resp.Body != "new /orders/1" {
		t.Fatal(resp)
	}

	healthy = false
	for range 2 {
		if resp := get(); resp.Status != http.StatusServiceUnavailable {
			t.Fatal(resp)
		}
	}
	if breaker.State() != circuitbreaker.Open {
		t.Fatalf("breaker %s", breaker.State())
	}
	before := calls
	if resp := get(); resp.Status != http.StatusServiceUnavailable || calls != before {
		t.Fatalf("open breaker called the service (%d -> %d)", before, calls)
	}

	router.Rollback("/orders")
	resp := get()
	if resp.Status != 200 || resp.Body != "legacy /orders/1" || resp.Headers[apigateway.RequestIDHeader] == "" {
		t.Fatal(resp)
	}

	healthy = true
	clock.Advance(time.Second)
	router.Migrate("/orders")
	if resp := get(); resp.Body != "new /orders/1" || breaker.State() != circuitbreaker.Closed {
		t.Fatal(resp, breaker.State())
	}
}
