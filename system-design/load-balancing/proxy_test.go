// Unit tests for proxy.go in the load-balancing package.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

// fakeTransport answers proxied requests in memory so the proxy can be unit
// tested without opening sockets. status maps host -> status code; a
// missing host behaves like a refused connection.
type fakeTransport struct {
	status map[string]int
	seen   []string
}

func (f *fakeTransport) RoundTrip(r *http.Request) (*http.Response, error) {
	f.seen = append(f.seen, r.URL.Host)
	code, ok := f.status[r.URL.Host]
	if !ok {
		return nil, errors.New("connection refused")
	}
	return &http.Response{
		StatusCode: code,
		Header:     http.Header{},
		Body:       io.NopCloser(strings.NewReader(r.Header.Get("X-Backend"))),
		Request:    r,
	}, nil
}

func mustBackend(t *testing.T, name, u string) *Backend {
	t.Helper()
	b, err := NewHTTPBackend(name, 1, u)
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func do(p http.Handler, remote string) *httptest.ResponseRecorder {
	req := httptest.NewRequest(http.MethodGet, "/hello", nil)
	req.RemoteAddr = remote
	rec := httptest.NewRecorder()
	p.ServeHTTP(rec, req)
	return rec
}

func TestProxyForwardsWithStrategy(t *testing.T) {
	a, b := mustBackend(t, "a", "http://a.test"), mustBackend(t, "b", "http://b.test")
	tr := &fakeTransport{status: map[string]int{"a.test": 200, "b.test": 200}}
	p, err := NewProxy(ProxyConfig{Strategy: NewRoundRobin(a, b), Backends: []*Backend{a, b}, Transport: tr})
	if err != nil {
		t.Fatal(err)
	}
	var got []string
	for i := 0; i < 4; i++ {
		rec := do(p, "10.0.0.1:1234")
		got = append(got, rec.Header().Get("X-Served-By"))
	}
	if !equal(got, []string{"a", "b", "a", "b"}) {
		t.Fatalf("got %v", got)
	}
}

func TestProxyEjectsFailingBackend(t *testing.T) {
	a, b := mustBackend(t, "a", "http://a.test"), mustBackend(t, "b", "http://dead.test")
	tr := &fakeTransport{status: map[string]int{"a.test": 200}}
	clk := newFakeClock()
	p, _ := NewProxy(ProxyConfig{
		Strategy: NewRoundRobin(a, b), Backends: []*Backend{a, b}, Transport: tr,
		Health: NewPassiveHealth(2, time.Minute, clk.now),
	})
	codes := []int{}
	for i := 0; i < 8; i++ {
		codes = append(codes, do(p, "10.0.0.1:1").Code)
	}
	// b fails on requests 2 and 4, is ejected, and then everything is 200.
	want := []int{200, 502, 200, 502, 200, 200, 200, 200}
	for i := range want {
		if codes[i] != want[i] {
			t.Fatalf("codes %v want %v", codes, want)
		}
	}
}

func TestProxyCounts5xxAsFailureButNot4xx(t *testing.T) {
	a := mustBackend(t, "a", "http://a.test")
	tr := &fakeTransport{status: map[string]int{"a.test": 404}}
	h := NewPassiveHealth(1, time.Minute, newFakeClock().now)
	p, _ := NewProxy(ProxyConfig{Strategy: NewRoundRobin(a), Backends: []*Backend{a}, Transport: tr, Health: h})
	do(p, "1.1.1.1:1")
	if !h.Alive(a) {
		t.Fatal("404 must not eject")
	}
	tr.status["a.test"] = 503
	do(p, "1.1.1.1:1")
	if h.Alive(a) {
		t.Fatal("503 should eject with maxFails 1")
	}
	if rec := do(p, "1.1.1.1:1"); rec.Code != http.StatusServiceUnavailable {
		t.Fatalf("all backends ejected: got %d want 503", rec.Code)
	}
}

func TestProxyReleasesActiveCount(t *testing.T) {
	a := mustBackend(t, "a", "http://a.test")
	tr := &fakeTransport{status: map[string]int{"a.test": 200}}
	p, _ := NewProxy(ProxyConfig{Strategy: NewLeastConnections(a), Backends: []*Backend{a}, Transport: tr})
	do(p, "1.1.1.1:1")
	if a.Active() != 0 {
		t.Fatalf("active = %d after the request finished", a.Active())
	}
}

func TestNewProxyValidates(t *testing.T) {
	if _, err := NewProxy(ProxyConfig{}); err == nil {
		t.Fatal("missing strategy accepted")
	}
	if _, err := NewProxy(ProxyConfig{Strategy: NewRoundRobin(), Backends: []*Backend{NewBackend("x", 1)}}); err == nil {
		t.Fatal("backend without URL accepted")
	}
	if _, err := NewHTTPBackend("x", 1, "not a url"); err == nil {
		t.Fatal("bad URL accepted")
	}
}

func TestClientIPStripsPort(t *testing.T) {
	r := httptest.NewRequest(http.MethodGet, "/", nil)
	r.RemoteAddr = "[2001:db8::1]:5555"
	if got := ClientIP(r); got != "2001:db8::1" {
		t.Fatalf("got %q", got)
	}
	r.RemoteAddr = "no-port"
	if got := ClientIP(r); got != "no-port" {
		t.Fatalf("got %q", got)
	}
}
