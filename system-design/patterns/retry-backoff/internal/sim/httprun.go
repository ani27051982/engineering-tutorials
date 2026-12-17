// The real-HTTP half of make load-test: the demo server on a random
// loopback port, N concurrent clients with the retrying Client, and a few
// thousand requests. Every 10th first try fails with 503 (retries always
// succeed), so every count is known exactly. It prints speed numbers but
// checks only correctness, never speed, because speed depends on the
// machine.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"context"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	retry "tutorials/system-design/patterns/retry-backoff"
)

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Clients, Requests, Errors int
	Elapsed                   time.Duration
	RPS                       float64
	P50Ms, P95Ms, P99Ms       float64
	// Read back from GET /metrics.
	ServerRequests, Server503, ServerRetried float64
	ClientAttempts, ClientRetries, ClientOK  float64
}

// RunHTTP sends requests GET /work requests from clients goroutines.
func RunHTTP(clients, requests int) (HTTPResult, error) {
	res := HTTPResult{Clients: clients, Requests: requests}
	reg := retry.NewRegistry()
	srv := retry.NewServer(retry.ServerConfig{Registry: reg})
	srv.Inject(retry.Fault{Mode: "503", Every: 10, FirstTriesOnly: true})
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()
	transport := &http.Transport{MaxIdleConns: clients * 2, MaxIdleConnsPerHost: clients * 2, IdleConnTimeout: 30 * time.Second}
	defer transport.CloseIdleConnections()
	client := &retry.Client{
		HTTP:    &http.Client{Transport: transport},
		Metrics: retry.NewClientMetrics(reg, nil),
		Policy: &retry.Policy{MaxAttempts: 3, PerTryTimeout: 2 * time.Second,
			Backoff: retry.FullJitter{Base: time.Millisecond, Cap: 5 * time.Millisecond}, Rand: retry.NewLockedRand(retry.NewRand(1))},
	}
	jobs := make(chan int)
	lat := make([]float64, requests)
	var mu sync.Mutex
	var firstErr error
	var wg sync.WaitGroup
	start := time.Now()
	for c := 0; c < clients; c++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := range jobs {
				t := time.Now()
				ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
				resp, err := client.Do(ctx, nil, http.MethodGet, ts.URL+"/work", nil, http.Header{})
				cancel()
				lat[i] = float64(time.Since(t).Microseconds()) / 1000
				if err != nil || resp.Status != http.StatusOK {
					mu.Lock()
					res.Errors++
					if firstErr == nil {
						firstErr = fmt.Errorf("request %d: status %d, %v", i, resp.Status, err)
					}
					mu.Unlock()
				}
			}
		}()
	}
	for i := 0; i < requests; i++ {
		jobs <- i
	}
	close(jobs)
	wg.Wait()
	res.Elapsed = time.Since(start)
	res.RPS = float64(requests) / res.Elapsed.Seconds()
	sort.Float64s(lat)
	res.P50Ms, res.P95Ms, res.P99Ms = pct(lat, 50), pct(lat, 95), pct(lat, 99)

	resp, err := http.Get(ts.URL + "/metrics")
	if err != nil {
		return res, err
	}
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	m := ParseMetrics(string(body))
	res.ServerRequests = m.Sum("retry_server_requests_total", `route="/work"`)
	res.Server503 = m.Sum("retry_server_requests_total", `code="503"`)
	res.ServerRetried = m.Sum("retry_server_retried_requests_total", "")
	res.ClientAttempts = m.Sum("retry_client_attempts_total", "")
	res.ClientRetries = m.Sum("retry_client_retries_total", "")
	res.ClientOK = m.Sum("retry_client_requests_total", `outcome="ok"`)
	if firstErr != nil {
		return res, firstErr
	}
	return res, nil
}

// Check verifies that nothing failed and that both sides' metrics agree.
func (r HTTPResult) Check() error {
	n := float64(r.Requests)
	switch {
	case r.Errors != 0:
		return fmt.Errorf("%d requests failed", r.Errors)
	case r.ClientOK != n:
		return fmt.Errorf("client counted %v successful calls, want %v", r.ClientOK, n)
	case r.ClientAttempts != r.ServerRequests:
		return fmt.Errorf("client sent %v attempts but the server answered %v", r.ClientAttempts, r.ServerRequests)
	case r.ClientAttempts != n+r.ClientRetries:
		return fmt.Errorf("attempts %v != requests %v + retries %v", r.ClientAttempts, n, r.ClientRetries)
	case r.Server503 != r.ClientRetries || r.ServerRetried != r.ClientRetries:
		return fmt.Errorf("server saw %v 503s and %v retries, client retried %v", r.Server503, r.ServerRetried, r.ClientRetries)
	case r.ClientRetries != float64(r.Requests/10):
		return fmt.Errorf("%v retries, want exactly %d (every 10th first try fails)", r.ClientRetries, r.Requests/10)
	}
	return nil
}

// Metrics is a parsed Prometheus text exposition: series -> value.
type Metrics map[string]float64

// ParseMetrics reads "name{labels} value" lines, ignoring comments.
func ParseMetrics(text string) Metrics {
	m := Metrics{}
	for _, line := range strings.Split(text, "\n") {
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		i := strings.LastIndexByte(line, ' ')
		if i < 0 {
			continue
		}
		if v, err := strconv.ParseFloat(line[i+1:], 64); err == nil {
			m[line[:i]] = v
		}
	}
	return m
}

// Sum adds every series of a metric whose labels contain match.
func (m Metrics) Sum(name, match string) float64 {
	t := 0.0
	for k, v := range m {
		base := k
		if j := strings.IndexByte(k, '{'); j >= 0 {
			base = k[:j]
		}
		if base == name && strings.Contains(k, match) {
			t += v
		}
	}
	return t
}
