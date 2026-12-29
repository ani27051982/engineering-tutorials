//go:build regression

// Named bug regressions for the reverse proxy: answers and uploads that
// break off, impatient clients, slow readers, odd paths, request ids, and
// what a fleet of proxies does at the same moment.
//
// Author: Animesh Kumar Dubey
package regression

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	lb "tutorials/system-design/load-balancing"
	"tutorials/system-design/load-balancing/internal/sim"
)

func httpBackend(t *testing.T, name string, h http.HandlerFunc) *lb.Backend {
	t.Helper()
	srv := httptest.NewUnstartedServer(h)
	srv.Config.ErrorLog = log.New(io.Discard, "", 0)
	srv.Start()
	t.Cleanup(func() { srv.CloseClientConnections(); srv.Close() })
	b, err := lb.NewHTTPBackend(name, 1, srv.URL)
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func frontFor(t *testing.T, cfg lb.ProxyConfig) *httptest.Server {
	t.Helper()
	p, err := lb.NewProxy(cfg)
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewUnstartedServer(p.Handler())
	srv.Config.ErrorLog = log.New(io.Discard, "", 0)
	srv.Start()
	t.Cleanup(func() { srv.CloseClientConnections(); srv.Close() })
	return srv
}

// eventually waits for a condition that another goroutine is about to make true.
func eventually(t *testing.T, what string, ok func() bool) {
	t.Helper()
	for deadline := time.Now().Add(30 * time.Second); !ok(); time.Sleep(time.Millisecond) {
		if time.Now().After(deadline) {
			t.Fatalf("still waiting for: %s", what)
		}
	}
}

// rawRequest sends text over a new connection and returns the answer.
func rawRequest(t *testing.T, srv *httptest.Server, text string) (*http.Response, string) {
	t.Helper()
	c, err := net.Dial("tcp", srv.Listener.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(10 * time.Second))
	fmt.Fprint(c, text)
	resp, err := http.ReadResponse(bufio.NewReader(c), nil)
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	return resp, string(body)
}

// Bug: when a client left in the middle of a download, ReverseProxy ended
// the request with a panic that skipped Release and the metrics. The backend
// looked busy for ever: least connections avoided it, and a drain never saw
// it idle.
func TestRegression_ClientLeavingMidDownloadReleasesTheBackend(t *testing.T) {
	a := httpBackend(t, "a", func(w http.ResponseWriter, r *http.Request) {
		buf := make([]byte, 64<<10)
		for r.Context().Err() == nil { // an endless download
			if _, err := w.Write(buf); err != nil {
				return
			}
		}
	})
	pool := lb.NewPool(lb.PoolConfig{}, nil, a)
	m := lb.NewProxyMetrics()
	srv := frontFor(t, lb.ProxyConfig{Strategy: lb.NewLeastConnections(a), Backends: []*lb.Backend{a}, Pool: pool, Metrics: m,
		Health: lb.NewPassiveHealth(1, time.Hour, nil)})
	for i := 0; i < 5; i++ {
		c, err := net.Dial("tcp", srv.Listener.Addr().String())
		if err != nil {
			t.Fatal(err)
		}
		fmt.Fprint(c, "GET /big HTTP/1.1\r\nHost: x\r\n\r\n")
		_, _ = io.ReadFull(c, make([]byte, 1000))
		c.Close()
	}
	eventually(t, "every request released and counted", func() bool {
		return a.Active() == 0 && m.Responses.Value("200") == 5 && m.Duration.Count() == 5
	})
	if m.Ejections.Total() != 0 {
		t.Fatal("clients that left a download ejected a healthy backend")
	}
	pool.Remove(a)
	if len(pool.Reap()) != 1 {
		t.Fatal("the drained backend has nothing in flight and should be reaped")
	}
}

// Bug: a backend that died in the middle of its answer was recorded as a
// success, because its headers said 200.
func TestRegression_BackendDyingMidBodyCountsAsAFailure(t *testing.T) {
	a := httpBackend(t, "a", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Length", "100000")
		_, _ = w.Write(make([]byte, 5000))
		_ = http.NewResponseController(w).Flush()
		panic(http.ErrAbortHandler)
	})
	h := lb.NewPassiveHealth(2, time.Hour, nil)
	srv := frontFor(t, lb.ProxyConfig{Strategy: lb.NewRoundRobin(a), Backends: []*lb.Backend{a}, Health: h})
	for i := 0; i < 2; i++ {
		if !h.Alive(a) {
			t.Fatalf("ejected after %d failures, want 2", i)
		}
		resp, err := http.Get(srv.URL)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := io.Copy(io.Discard, resp.Body); err == nil {
			t.Fatal("the client must see that the answer broke off")
		}
		resp.Body.Close()
		eventually(t, "the request to end", func() bool { return a.Active() == 0 })
	}
	eventually(t, "two broken answers in a row to eject the backend", func() bool { return !h.Alive(a) })
}

// Bug: the per-try timeout kept running while the answer was copied, so
// every download or stream longer than the timeout was cut in the middle.
func TestRegression_PerTryTimeoutDoesNotCutAnAnswerInProgress(t *testing.T) {
	const timeout = 100 * time.Millisecond
	a := httpBackend(t, "a", func(w http.ResponseWriter, _ *http.Request) {
		for i := 0; i < 5; i++ {
			fmt.Fprintf(w, "line %d\n", i)
			_ = http.NewResponseController(w).Flush()
			time.Sleep(timeout / 2) // in all 2.5 times the timeout
		}
	})
	srv := frontFor(t, lb.ProxyConfig{Strategy: lb.NewRoundRobin(a), Backends: []*lb.Backend{a},
		Retry: &lb.RetryPolicy{MaxAttempts: 100, PerTryTimeout: timeout}})
	resp, err := http.Get(srv.URL)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(resp.Body)
	if err != nil || strings.Count(string(body), "line") != 5 {
		t.Fatalf("got %q, error %v", body, err)
	}
}

// Bug: a request that its client gave up on counted as a 502 of the backend,
// so nine impatient clients ejected three healthy backends.
func TestRegression_ImpatientClientsDoNotEjectHealthyBackends(t *testing.T) {
	entered := make(chan struct{})
	a := httpBackend(t, "a", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/report" {
			entered <- struct{}{}
			<-r.Context().Done()
		}
	})
	m := lb.NewProxyMetrics()
	srv := frontFor(t, lb.ProxyConfig{Strategy: lb.NewRoundRobin(a), Backends: []*lb.Backend{a}, Metrics: m,
		Health: lb.NewPassiveHealth(1, time.Hour, nil), Outlier: lb.NewOutlierDetector(lb.OutlierConfig{Consecutive5xx: 1}, nil, a)})
	for i := 0; i < 3; i++ {
		ctx, cancel := context.WithCancel(context.Background())
		req, _ := http.NewRequestWithContext(ctx, http.MethodGet, srv.URL+"/report", nil)
		done := make(chan error)
		go func() { _, err := http.DefaultClient.Do(req); done <- err }()
		<-entered
		cancel()
		if err := <-done; err == nil {
			t.Fatal("the client gave up and still got an answer")
		}
		eventually(t, "the proxy to notice", func() bool { return m.Responses.Value("499") == float64(i+1) })
	}
	if resp, err := http.Get(srv.URL + "/quick"); err != nil || resp.StatusCode != 200 {
		t.Fatalf("a healthy backend was ejected by impatient clients: %v %v\n%s", resp, err, m.Registry)
	}
	if m.Requests.Value("a", "499") != 3 || m.Requests.Value("a", "502") != 0 {
		t.Fatalf("metrics:\n%s", m.Registry)
	}
}

// Bug: the per-try timeout also ran while the client was still sending its
// body, so every slow upload got 504 and five of them ejected the backend.
func TestRegression_SlowUploadIsNotChargedToTheBackend(t *testing.T) {
	const timeout = time.Second
	a := httpBackend(t, "a", func(w http.ResponseWriter, r *http.Request) {
		n, _ := io.Copy(io.Discard, r.Body)
		fmt.Fprintf(w, "stored %d bytes", n)
	})
	m := lb.NewProxyMetrics()
	srv := frontFor(t, lb.ProxyConfig{Strategy: lb.NewRoundRobin(a), Backends: []*lb.Backend{a}, Metrics: m,
		Retry: &lb.RetryPolicy{MaxAttempts: 3, PerTryTimeout: timeout}})
	pr, pw := io.Pipe()
	go func() {
		_, _ = io.WriteString(pw, "first half, ")
		time.Sleep(timeout * 5 / 4) // the client's own slowness
		_, _ = io.WriteString(pw, "second half")
		pw.Close()
	}()
	resp, err := http.Post(srv.URL+"/upload", "text/plain", pr)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	if resp.StatusCode != 200 || string(body) != "stored 23 bytes" {
		t.Fatalf("%d %q\n%s", resp.StatusCode, body, m.Registry)
	}
}

// Bug: a client that stopped in the middle of its body got 502 and the
// backend got the blame.
func TestRegression_BrokenUploadIsTheClientsFault(t *testing.T) {
	a := httpBackend(t, "a", func(w http.ResponseWriter, r *http.Request) { _, _ = io.Copy(io.Discard, r.Body) })
	m := lb.NewProxyMetrics()
	srv := frontFor(t, lb.ProxyConfig{Strategy: lb.NewRoundRobin(a), Backends: []*lb.Backend{a}, Metrics: m,
		Health: lb.NewPassiveHealth(1, time.Hour, nil)})
	resp, _ := rawRequest(t, srv, "POST /x HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\nnot a chunk\r\n")
	if resp.StatusCode != http.StatusBadRequest || m.Ejections.Total() != 0 {
		t.Fatalf("status %d\n%s", resp.StatusCode, m.Registry)
	}
}

// Bug: Handler used http.ServeMux, which answers a path with "//" or "/../"
// with a redirect of its own instead of asking a backend.
func TestRegression_UncleanPathsAreForwardedUnchanged(t *testing.T) {
	a := httpBackend(t, "a", func(w http.ResponseWriter, r *http.Request) { _, _ = io.WriteString(w, r.Method+" "+r.RequestURI) })
	m := lb.NewProxyMetrics()
	srv := frontFor(t, lb.ProxyConfig{Strategy: lb.NewRoundRobin(a), Backends: []*lb.Backend{a}, Metrics: m})
	for _, want := range []string{"GET /files//x", "POST /pay//42", "GET /a/../b", "GET /a%2Fb", "POST /metrics", "GET /metrics/x"} {
		resp, body := rawRequest(t, srv, want+" HTTP/1.1\r\nHost: x\r\nContent-Length: 0\r\n\r\n")
		if resp.StatusCode != 200 || body != want {
			t.Errorf("%s: got %d, the backend saw %q", want, resp.StatusCode, body)
		}
	}
	if resp, body := rawRequest(t, srv, "GET /metrics HTTP/1.1\r\nHost: x\r\n\r\n"); resp.StatusCode != 200 || !strings.Contains(body, `lb_responses_total{code="200"} 6`) {
		t.Errorf("GET /metrics: %d %q", resp.StatusCode, body)
	}
}

// Bug: a nil random source meant a fixed seed, so all proxies of a fleet
// made their first health check of a backend at the same instant and the
// same "random" choices in the same order.
func TestRegression_NilRandomSourceDiffersBetweenProxies(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	probes, choices := map[time.Time]bool{}, map[string]bool{}
	for proxy := 0; proxy < 20; proxy++ {
		bs := []*lb.Backend{lb.NewBackend("a", 1), lb.NewBackend("b", 1), lb.NewBackend("c", 1)}
		h := lb.NewActiveHealth(lb.ActiveHealthConfig{Interval: 5 * time.Second, Jitter: 0.2}, nil, func() time.Time { return now }, nil, bs...)
		probes[h.NextProbe(bs[0])] = true
		for _, s := range []lb.Strategy{lb.NewPowerOfTwoChoices(nil, bs...), lb.NewLeastRequest(lb.NewPool(lb.PoolConfig{}, nil, bs...), 2, nil)} {
			seq := s.Name()
			for i := 0; i < 40; i++ {
				b, _ := s.Pick("", nil)
				seq += b.Name
			}
			choices[seq] = true
		}
	}
	if len(probes) < 15 || len(choices) < 30 {
		t.Fatalf("20 proxies: %d different first probes (want 20), %d different sequences of picks (want 40)", len(probes), len(choices))
	}
}

// Bug: probes ran one after another, so every backend that hung until the
// probe timeout delayed the check of all the others. Here each probe waits
// until all of them have started.
func TestRegression_HungProbeDoesNotDelayTheOthers(t *testing.T) {
	var bs []*lb.Backend
	for i := 0; i < 10; i++ {
		bs = append(bs, lb.NewBackend(fmt.Sprint("b", i), 1))
	}
	arrived, all := make(chan struct{}, len(bs)), make(chan struct{})
	go func() {
		for range bs {
			<-arrived
		}
		close(all)
	}()
	probe := func(ctx context.Context, b *lb.Backend) error {
		arrived <- struct{}{}
		select {
		case <-all:
			return nil
		case <-ctx.Done():
			return errors.New("the other probes did not start while this one was waiting")
		}
	}
	a := lb.NewActiveHealth(lb.ActiveHealthConfig{UnhealthyThreshold: 1, Timeout: 3 * time.Second}, probe, nil, nil, bs...)
	if tr := a.Tick(context.Background()); len(tr) != 0 {
		t.Fatalf("%d of %d probes timed out waiting for the others", len(tr), len(bs))
	}
}

// Bug: 103 Early Hints was recorded as the status of the answer.
func TestRegression_EarlyHintsAreNotTheAnswer(t *testing.T) {
	a := httpBackend(t, "a", func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusEarlyHints)
		w.WriteHeader(http.StatusCreated)
	})
	m := lb.NewProxyMetrics()
	srv := frontFor(t, lb.ProxyConfig{Strategy: lb.NewRoundRobin(a), Backends: []*lb.Backend{a}, Metrics: m})
	resp, err := http.Get(srv.URL)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	eventually(t, "the request to be counted", func() bool { return m.Responses.Total() == 1 })
	if resp.StatusCode != 201 || m.Responses.Value("201") != 1 {
		t.Fatalf("client got %d\n%s", resp.StatusCode, m.Registry)
	}
}

// Bug: generated ids counted up from 1 in every process, so all proxies used
// the same ids, and the proxy's own 503 carried none at all.
func TestRegression_RequestIDsAreUniqueAndOnEveryAnswer(t *testing.T) {
	seen := map[string]bool{}
	for proxy := 0; proxy < 3; proxy++ {
		a := httpBackend(t, "a", func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(500) })
		p, _ := lb.NewProxy(lb.ProxyConfig{Strategy: lb.NewRoundRobin(a), Backends: []*lb.Backend{a}, Health: lb.NewPassiveHealth(1, time.Hour, nil)})
		for _, want := range []int{500, 503} { // the backend's answer, then "no healthy backend"
			rec := httptest.NewRecorder()
			p.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/", nil))
			ids := rec.Header().Values("X-Request-Id")
			if rec.Code != want || len(ids) != 1 || seen[ids[0]] {
				t.Fatalf("proxy %d: status %d (want %d), ids %q, already seen %v", proxy, rec.Code, want, ids, seen)
			}
			seen[ids[0]] = true
		}
	}
}

// Bug: a client's X-Request-Id was taken over whatever its length, so one
// request could write hundreds of kilobytes into every log.
func TestRegression_HugeRequestIDIsReplaced(t *testing.T) {
	a := httpBackend(t, "a", func(w http.ResponseWriter, r *http.Request) { _, _ = io.WriteString(w, r.Header.Get("X-Request-Id")) })
	p, _ := lb.NewProxy(lb.ProxyConfig{Strategy: lb.NewRoundRobin(a), Backends: []*lb.Backend{a}})
	req := httptest.NewRequest(http.MethodGet, "/", nil)
	req.Header.Set("X-Request-Id", strings.Repeat("x", 100_000))
	rec := httptest.NewRecorder()
	p.ServeHTTP(rec, req)
	if id := rec.Header().Get("X-Request-Id"); !strings.HasPrefix(id, "lb-") || rec.Body.String() != id {
		t.Fatalf("id of %d bytes came back, the backend saw %d bytes", len(id), rec.Body.Len())
	}
}

// Bug: the health check followed redirects, so a /healthz that sent
// everybody to a login page (302, then 200) counted as healthy.
func TestRegression_RedirectingHealthCheckIsNotHealthy(t *testing.T) {
	a := httpBackend(t, "a", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/healthz" {
			http.Redirect(w, r, "/login", http.StatusFound)
		}
	})
	if err := lb.HTTPProbe(nil, "/healthz")(context.Background(), a); err == nil || !strings.Contains(err.Error(), "302") {
		t.Fatalf("probe error %v, want the 302", err)
	}
}

// Bug: two backends with one name were both accepted. The hash ring kept
// only the first, and both wrote to the same metric series.
func TestRegression_TwoBackendsCannotShareAName(t *testing.T) {
	a, _ := lb.NewHTTPBackend("a", 1, "http://10.0.0.1:80")
	b, _ := lb.NewHTTPBackend("a", 1, "http://10.0.0.2:80")
	if _, err := lb.NewProxy(lb.ProxyConfig{Strategy: lb.NewIPHash(a, b), Backends: []*lb.Backend{a, b}}); err == nil {
		t.Fatal("two backends named a were accepted")
	}
	if _, err := lb.NewProxy(lb.ProxyConfig{Strategy: lb.NewIPHash(a), Backends: []*lb.Backend{a, a}}); err != nil {
		t.Fatalf("the same backend twice is harmless: %v", err)
	}
}

// stuckWriter is a client that asked for /metrics and stops reading when the
// latency histogram comes.
type stuckWriter struct {
	http.ResponseWriter
	stuck, release chan struct{}
}

func (s stuckWriter) Write(p []byte) (int, error) {
	if strings.Contains(string(p), "TYPE lb_request_duration_seconds") {
		close(s.stuck)
		<-s.release
	}
	return len(p), nil
}

// Bug: /metrics was written to the client while the counters were locked.
// One client that did not read its answer stopped every request.
func TestRegression_StuckMetricsReaderDoesNotBlockRequests(t *testing.T) {
	a := httpBackend(t, "a", func(http.ResponseWriter, *http.Request) {})
	p, _ := lb.NewProxy(lb.ProxyConfig{Strategy: lb.NewRoundRobin(a), Backends: []*lb.Backend{a}, Metrics: lb.NewProxyMetrics()})
	get := func(w http.ResponseWriter, path string) {
		p.Handler().ServeHTTP(w, httptest.NewRequest(http.MethodGet, path, nil))
	}
	reader := stuckWriter{httptest.NewRecorder(), make(chan struct{}), make(chan struct{})}
	scraped, served := make(chan struct{}), make(chan struct{})
	go func() { get(reader, "/metrics"); close(scraped) }()
	<-reader.stuck
	go func() { get(httptest.NewRecorder(), "/"); close(served) }()
	select {
	case <-served:
	case <-time.After(10 * time.Second):
		t.Error("a request waits for the client that does not read /metrics")
	}
	close(reader.release)
	<-scraped
	<-served
}

// Bug: power of two choices asked "alive?" about every backend before it
// sampled two, and least request searched the member list once per member:
// with 5,000 backends one pick took milliseconds.
func TestRegression_SamplingStrategiesDoNotScanThePool(t *testing.T) {
	var bs []*lb.Backend
	for i := 0; i < 1000; i++ {
		bs = append(bs, lb.NewBackend(fmt.Sprint("b", i), 1))
	}
	for _, s := range []lb.Strategy{lb.NewPowerOfTwoChoices(nil, bs...), lb.NewLeastRequest(lb.NewPool(lb.PoolConfig{}, nil, bs...), 2, nil)} {
		asked := 0
		out := func(b *lb.Backend) bool { asked++; return b != bs[0] }
		for i := 0; i < 100; i++ {
			if _, err := s.Pick("", out); err != nil {
				t.Fatal(err)
			}
		}
		if asked > 300 { // 2 per pick, a few more when bs[0] is drawn
			t.Errorf("%s asked about %d backends in 100 picks from 1,000", s.Name(), asked)
		}
	}
}

// The success-rate check has no lower bar: when the peers are perfect, one
// error makes a backend an outlier. The load test shows the price.
func TestSuccessRateCheckEjectsHealthyBackends(t *testing.T) {
	rows := simStrategies()
	plain, withRate := rows[3], rows[4]
	normal := func(ejected map[string]int) int {
		return ejected["n1"] + ejected["n2"] + ejected["n3"] + ejected["n4"]
	}
	if normal(plain.EjectedByName) != 0 || normal(withRate.EjectedByName) == 0 {
		t.Fatalf("ejections of normal backends: %v without the check, %v with it", plain.EjectedByName, withRate.EjectedByName)
	}
	if withRate.ErrorRatePct <= plain.ErrorRatePct || withRate.P99Ms <= plain.P99Ms {
		t.Fatalf("errors %.2f%% and p99 %.0f ms with the check, %.2f%% and %.0f ms without", withRate.ErrorRatePct, withRate.P99Ms, plain.ErrorRatePct, plain.P99Ms)
	}
}

func simStrategies() []sim.Result { return sim.RunAll(sim.StrategyComparison()) }
