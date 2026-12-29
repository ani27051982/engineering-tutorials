//go:build integration

// Package integration runs the gateway over real localhost HTTP: the three
// fake services and the gateway each on a port chosen by the OS. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bufio"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	gw "tutorials/system-design/patterns/api-gateway"
	"tutorials/system-design/patterns/api-gateway/internal/services"
	"tutorials/system-design/patterns/api-gateway/internal/sim"
)

type stack struct {
	g      *gw.Gateway
	svc    *services.Set
	keys   *gw.KeyRing
	front  *httptest.Server
	client *http.Client
}

func newStack(t *testing.T, edit func(*gw.Options, *gw.Config)) *stack {
	t.Helper()
	s := &stack{svc: services.NewSet()}
	urls, stop := s.svc.Servers()
	t.Cleanup(stop)
	s.keys = gw.NewKeyRing(nil)
	_ = s.keys.Rotate("k1", []byte("integration-secret-1"), 0)
	cfg := gw.DemoConfig(urls["users"], urls["orders"], urls["catalog"])
	opts := gw.Options{Instance: "gw-it", Keys: s.keys, Limiter: gw.NewLocalLimiter(gw.Limits{Rate: 1e5, Burst: 1e5}),
		Cache: gw.NewResponseCache(1000, 64<<10, nil), AdminToken: "it-admin"}
	if edit != nil {
		edit(&opts, &cfg)
	}
	g, err := gw.New(cfg, opts)
	if err != nil {
		t.Fatal(err)
	}
	s.g = g
	s.front = httptest.NewServer(g.Handler())
	t.Cleanup(s.front.Close)
	s.client = &http.Client{Transport: &http.Transport{Proxy: nil, MaxIdleConnsPerHost: 32}, Timeout: 10 * time.Second}
	return s
}

func (s *stack) token(t *testing.T, sub string) string {
	tok, err := s.keys.Sign(gw.Claims{Subject: sub, Expiry: time.Now().Add(time.Hour).Unix()})
	if err != nil {
		t.Fatal(err)
	}
	return tok
}

func (s *stack) get(t *testing.T, path, token string, hdr ...string) (*http.Response, string) {
	t.Helper()
	req, _ := http.NewRequest("GET", s.front.URL+path, nil)
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	for i := 0; i+1 < len(hdr); i += 2 {
		req.Header.Set(hdr[i], hdr[i+1])
	}
	resp, err := s.client.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	return resp, string(body)
}

func TestEndToEndOverLoopback(t *testing.T) {
	s := newStack(t, nil)
	resp, body := s.get(t, "/api/v1/users/7", s.token(t, "alice"), "X-Request-Id", "it-trace-1")
	if resp.StatusCode != 200 || !strings.Contains(body, `"id":"7"`) {
		t.Fatalf("%d %s", resp.StatusCode, body)
	}
	if resp.Header.Get("X-Request-Id") != "it-trace-1" || resp.Header.Get("X-Seen-Request-Id") != "it-trace-1" {
		t.Fatal("request id not propagated over real HTTP")
	}
	seen := s.svc.Users.LastHeaders()
	if seen.Get("X-Client-Id") != "alice" || seen.Get("X-Forwarded-For") == "" || seen.Get("Authorization") != "" {
		t.Fatalf("upstream headers %v", seen)
	}
	if resp, _ := s.get(t, "/api/v1/users/7", ""); resp.StatusCode != 401 {
		t.Fatalf("no token: %d", resp.StatusCode)
	}
	resp, body = s.get(t, "/health", "")
	if resp.StatusCode != 200 || !strings.Contains(body, `"routes_version":1`) {
		t.Fatalf("health %s", body)
	}
	_, metrics := s.get(t, "/metrics", "")
	for _, want := range []string{`gateway_requests_total{route="users-v1",code="200"} 1`, `gateway_requests_total{route="users-v1",code="401"} 1`} {
		if !strings.Contains(metrics, want) {
			t.Errorf("metrics missing %q", want)
		}
	}
}

func TestConnectionPoolingReusesUpstreamConnections(t *testing.T) {
	run := func(transport func() http.RoundTripper) (newConns, reused float64) {
		s := newStack(t, func(o *gw.Options, _ *gw.Config) {
			o.Cache = nil
			o.NewTransport = func(gw.UpstreamSpec) http.RoundTripper { return transport() }
		})
		tok := s.token(t, "alice")
		for i := 0; i < 50; i++ {
			if resp, body := s.get(t, "/api/v1/orders?user=1", tok); resp.StatusCode != 200 {
				t.Fatalf("%d %s", resp.StatusCode, body)
			}
		}
		_, m := s.get(t, "/metrics", "")
		return sim.SumMetric(m, `gateway_upstream_connections_total{upstream="orders",reused="false"}`),
			sim.SumMetric(m, `gateway_upstream_connections_total{upstream="orders",reused="true"}`)
	}
	n, r := run(func() http.RoundTripper { return gw.NewPooledTransport(16) })
	if n != 1 || r != 49 {
		t.Fatalf("pooled: %v new, %v reused; want 1 and 49", n, r)
	}
	n, r = run(func() http.RoundTripper { return &http.Transport{Proxy: nil, DisableKeepAlives: true} })
	if n != 50 || r != 0 {
		t.Fatalf("no keep-alive: %v new, %v reused; want 50 and 0", n, r)
	}
}

func TestHotReloadUnderLoadDropsNothing(t *testing.T) {
	s := newStack(t, nil)
	var wg sync.WaitGroup
	errs := make(chan string, 1000)
	stop := make(chan struct{})
	for c := 0; c < 8; c++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := 0; i < 100; i++ {
				resp, err := s.client.Get(s.front.URL + "/api/v1/catalog/sku-" + string(rune('0'+i%10)))
				if err != nil {
					errs <- err.Error()
					continue
				}
				io.Copy(io.Discard, resp.Body)
				resp.Body.Close()
				if resp.StatusCode != 200 {
					errs <- resp.Status
				}
			}
		}()
	}
	go func() {
		for v := 2; v < 40; v++ {
			select {
			case <-stop:
				return
			default:
			}
			cfg := s.g.Table().Config
			cfg.Version = v
			body, _ := json.Marshal(cfg)
			req, _ := http.NewRequest("PUT", s.front.URL+"/admin/routes", strings.NewReader(string(body)))
			req.Header.Set("X-Admin-Token", "it-admin")
			if resp, err := s.client.Do(req); err == nil {
				resp.Body.Close()
			}
			time.Sleep(2 * time.Millisecond)
		}
	}()
	wg.Wait()
	close(stop)
	close(errs)
	for e := range errs {
		t.Errorf("request failed during reloads: %s", e)
	}
	if s.g.Table().Version < 2 {
		t.Fatal("no reload happened")
	}
}

func TestSlowUpstreamIsIsolated(t *testing.T) {
	s := newStack(t, func(o *gw.Options, c *gw.Config) {
		o.Cache = nil
		o.Breaker = gw.BreakerConfig{ConsecutiveFailures: 3, Window: 20, MinCalls: 10, FailureRatio: 0.5, OpenFor: time.Minute, HalfOpenProbes: 1}
		for i := range c.Routes {
			if c.Routes[i].Name == "orders" {
				c.Routes[i].TimeoutMs, c.Routes[i].TryTimeoutMs, c.Routes[i].Retries = 300, 100, 2
			}
		}
	})
	tok := s.token(t, "alice")
	s.svc.Orders.Faults.SetHang(true)
	resp, _ := s.get(t, "/api/v1/orders?user=1", tok)
	if resp.StatusCode != 504 {
		t.Fatalf("hanging orders: %d", resp.StatusCode)
	}
	// Three timed-out attempts opened the breaker: the next call fails fast.
	calls := s.svc.Orders.Calls.Load()
	resp, _ = s.get(t, "/api/v1/orders?user=1", tok)
	if resp.StatusCode != 503 || resp.Header.Get("X-Gateway-Error") != "breaker_open" || s.svc.Orders.Calls.Load() != calls {
		t.Fatalf("expected a 503 breaker_open without a call to orders, got %d %q after %d calls", resp.StatusCode, resp.Header.Get("X-Gateway-Error"), s.svc.Orders.Calls.Load()-calls)
	}
	// The healthy route is untouched.
	if resp, _ := s.get(t, "/api/v1/users/1", tok); resp.StatusCode != 200 {
		t.Fatalf("users: %d", resp.StatusCode)
	}
	// The profile page still renders, without orders.
	resp, body := s.get(t, "/api/v1/profile/1", tok)
	if resp.StatusCode != 200 || resp.Header.Get("X-Partial") != "true" || !strings.Contains(body, `"orders":"breaker_open"`) {
		t.Fatalf("profile: %d %s", resp.StatusCode, body)
	}
}

func TestChunkedBodyOverLimitIs413(t *testing.T) {
	s := newStack(t, nil)
	pr, pw := io.Pipe()
	go func() {
		for i := 0; i < 10; i++ {
			pw.Write([]byte(strings.Repeat("x", 1024)))
		}
		pw.Close()
	}()
	req, _ := http.NewRequest("PUT", s.front.URL+"/api/v1/users/1", pr) // no Content-Length: chunked
	req.Header.Set("Authorization", "Bearer "+s.token(t, "alice"))
	resp, err := s.client.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != 413 || s.svc.Users.Calls.Load() != 0 {
		t.Fatalf("code %d, upstream calls %d", resp.StatusCode, s.svc.Users.Calls.Load())
	}
}

func TestRealLoadRunIsCorrect(t *testing.T) {
	res, err := sim.RunHTTP(8, 800)
	if err != nil {
		t.Fatal(err)
	}
	if err := res.Check(); err != nil {
		t.Fatal(err)
	}
}

// sendRaw writes one request byte for byte (net/http's client would clean the
// path) and reads the answer.
func sendRaw(t *testing.T, s *stack, request string) (int, http.Header) {
	t.Helper()
	conn, err := net.Dial("tcp", s.front.Listener.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(20 * time.Second))
	if _, err := io.WriteString(conn, request); err != nil {
		t.Fatal(err)
	}
	resp, err := http.ReadResponse(bufio.NewReader(conn), nil)
	if err != nil {
		t.Fatalf("%q: %v", strings.SplitN(request, "\r\n", 2)[0], err)
	}
	defer resp.Body.Close()
	_, _ = io.Copy(io.Discard, resp.Body)
	return resp.StatusCode, resp.Header
}

// strictUpstream points every route at a service of the test's own.
func strictUpstream(t *testing.T, h http.HandlerFunc) func(*gw.Options, *gw.Config) {
	t.Helper()
	up := httptest.NewServer(h)
	t.Cleanup(func() { up.CloseClientConnections(); up.Close() })
	return func(_ *gw.Options, c *gw.Config) {
		for i := range c.Upstreams {
			c.Upstreams[i].URL = up.URL
		}
	}
}

func TestPublicRouteCannotReachAnotherPath(t *testing.T) {
	var mu sync.Mutex
	var seen []string
	s := newStack(t, strictUpstream(t, func(_ http.ResponseWriter, r *http.Request) {
		mu.Lock()
		seen = append(seen, r.RequestURI)
		mu.Unlock()
	}))
	for _, target := range []string{"/api/v1/catalog/../../admin", "/api/v1/catalog/%2e%2e/users/7", "/api/v1/catalog/..%2fusers%2f7", "/api/v1/catalog/a%2Fb",
		"/api/v1/catalog/..%5cusers", "/api/v1/catalog//users", "//api/v1/catalog/1", "/api/v1/catalog/..;/users"} {
		code, hdr := sendRaw(t, s, "GET "+target+" HTTP/1.1\r\nHost: x\r\n\r\n")
		if code != 400 || hdr.Get("X-Gateway-Error") != "bad_path" {
			t.Errorf("%s: %d %q", target, code, hdr.Get("X-Gateway-Error"))
		}
	}
	if code, _ := sendRaw(t, s, "GET /api/v1/catalog/a%20b HTTP/1.1\r\nHost: x\r\n\r\n"); code != 200 {
		t.Errorf("ordinary path: %d", code)
	}
	if got := strings.Join(seen, " "); got != "/items/a%20b" {
		t.Errorf("the service saw %q", got)
	}
}

func TestClientThatNeverSendsItsBodyIsLetGo(t *testing.T) {
	s := newStack(t, func(o *gw.Options, _ *gw.Config) { o.BodyTimeout = 100 * time.Millisecond })
	for target, want := range map[string]int{
		"/api/v1/catalog/sku-1": 408, // public: no token needed to try it
		"/api/v1/users/7":       401, // refused without looking at the body
		"/nope":                 404,
		"/health":               200,
	} {
		code, _ := sendRaw(t, s, "GET "+target+" HTTP/1.1\r\nHost: x\r\nContent-Length: 10\r\n\r\n")
		if code != want {
			t.Errorf("%s: %d, want %d", target, code, want)
		}
	}
	if n := s.svc.Catalog.Calls.Load(); n != 0 {
		t.Errorf("%d upstream calls for a request that never arrived whole", n)
	}
}

// The deadline for the request body must not end a slow answer.
func TestBodyTimeoutDoesNotCutTheAnswer(t *testing.T) {
	s := newStack(t, func(o *gw.Options, c *gw.Config) {
		o.BodyTimeout = time.Second
		c.Routes[0].TimeoutMs, c.Routes[0].TryTimeoutMs = 15_000, 15_000
	})
	s.svc.Users.Faults.SetDelay(1500 * time.Millisecond)
	req, _ := http.NewRequest("PUT", s.front.URL+"/api/v1/users/7", strings.NewReader(`{"name":"Seven"}`))
	req.Header.Set("Authorization", "Bearer "+s.token(t, "alice"))
	resp, err := s.client.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != 200 {
		t.Fatalf("answer after 1.5 s: %d", resp.StatusCode)
	}
}

func TestUpstreamThatStallsInTheMiddleOpensTheBreaker(t *testing.T) {
	point := strictUpstream(t, func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Length", "100")
		_, _ = w.Write([]byte("partial"))
		w.(http.Flusher).Flush()
		<-r.Context().Done()
	})
	s := newStack(t, func(o *gw.Options, c *gw.Config) {
		point(o, c)
		o.Breaker = gw.BreakerConfig{ConsecutiveFailures: 3, Window: 20, MinCalls: 10, FailureRatio: 0.5, OpenFor: time.Minute, HalfOpenProbes: 1}
		for i := range c.Routes {
			c.Routes[i].TryTimeoutMs, c.Routes[i].Retries = 500, 0
		}
	})
	for i := 0; i < 3; i++ {
		resp, err := s.client.Get(s.front.URL + "/api/v1/catalog/sku-1")
		if err == nil {
			_, err = io.ReadAll(resp.Body)
			resp.Body.Close()
		}
		if err == nil {
			t.Fatal("the client cannot tell that its answer is incomplete")
		}
	}
	if st := s.g.Upstream("catalog").Breaker.State(); st != gw.Open {
		t.Errorf("breaker %v after three stalled answers", st)
	}
	if n := s.g.M.UpstreamAttempts.Value("catalog", "timeout"); n != 3 {
		t.Errorf("attempts counted as timeout: %v", n)
	}
	if n := s.g.Upstream("catalog").Bulkhead.InUse(); n != 0 {
		t.Errorf("%d bulkhead slots still taken", n)
	}
}

func TestProtocolUpgradeIsNotPassedOn(t *testing.T) {
	s := newStack(t, strictUpstream(t, func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Upgrade") == "" {
			return
		}
		w.Header().Set("Connection", "Upgrade")
		w.Header().Set("Upgrade", "websocket")
		w.WriteHeader(http.StatusSwitchingProtocols)
	}))
	code, _ := sendRaw(t, s, "GET /api/v1/catalog/1 HTTP/1.1\r\nHost: x\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n")
	if n := s.g.Upstream("catalog").Bulkhead.InUse(); code != 200 || n != 0 {
		t.Fatalf("%d, and %d bulkhead slots are gone for good", code, n)
	}
}
