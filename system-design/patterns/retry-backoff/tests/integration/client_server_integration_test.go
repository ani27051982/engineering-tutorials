//go:build integration

// Integration tests over real localhost HTTP: the retrying client against
// the demo server with injected faults, both sides' /metrics, idempotency
// keys, resets, per-try timeouts, load shedding, the /call endpoint, a
// three-layer chain of HTTP services, hedging and the real-HTTP half of
// the load test. Servers bind port 0.
//
// Author: Animesh Kumar Dubey
package integration

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	retry "tutorials/system-design/patterns/retry-backoff"
	"tutorials/system-design/patterns/retry-backoff/internal/sim"
)

type rig struct {
	reg    *retry.Registry
	srv    *retry.Server
	ts     *httptest.Server
	client *retry.Client
	slept  []time.Duration
	mu     sync.Mutex
}

// newRig starts the server on 127.0.0.1:0 and a client whose Sleep only
// records the waits (no keep-alive, so Go's transport adds no hidden retry).
func newRig(t *testing.T, cfg retry.ServerConfig, attempts int) *rig {
	t.Helper()
	r := &rig{reg: retry.NewRegistry()}
	cfg.Registry = r.reg
	r.srv = retry.NewServer(cfg)
	r.ts = httptest.NewServer(r.srv.Handler())
	t.Cleanup(r.ts.Close)
	r.client = &retry.Client{
		HTTP:    &http.Client{Transport: &http.Transport{DisableKeepAlives: true}},
		Metrics: retry.NewClientMetrics(r.reg, nil),
		Policy: &retry.Policy{MaxAttempts: attempts, Backoff: retry.Capped{Base: 10 * time.Millisecond, Cap: time.Second},
			Sleep: func(_ context.Context, d time.Duration) error {
				r.mu.Lock()
				r.slept = append(r.slept, d)
				r.mu.Unlock()
				return nil
			}},
	}
	return r
}

func (r *rig) do(t *testing.T, method, path, key string) retry.Response {
	t.Helper()
	h := http.Header{}
	if key != "" {
		h.Set(retry.IdempotencyKeyHeader, key)
	}
	var body []byte
	if method == http.MethodPost {
		body = []byte(`{"item":"book"}`)
	}
	resp, _ := r.client.Do(context.Background(), nil, method, r.ts.URL+path, body, h)
	return resp
}

func (r *rig) metrics(t *testing.T) sim.Metrics {
	t.Helper()
	resp, err := http.Get(r.ts.URL + "/metrics")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return sim.ParseMetrics(string(b))
}

func TestRetriesTransient503AndBothSidesCountIt(t *testing.T) {
	r := newRig(t, retry.ServerConfig{}, 4)
	r.srv.Inject(retry.Fault{Mode: "503", Count: 2})
	resp := r.do(t, "GET", "/work", "")
	if resp.Status != 200 || resp.Result.Attempts != 3 {
		t.Fatalf("%+v", resp.Result)
	}
	if len(r.slept) != 2 || r.slept[0] != 10*time.Millisecond || r.slept[1] != 20*time.Millisecond {
		t.Fatalf("backoff %v", r.slept)
	}
	m := r.metrics(t)
	checks := map[string]float64{
		`retry_client_attempts_total{result="503"}`:             2,
		`retry_client_attempts_total{result="200"}`:             1,
		`retry_client_retries_total{reason="status_503"}`:       2,
		`retry_client_requests_total{outcome="ok"}`:             1,
		`retry_server_requests_total{route="/work",code="503"}`: 2,
		`retry_server_requests_total{route="/work",code="200"}`: 1,
		`retry_server_retried_requests_total{route="/work"}`:    2,
		`retry_client_request_duration_seconds_count`:           1,
	}
	for series, want := range checks {
		if m[series] != want {
			t.Fatalf("%s = %v, want %v", series, m[series], want)
		}
	}
}

func TestRetryAfterIsHonouredOverHTTP(t *testing.T) {
	r := newRig(t, retry.ServerConfig{}, 3)
	r.srv.Inject(retry.Fault{Mode: "429", Count: 1, RetryAfter: 3})
	if resp := r.do(t, "GET", "/work", ""); resp.Status != 200 || len(r.slept) != 1 || r.slept[0] != 3*time.Second {
		t.Fatalf("status %d slept %v", resp.Status, r.slept)
	}
}

func TestPostWithoutKeyIsNotRetriedAndWithKeyIsExactlyOnce(t *testing.T) {
	r := newRig(t, retry.ServerConfig{}, 3)
	r.srv.Inject(retry.Fault{Mode: "after-commit", Count: 1})
	resp := r.do(t, "POST", "/orders", "")
	if resp.Status != 503 || resp.Result.Attempts != 1 || r.srv.Orders() != 1 {
		t.Fatalf("no key: status %d, attempts %d, orders %d", resp.Status, resp.Result.Attempts, r.srv.Orders())
	}
	r.srv.Inject(retry.Fault{Mode: "after-commit", Count: 1})
	resp = r.do(t, "POST", "/orders", "order-7")
	if resp.Status != 201 || resp.Result.Attempts != 2 || r.srv.Orders() != 2 {
		t.Fatalf("with key: status %d, attempts %d, orders %d", resp.Status, resp.Result.Attempts, r.srv.Orders())
	}
	if m := r.metrics(t); m[`retry_server_idempotent_replays_total{route="/orders"}`] != 1 || m[`retry_server_side_effects_total{route="/orders"}`] != 2 {
		t.Fatalf("replays/side effects wrong")
	}
}

func TestConnectionResetIsRetriedForGetOnly(t *testing.T) {
	r := newRig(t, retry.ServerConfig{}, 3)
	r.srv.Inject(retry.Fault{Mode: "reset", Count: 1})
	if resp := r.do(t, "GET", "/work", ""); resp.Status != 200 || resp.Result.Verdicts[0].Reason != "connection_reset" {
		t.Fatalf("%+v", resp.Result.Verdicts)
	}
	r.srv.Inject(retry.Fault{Mode: "reset", Count: 1})
	resp := r.do(t, "POST", "/orders", "")
	if resp.Result.Attempts != 1 || resp.Result.StopReason != "not_idempotent" {
		t.Fatalf("%+v", resp.Result)
	}
}

func TestGoTransportSilentlyRetriesAResetOnAReusedConnection(t *testing.T) {
	// net/http's Transport retries a replayable request (a GET, or one with
	// an Idempotency-Key header) by itself when a reused keep-alive
	// connection is closed before any response byte. The client counts one
	// attempt; the server saw two requests. A hidden retry layer.
	reg := retry.NewRegistry()
	srv := retry.NewServer(retry.ServerConfig{Registry: reg})
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()
	c := &retry.Client{HTTP: &http.Client{Transport: &http.Transport{}}, Metrics: retry.NewClientMetrics(reg, nil),
		Policy: &retry.Policy{MaxAttempts: 3, Sleep: retry.NoSleep}}
	c.Do(context.Background(), nil, "GET", ts.URL+"/work", nil, http.Header{}) // warms a keep-alive connection
	srv.Inject(retry.Fault{Mode: "reset", Count: 1})
	resp, err := c.Do(context.Background(), nil, "GET", ts.URL+"/work", nil, http.Header{})
	if err != nil || resp.Status != 200 || resp.Result.Attempts != 1 {
		t.Fatalf("%v %+v", err, resp.Result)
	}
	if got := srv.Metrics.Requests.Total(); got != 3 {
		t.Fatalf("server saw %v requests, want 3 (1 warm-up, 1 reset, 1 hidden retry)", got)
	}
}

func TestPerTryTimeoutRetriesAHungServer(t *testing.T) {
	r := newRig(t, retry.ServerConfig{}, 3)
	r.client.Policy.PerTryTimeout = 100 * time.Millisecond
	r.srv.Inject(retry.Fault{Mode: "slow", Count: 1, Delay: 5 * time.Second})
	start := time.Now()
	resp := r.do(t, "GET", "/work", "")
	if resp.Status != 200 || resp.Result.Verdicts[0].Reason != "per_try_timeout" {
		t.Fatalf("%+v", resp.Result.Verdicts)
	}
	if time.Since(start) > 3*time.Second {
		t.Fatal("the hung attempt was not cut short")
	}
}

func TestOverallDeadlineStopsRetries(t *testing.T) {
	r := newRig(t, retry.ServerConfig{}, 100)
	r.client.Policy.Sleep = nil // real waits
	r.client.Policy.Backoff = retry.Fixed{D: 20 * time.Millisecond}
	r.srv.Inject(retry.Fault{Mode: "503"})
	ctx, cancel := context.WithTimeout(context.Background(), 150*time.Millisecond)
	defer cancel()
	resp, _ := r.client.Do(ctx, nil, "GET", r.ts.URL+"/work", nil, http.Header{})
	if resp.Result.StopReason != retry.StopDeadline || resp.Result.Attempts > 10 {
		t.Fatalf("%+v", resp.Result)
	}
}

func TestLoadSheddingAnswers503WithRetryAfter(t *testing.T) {
	r := newRig(t, retry.ServerConfig{Capacity: 1}, 1)
	r.srv.Inject(retry.Fault{Mode: "slow", Delay: 300 * time.Millisecond})
	var wg sync.WaitGroup
	var shed atomic.Int32
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			resp, err := http.Get(r.ts.URL + "/work")
			if err != nil {
				return
			}
			resp.Body.Close()
			if resp.StatusCode == 503 && resp.Header.Get("Retry-After") == "1" {
				shed.Add(1)
			}
		}()
	}
	wg.Wait()
	if shed.Load() == 0 {
		t.Fatal("no request was shed above capacity 1")
	}
}

func TestCallEndpointReportsEveryAttempt(t *testing.T) {
	reg := retry.NewRegistry()
	front := &retry.Client{HTTP: &http.Client{Transport: &http.Transport{DisableKeepAlives: true}},
		Metrics: retry.NewClientMetrics(reg, nil), Policy: &retry.Policy{Rand: retry.NewRand(1)}}
	srv := retry.NewServer(retry.ServerConfig{Registry: reg, Front: front})
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()
	srv.SetFrontTarget(ts.URL)
	srv.Inject(retry.Fault{Mode: "503", Count: 2})
	resp, err := http.Get(ts.URL + "/call?policy=capped&attempts=4&base_ms=1&cap_ms=5")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var out struct {
		Attempts int       `json:"attempts"`
		Delays   []float64 `json:"delays_ms"`
		Outcome  string    `json:"outcome"`
		Verdicts []string  `json:"verdicts"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&out); err != nil {
		t.Fatal(err)
	}
	if resp.StatusCode != 200 || out.Attempts != 3 || out.Outcome != "ok" || len(out.Delays) != 2 || out.Delays[0] != 1 || out.Delays[1] != 2 {
		t.Fatalf("%d %+v", resp.StatusCode, out)
	}
	bad, _ := http.Get(ts.URL + "/call?policy=nope")
	bad.Body.Close()
	if bad.StatusCode != 400 {
		t.Fatal("unknown policy accepted")
	}
}

// chain puts three HTTP services in front of a bottom service that always
// answers 503 and returns how many calls reached the bottom.
func chain(t *testing.T, attempts [3]int, pushback bool) float64 {
	bottom := retry.NewServer(retry.ServerConfig{})
	bottom.Inject(retry.Fault{Mode: "503"})
	ts := httptest.NewServer(bottom.Handler())
	t.Cleanup(ts.Close)
	url := ts.URL + "/work"
	for i := 2; i >= 0; i-- {
		c := &retry.Client{HTTP: &http.Client{Transport: &http.Transport{DisableKeepAlives: true}},
			Policy: &retry.Policy{MaxAttempts: attempts[i], Sleep: retry.NoSleep}}
		layer := httptest.NewServer(retry.LayerHandler(c, url, pushback))
		t.Cleanup(layer.Close)
		url = layer.URL + "/"
	}
	resp, err := http.Get(url)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != 503 {
		t.Fatalf("status %d", resp.StatusCode)
	}
	return bottom.Metrics.Requests.Total()
}

func TestThreeHTTPLayersAmplify27xAndTheFixes(t *testing.T) {
	if got := chain(t, [3]int{3, 3, 3}, false); got != 27 {
		t.Fatalf("every layer retrying: %v calls at the bottom, want 27", got)
	}
	if got := chain(t, [3]int{3, 1, 1}, false); got != 3 {
		t.Fatalf("retry at the top only: %v", got)
	}
	if got := chain(t, [3]int{3, 3, 3}, true); got != 3 {
		t.Fatalf("push-back: %v", got)
	}
}

func TestHedgeOverHTTPBeatsASlowReplica(t *testing.T) {
	slow := retry.NewServer(retry.ServerConfig{})
	slow.Inject(retry.Fault{Mode: "slow", Delay: 2 * time.Second})
	fast := retry.NewServer(retry.ServerConfig{})
	sts, fts := httptest.NewServer(slow.Handler()), httptest.NewServer(fast.Handler())
	defer sts.Close()
	defer fts.Close()
	h := &retry.Hedger{MinDelay: 30 * time.Millisecond}
	start := time.Now()
	code, res, err := retry.Do(context.Background(), h, nil, func(ctx context.Context, which int) (int, error) {
		url := sts.URL
		if which == 2 {
			url = fts.URL
		}
		req, _ := http.NewRequestWithContext(ctx, "GET", url+"/work", nil)
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			return 0, err
		}
		resp.Body.Close()
		return resp.StatusCode, nil
	})
	if err != nil || code != 200 || res.Winner != 2 || time.Since(start) > time.Second {
		t.Fatalf("%v %d %+v %v", err, code, res, time.Since(start))
	}
}

func TestRealHTTPLoadRun(t *testing.T) {
	res, err := sim.RunHTTP(8, 1000)
	if err != nil {
		t.Fatal(err)
	}
	if err := res.Check(); err != nil {
		t.Fatal(err)
	}
}
