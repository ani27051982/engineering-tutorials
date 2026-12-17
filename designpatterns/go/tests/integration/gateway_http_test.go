//go:build integration

// Integration tests: gateway http.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"tutorials/designpatterns/microservices/apigateway"
)

// httpService forwards gateway requests to a real HTTP backend, the way a
// production gateway proxies to services on other hosts.
func httpService(client *http.Client, baseURL string) apigateway.Handler {
	return apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		req, err := http.NewRequest(r.Method, baseURL+r.Path, strings.NewReader(r.Body))
		if err != nil {
			return apigateway.Response{}, err
		}
		for k, v := range r.Headers {
			req.Header.Set(k, v)
		}
		resp, err := client.Do(req)
		if err != nil {
			return apigateway.Response{}, err // connection refused etc. -> 503
		}
		defer resp.Body.Close()
		body, err := io.ReadAll(resp.Body)
		if err != nil {
			return apigateway.Response{}, err
		}
		return apigateway.Response{Status: resp.StatusCode, Body: string(body)}, nil
	})
}

// TestGatewayOverRealHTTP starts a backend and the gateway as real localhost
// HTTP servers (net/http/httptest) and talks to the gateway with an HTTP
// client: routing, request-id propagation, 404 and 503 all cross the wire.
func TestGatewayOverRealHTTP(t *testing.T) {
	users := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		// The backend sees the id the gateway assigned.
		fmt.Fprintf(w, "users backend got %s %s id=%s", r.Method, r.URL.Path, r.Header.Get(apigateway.RequestIDHeader))
	}))
	defer users.Close()
	orders := httptest.NewServer(http.NotFoundHandler())
	ordersURL := orders.URL
	orders.Close() // a dead service: connections will be refused

	router := apigateway.NewRouter()
	router.Add("/users", "users")
	router.Add("/orders", "orders")
	gw := apigateway.NewGateway(router, nil)
	client := &http.Client{}
	gw.Register("users", httpService(client, users.URL))
	gw.Register("orders", httpService(client, ordersURL))

	front := httptest.NewServer(gw)
	defer front.Close()

	get := func(path string, header map[string]string) (*http.Response, string) {
		t.Helper()
		req, _ := http.NewRequest(http.MethodGet, front.URL+path, nil)
		for k, v := range header {
			req.Header.Set(k, v)
		}
		resp, err := client.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		body, _ := io.ReadAll(resp.Body)
		return resp, string(body)
	}

	resp, body := get("/users/42", nil)
	if resp.StatusCode != http.StatusOK || body != "users backend got GET /users/42 id=req-1" {
		t.Fatalf("users: %d %q", resp.StatusCode, body)
	}
	if resp.Header.Get(apigateway.RequestIDHeader) != "req-1" {
		t.Fatalf("missing request id header: %v", resp.Header)
	}

	resp, body = get("/users", map[string]string{apigateway.RequestIDHeader: "trace-abc"})
	if !strings.HasSuffix(body, "id=trace-abc") || resp.Header.Get(apigateway.RequestIDHeader) != "trace-abc" {
		t.Fatalf("client id not propagated: %q %v", body, resp.Header)
	}

	if resp, _ = get("/usersx", nil); resp.StatusCode != http.StatusNotFound {
		t.Fatalf("/usersx -> %d", resp.StatusCode)
	}
	if resp, _ = get("/orders/1", nil); resp.StatusCode != http.StatusServiceUnavailable {
		t.Fatalf("dead orders service -> %d", resp.StatusCode)
	}
}
