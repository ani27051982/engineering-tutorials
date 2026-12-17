// Unit tests for apigateway.go in the apigateway package.
//
// Author: Animesh Kumar Dubey

package apigateway_test

import (
	"errors"
	"net/http"
	"reflect"
	"testing"

	"tutorials/designpatterns/microservices/apigateway"
)

func router(t *testing.T, routes ...[2]string) *apigateway.Router {
	t.Helper()
	r := apigateway.NewRouter()
	for _, rt := range routes {
		if err := r.Add(rt[0], rt[1]); err != nil {
			t.Fatal(err)
		}
	}
	return r
}

func TestLongestPrefixOnSegmentBoundary(t *testing.T) {
	r := router(t, [2]string{"/users", "users"}, [2]string{"/users/admin", "admin"})
	cases := map[string]string{
		"/users":         "users",
		"/users/42":      "users",
		"/users/admin":   "admin",
		"/users/admin/x": "admin",
		"/users/adminx":  "users", // segment boundary: not the admin route
		"/usersx":        apigateway.NotFound,
		"/":              apigateway.NotFound,
	}
	for path, want := range cases {
		if got := r.Resolve(path); got != want {
			t.Errorf("Resolve(%q) = %q, want %q", path, got, want)
		}
	}
}

func TestRootIsCatchAll(t *testing.T) {
	r := router(t, [2]string{"/", "web"}, [2]string{"/api", "api"})
	if r.Resolve("/anything/at/all") != "web" || r.Resolve("/api/v1") != "api" || r.Resolve("/") != "web" {
		t.Fatal("catch-all routing broken")
	}
}

func TestAddValidatesAndReplaces(t *testing.T) {
	r := apigateway.NewRouter()
	for _, bad := range []string{"users", "/users/", ""} {
		if err := r.Add(bad, "s"); !errors.Is(err, apigateway.ErrInvalidPrefix) {
			t.Errorf("Add(%q): err = %v", bad, err)
		}
	}
	if err := r.Add("/a", ""); !errors.Is(err, apigateway.ErrEmptyService) {
		t.Errorf("empty service: err = %v", err)
	}
	r.Add("/a", "one")
	r.Add("/a", "two")
	want := []apigateway.Route{{Prefix: "/a", Service: "two"}}
	if got := r.Routes(); !reflect.DeepEqual(got, want) {
		t.Fatalf("Routes = %v", got)
	}
}

func newGateway(t *testing.T) *apigateway.Gateway {
	g := apigateway.NewGateway(router(t, [2]string{"/users", "users"}, [2]string{"/orders", "orders"}, [2]string{"/broken", "broken"}), nil)
	g.Register("users", apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		// Echo the request id the backend received, to prove it was forwarded.
		return apigateway.Response{Body: "user list", Headers: map[string]string{"x-seen-id": r.Headers[apigateway.RequestIDHeader]}}, nil
	}))
	g.Register("orders", apigateway.HandlerFunc(func(apigateway.Request) (apigateway.Response, error) {
		return apigateway.Response{}, errors.New("timeout")
	}))
	return g
}

func TestGatewayForwardsAndAddsRequestID(t *testing.T) {
	g := newGateway(t)
	resp := g.Handle(apigateway.Request{Method: "GET", Path: "/users/1"})
	if resp.Status != http.StatusOK || resp.Body != "user list" {
		t.Fatalf("resp = %+v", resp)
	}
	if resp.Headers[apigateway.RequestIDHeader] != "req-1" || resp.Headers["X-Seen-Id"] != "req-1" {
		t.Fatalf("request id not propagated: %v", resp.Headers)
	}
	second := g.Handle(apigateway.Request{Path: "/users"})
	if second.Headers[apigateway.RequestIDHeader] != "req-2" {
		t.Fatalf("ids not unique: %v", second.Headers)
	}
}

func TestGatewayKeepsClientRequestID(t *testing.T) {
	g := newGateway(t)
	in := map[string]string{"x-request-id": "abc"}
	resp := g.Handle(apigateway.Request{Path: "/users", Headers: in})
	if resp.Headers[apigateway.RequestIDHeader] != "abc" {
		t.Fatalf("headers = %v", resp.Headers)
	}
	if len(in) != 1 {
		t.Fatal("gateway mutated the caller's header map")
	}
}

func TestGatewayErrorStatuses(t *testing.T) {
	g := newGateway(t)
	cases := map[string]int{
		"/nothing": http.StatusNotFound,
		"/broken":  http.StatusBadGateway,
		"/orders":  http.StatusServiceUnavailable,
	}
	for path, want := range cases {
		resp := g.Handle(apigateway.Request{Path: path})
		if resp.Status != want {
			t.Errorf("%s -> %d, want %d (%s)", path, resp.Status, want, resp.Body)
		}
		if resp.Headers[apigateway.RequestIDHeader] == "" {
			t.Errorf("%s: error response lacks request id", path)
		}
	}
}
