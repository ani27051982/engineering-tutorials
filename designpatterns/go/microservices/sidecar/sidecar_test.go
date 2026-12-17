// Unit tests for sidecar.go in the sidecar package.
//
// Author: Animesh Kumar Dubey

package sidecar_test

import (
	"errors"
	"slices"
	"testing"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/sidecar"
)

// scripted answers the given statuses in order (repeating the last) and
// records every request it saw.
type scripted struct {
	statuses []int
	seen     []apigateway.Request
}

func (s *scripted) Handle(r apigateway.Request) (apigateway.Response, error) {
	s.seen = append(s.seen, r)
	status := s.statuses[min(len(s.seen)-1, len(s.statuses)-1)]
	return apigateway.Response{Status: status, Body: "orders"}, nil
}

func get(path string) apigateway.Request { return apigateway.Request{Method: "GET", Path: path} }

func TestAddsBearerTokenAndRequestID(t *testing.T) {
	app := &scripted{statuses: []int{200}}
	s := sidecar.New(app, sidecar.SidecarConfig{AuthToken: "s3cret"}, nil)
	resp, err := s.Handle(apigateway.Request{Path: "/orders"})
	if err != nil {
		t.Fatal(err)
	}
	h := app.seen[0].Headers
	if h[sidecar.AuthorizationHeader] != "Bearer s3cret" || h[apigateway.RequestIDHeader] != "req-1" || app.seen[0].Method != "GET" {
		t.Fatalf("forwarded %+v", app.seen[0])
	}
	if resp.Status != 200 || resp.Headers[apigateway.RequestIDHeader] != "req-1" || resp.Body != "orders" {
		t.Fatalf("resp = %+v", resp)
	}
}

func TestPlatformTokenReplacesClientAuthorization(t *testing.T) {
	app := &scripted{statuses: []int{200}}
	s := sidecar.New(app, sidecar.SidecarConfig{AuthToken: "platform"}, nil)
	s.Handle(apigateway.Request{Path: "/", Headers: map[string]string{"authorization": "Bearer forged"}})
	h := app.seen[0].Headers
	if _, dup := h["authorization"]; dup || h["Authorization"] != "Bearer platform" {
		t.Fatalf("headers = %v", h)
	}
}

func TestEmptyTokenPassesHeadersThrough(t *testing.T) {
	app := &scripted{statuses: []int{200}}
	sidecar.New(app, sidecar.SidecarConfig{}, nil).
		Handle(apigateway.Request{Path: "/", Headers: map[string]string{"Authorization": "Bearer user", "Accept": "text/plain"}})
	h := app.seen[0].Headers
	if h["Authorization"] != "Bearer user" || h["Accept"] != "text/plain" {
		t.Fatalf("headers = %v", h)
	}
}

func TestInjectedIDsOnlyWhenTheClientSentNone(t *testing.T) {
	app := &scripted{statuses: []int{200}}
	n := 0
	s := sidecar.New(app, sidecar.SidecarConfig{}, func() string { n++; return "id-" + string(rune('0'+n)) })
	s.Handle(apigateway.Request{Path: "/", Headers: map[string]string{apigateway.RequestIDHeader: "trace-7"}})
	s.Handle(apigateway.Request{Path: "/", Headers: map[string]string{apigateway.RequestIDHeader: ""}})
	s.Handle(get("/"))
	var ids []string
	for _, r := range app.seen {
		ids = append(ids, r.Headers[apigateway.RequestIDHeader])
	}
	if !slices.Equal(ids, []string{"trace-7", "id-1", "id-2"}) {
		t.Fatalf("ids = %v", ids)
	}
}

func TestFailedGetIsRetriedExactlyOnce(t *testing.T) {
	app := &scripted{statuses: []int{500, 502, 200}}
	s := sidecar.New(app, sidecar.SidecarConfig{RetryIdempotent: true}, nil)
	resp, _ := s.Handle(get("/orders"))
	if resp.Status != 502 || len(app.seen) != 2 {
		t.Fatalf("status %d after %d calls", resp.Status, len(app.seen))
	}
	if !slices.Equal(s.Log(), []string{"req-1 GET /orders -> 502 attempts=2"}) {
		t.Fatalf("log = %v", s.Log())
	}
}

func TestClientErrorsAreNotRetried(t *testing.T) {
	app := &scripted{statuses: []int{404}}
	s := sidecar.New(app, sidecar.SidecarConfig{RetryIdempotent: true}, nil)
	s.Handle(get("/orders/9"))
	if len(app.seen) != 1 || s.Metrics()[0].Errors != 0 {
		t.Fatalf("calls = %d, metrics = %+v", len(app.seen), s.Metrics())
	}
}

func TestRetryCanBeSwitchedOff(t *testing.T) {
	app := &scripted{statuses: []int{503, 200}}
	resp, _ := sidecar.New(app, sidecar.SidecarConfig{}, nil).Handle(get("/"))
	if resp.Status != 503 || len(app.seen) != 1 {
		t.Fatalf("status %d after %d calls", resp.Status, len(app.seen))
	}
}

func TestAppErrorBecomes502AndGetIsRetried(t *testing.T) {
	calls := 0
	flaky := apigateway.HandlerFunc(func(apigateway.Request) (apigateway.Response, error) {
		calls++
		if calls == 1 {
			return apigateway.Response{}, errors.New("connection reset")
		}
		return apigateway.Response{Status: 200, Body: "second time lucky"}, nil
	})
	if resp, _ := sidecar.New(flaky, sidecar.SidecarConfig{RetryIdempotent: true}, nil).Handle(get("/")); resp.Body != "second time lucky" {
		t.Fatalf("resp = %+v", resp)
	}
	broken := apigateway.HandlerFunc(func(apigateway.Request) (apigateway.Response, error) {
		return apigateway.Response{}, errors.New("boom")
	})
	resp, err := sidecar.New(broken, sidecar.SidecarConfig{}, nil).Handle(apigateway.Request{Method: "DELETE", Path: "/x"})
	if err != nil || resp.Status != 502 || resp.Body != "app error: boom" {
		t.Fatalf("resp = %+v, err = %v", resp, err)
	}
}

func TestMetricsPerRouteSorted(t *testing.T) {
	app := apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		if r.Path == "/b" {
			return apigateway.Response{Status: 500}, nil
		}
		return apigateway.Response{Status: 200}, nil
	})
	s := sidecar.New(app, sidecar.SidecarConfig{}, nil)
	s.Handle(get("/b"))
	s.Handle(get("/a"))
	s.Handle(apigateway.Request{Method: "POST", Path: "/a"})
	s.Handle(get("/b"))
	want := []sidecar.RouteMetrics{{"GET /a", 1, 0}, {"GET /b", 2, 2}, {"POST /a", 1, 0}}
	if got := s.Metrics(); !slices.Equal(got, want) {
		t.Fatalf("metrics = %+v", got)
	}
}

func TestReconfigureChangesConcernsNotTheApp(t *testing.T) {
	app := &scripted{statuses: []int{200}}
	s := sidecar.New(app, sidecar.SidecarConfig{AuthToken: "old"}, nil)
	s.Handle(get("/"))
	next := sidecar.SidecarConfig{AuthToken: "rotated"}
	s.Reconfigure(next)
	if s.Config() != next {
		t.Fatalf("config = %+v", s.Config())
	}
	s.Handle(get("/"))
	if app.seen[0].Headers["Authorization"] != "Bearer old" || app.seen[1].Headers["Authorization"] != "Bearer rotated" {
		t.Fatal("token not rotated")
	}
}

func TestLogAndMetricsAreCopies(t *testing.T) {
	s := sidecar.New(&scripted{statuses: []int{200}}, sidecar.SidecarConfig{}, nil)
	s.Handle(get("/"))
	s.Log()[0] = "forged"
	s.Metrics()[0].Count = 99
	if s.Log()[0] == "forged" || s.Metrics()[0].Count != 1 {
		t.Fatal("internal state leaked")
	}
}
