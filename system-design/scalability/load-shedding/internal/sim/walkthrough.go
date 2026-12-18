// The HTTP walkthrough of cmd/demo: the real service on a loopback port
// with 2 workers that are held busy on purpose (the simulated work waits on
// a gate), so every admission decision happens in a known order. It sends
// requests one by one, prints each decision, checks it, then opens the gate
// and checks that every queued request finished.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"time"

	ls "tutorials/system-design/scalability/load-shedding"
)

type answer struct {
	status int
	reason string
	body   string
}

// SyncBuffer is a bytes.Buffer safe for concurrent writers (log output).
type SyncBuffer struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (s *SyncBuffer) Write(p []byte) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.Write(p)
}

func (s *SyncBuffer) String() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.String()
}

// Walkthrough runs the scripted HTTP session and writes what happens to w.
// It returns an error if the service did not behave as described.
func Walkthrough(w io.Writer) error {
	clock := ls.NewManualClock(ls.Epoch)
	gate := make(chan struct{})
	logs := &SyncBuffer{}
	cfg := ls.MustPreset(ls.StrategyFull, 2, 10*time.Millisecond)
	svc, err := ls.NewService(ls.ServiceConfig{Shed: cfg, Clock: clock, ReadyMinSamples: 5,
		Work:   func(context.Context, time.Duration) { <-gate },
		Logger: slog.New(slog.NewJSONHandler(logs, nil))})
	if err != nil {
		return err
	}
	srv := httptest.NewServer(svc.Handler())
	defer srv.Close()
	opened := false
	defer func() {
		if !opened {
			close(gate)
		}
	}()
	hc := &http.Client{Timeout: 10 * time.Second}

	do := func(method, path, body string, hdr map[string]string) answer {
		var rd io.Reader
		if body != "" {
			rd = strings.NewReader(body)
		}
		req, _ := http.NewRequest(method, srv.URL+path, rd)
		for k, v := range hdr {
			req.Header.Set(k, v)
		}
		resp, err := hc.Do(req)
		if err != nil {
			return answer{body: err.Error()}
		}
		defer resp.Body.Close()
		b, _ := io.ReadAll(resp.Body)
		return answer{resp.StatusCode, resp.Header.Get(ls.HeaderShedReason), strings.TrimSpace(string(b))}
	}
	async := func(method, path, body string, hdr map[string]string) <-chan answer {
		ch := make(chan answer, 1)
		go func() { ch <- do(method, path, body, hdr) }()
		return ch
	}
	lim := svc.Shards().For(0)
	waitFor := func(busy, queued int) error {
		deadline := time.Now().Add(10 * time.Second)
		for time.Now().Before(deadline) {
			s := lim.Snapshot()
			if s.Busy == busy && s.Queued == queued {
				return nil
			}
			time.Sleep(2 * time.Millisecond)
		}
		s := lim.Snapshot()
		return fmt.Errorf("waited for busy=%d queued=%d, have busy=%d queued=%d", busy, queued, s.Busy, s.Queued)
	}
	state := func() string {
		s := lim.Snapshot()
		return fmt.Sprintf("busy %d/%d, queued %d %v", s.Busy, s.Workers, s.Queued, s.QueuedByClass)
	}
	expect := func(what string, a answer, status int, reason string) error {
		fmt.Fprintf(w, "  %-52s -> %d %s  [%s]\n", what, a.status, a.reason, state())
		if a.status != status || a.reason != reason {
			return fmt.Errorf("%s: got %d %q, want %d %q (%s)", what, a.status, a.reason, status, reason, a.body)
		}
		return nil
	}
	checkout := func(key string) (string, string, map[string]string) {
		return "/checkout", `{"item":"sku-1","qty":1}`, map[string]string{ls.HeaderIdemKey: key}
	}

	fmt.Fprintln(w, "service: strategy full, 2 workers, queue 8 (capacity 10); the work waits on a gate, so nothing finishes until the end")
	var pending []<-chan answer
	for i := 0; i < 2; i++ {
		pending = append(pending, async("GET", fmt.Sprintf("/browse/sku-%d", i), "", nil))
		if err := waitFor(i+1, 0); err != nil {
			return err
		}
	}
	fmt.Fprintf(w, "  2 x GET /browse                                      -> both admitted  [%s]\n", state())
	var prefetch []<-chan answer
	for i := 0; i < 4; i++ {
		prefetch = append(prefetch, async("GET", fmt.Sprintf("/prefetch/sku-%d", i), "", nil))
		if err := waitFor(2, i+1); err != nil {
			return err
		}
	}
	fmt.Fprintf(w, "  4 x GET /prefetch (background, limit 60%% = 6 held)   -> queued  [%s]\n", state())
	steps := []struct {
		what         string
		method, path string
		body         string
		hdr          map[string]string
		status       int
		reason       ls.Reason
	}{
		{"GET /prefetch: background budget used", "GET", "/prefetch/sku-9", "", nil, 503, ls.ReasonClassBudget},
		{"GET /browse with X-Retry-Attempt: 2 (retry, 50%)", "GET", "/browse/sku-9", "", map[string]string{ls.HeaderAttempt: "2"}, 503, ls.ReasonClassBudget},
		{"GET /search (cost 6) while 60% of capacity is held", "GET", "/search?q=lamp", "", nil, 503, ls.ReasonExpensive},
	}
	for _, s := range steps {
		if err := expect(s.what, do(s.method, s.path, s.body, s.hdr), s.status, string(s.reason)); err != nil {
			return err
		}
	}
	for i := 0; i < 3; i++ {
		pending = append(pending, async("GET", fmt.Sprintf("/browse/sku-%d", 10+i), "", nil))
		if err := waitFor(2, 5+i); err != nil {
			return err
		}
	}
	fmt.Fprintf(w, "  3 x GET /browse (normal, limit 90%% = 9 held)        -> queued  [%s]\n", state())
	if err := expect("GET /browse: normal budget used", do("GET", "/browse/sku-20", "", nil), 503, string(ls.ReasonClassBudget)); err != nil {
		return err
	}
	p, b, h := checkout("walk-1")
	pending = append(pending, async("POST", p, b, h))
	if err := waitFor(2, 8); err != nil {
		return err
	}
	fmt.Fprintf(w, "  POST /checkout (critical, may use 100%%)              -> queued  [%s]\n", state())
	p, b, h = checkout("walk-2")
	pending = append(pending, async("POST", p, b, h))
	evicted := <-prefetch[3]
	if err := expect("POST /checkout, queue full: evicts newest prefetch", evicted, 503, string(ls.ReasonEvicted)); err != nil {
		return err
	}
	if err := waitFor(2, 8); err != nil {
		return err
	}
	p, b, h = checkout("walk-3")
	h[ls.HeaderDeadline] = "5"
	if err := expect("POST /checkout with X-Deadline-Ms: 5 (needs 20 ms)", do("POST", p, b, h), 503, string(ls.ReasonDeadline)); err != nil {
		return err
	}
	ready, health := do("GET", "/ready", "", nil), do("GET", "/health", "", nil)
	fmt.Fprintf(w, "  GET /ready -> %d (%s); GET /health -> %d (%s)\n", ready.status, ready.body, health.status, health.body)
	if ready.status != 503 || health.status != 200 {
		return fmt.Errorf("want /ready 503 and /health 200 while shedding, got %d and %d", ready.status, health.status)
	}
	metrics := do("GET", "/metrics", "", nil).body
	for _, want := range []string{
		`requests_shed_total{class="background",reason="class_budget"} 1`,
		`requests_shed_total{class="background",reason="evicted"} 1`,
		`requests_shed_total{class="critical",reason="deadline"} 1`,
		`requests_shed_total{class="normal",reason="expensive"} 1`,
		`requests_shed_total{class="retry",reason="class_budget"} 1`,
		`queued_requests{shard="all",class="critical"} 2`,
		"ready 0",
	} {
		if !strings.Contains(metrics, want+"\n") {
			return fmt.Errorf("/metrics lacks %q", want)
		}
	}
	fmt.Fprintln(w, "  GET /metrics shows each shed request by class and reason, the queue by class, and ready 0")

	close(gate)
	opened = true
	ok := 0
	for _, ch := range append(pending, prefetch[:3]...) {
		if a := <-ch; a.status == 200 {
			ok++
		}
	}
	if err := waitFor(0, 0); err != nil {
		return err
	}
	reserved, ordered, orders := svc.Store().Totals()
	fmt.Fprintf(w, "  gate opened: %d queued or running requests answered 200; checkout units reserved %d, ordered %d, orders %d\n",
		ok, reserved, ordered, orders)
	if ok != 10 || reserved != 2 || ordered != 2 || orders != 2 {
		return fmt.Errorf("after the gate opened: %d answered 200 (want 10), reserved %d ordered %d orders %d (want 2 each)", ok, reserved, ordered, orders)
	}
	line := firstLine(logs.String(), `"msg":"shed"`)
	fmt.Fprintf(w, "  a log line: %s\n", line)
	if !strings.Contains(line, `"request_id":"ls-`) || !strings.Contains(line, `"reason":`) {
		return fmt.Errorf("log line without request id or reason: %s", line)
	}
	return nil
}

func firstLine(s, substr string) string {
	for _, l := range strings.Split(s, "\n") {
		if strings.Contains(l, substr) {
			return l
		}
	}
	return ""
}
