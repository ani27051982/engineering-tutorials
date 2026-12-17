// The real-HTTP half of make load-test: an in-process proxy on a random
// loopback port, N concurrent clients and a few thousand requests. It
// prints speed numbers but checks only correctness (no errors, and the
// proxy's own metrics add up to what the clients sent), never speed,
// because speed depends on the machine.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"io"
	"math/rand/v2"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	lb "tutorials/system-design/load-balancing"
)

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Clients        int
	Requests       int
	Errors         int
	Elapsed        time.Duration
	RPS            float64
	P50Ms          float64
	P95Ms          float64
	P99Ms          float64
	UpstreamTotal  float64 // sum of lb_upstream_requests_total from GET /metrics
	HistogramCount float64 // lb_request_duration_seconds_count from GET /metrics
	ByBackend      map[string]int
}

// RunHTTP sends requests through a real proxy (P2C, outlier detection,
// retries with a budget, metrics) to four httptest backends on 127.0.0.1.
func RunHTTP(clients, requests int) (HTTPResult, error) {
	res := HTTPResult{Clients: clients, Requests: requests, ByBackend: map[string]int{}}
	var backends []*lb.Backend
	for _, name := range []string{"b1", "b2", "b3", "b4"} {
		name := name
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
			_, _ = io.WriteString(w, "ok from "+name)
		}))
		defer srv.Close()
		be, err := lb.NewHTTPBackend(name, 1, srv.URL)
		if err != nil {
			return res, err
		}
		backends = append(backends, be)
	}
	metrics := lb.NewProxyMetrics()
	proxy, err := lb.NewProxy(lb.ProxyConfig{
		Strategy:  lb.NewPowerOfTwoChoices(rand.New(rand.NewPCG(1, 2)), backends...),
		Backends:  backends,
		Outlier:   lb.NewOutlierDetector(lb.DefaultOutlierConfig(), nil, backends...),
		Retry:     &lb.RetryPolicy{MaxAttempts: 3, PerTryTimeout: 2 * time.Second, Budget: lb.NewRetryBudget(0.2, 10, 20, nil)},
		Metrics:   metrics,
		Transport: &http.Transport{MaxIdleConnsPerHost: 2 * clients, MaxIdleConns: 8 * clients},
	})
	if err != nil {
		return res, err
	}
	front := httptest.NewServer(proxy.Handler())
	defer front.Close()
	client := &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: 2 * clients, MaxIdleConns: 2 * clients}, Timeout: 10 * time.Second}

	var next atomic.Int64
	var mu sync.Mutex
	var errs int
	samples := make([]float64, 0, requests)
	var wg sync.WaitGroup
	start := time.Now()
	for c := 0; c < clients; c++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			local := make([]float64, 0, requests/clients+1)
			localBy := map[string]int{}
			localErr := 0
			for next.Add(1) <= int64(requests) {
				t := time.Now()
				resp, err := client.Get(front.URL + "/work")
				if err != nil {
					localErr++
					continue
				}
				_, _ = io.Copy(io.Discard, resp.Body)
				resp.Body.Close()
				local = append(local, float64(time.Since(t))/float64(time.Millisecond))
				if resp.StatusCode != http.StatusOK {
					localErr++
				}
				localBy[resp.Header.Get("X-Served-By")]++
			}
			mu.Lock()
			samples = append(samples, local...)
			errs += localErr
			for k, v := range localBy {
				res.ByBackend[k] += v
			}
			mu.Unlock()
		}()
	}
	wg.Wait()
	res.Elapsed = time.Since(start)
	res.Errors = errs
	res.RPS = float64(requests) / res.Elapsed.Seconds()
	res.P50Ms = lb.Percentile(samples, 50)
	res.P95Ms = lb.Percentile(samples, 95)
	res.P99Ms = lb.Percentile(samples, 99)

	resp, err := client.Get(front.URL + "/metrics")
	if err != nil {
		return res, err
	}
	text, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	res.UpstreamTotal = SumMetric(string(text), "lb_upstream_requests_total")
	res.HistogramCount = SumMetric(string(text), "lb_request_duration_seconds_count")
	return res, nil
}

// Check returns an error if the run was not correct: any failed request,
// or metrics that do not add up to the number of requests sent.
func (r HTTPResult) Check() error {
	if r.Errors != 0 {
		return fmt.Errorf("%d of %d requests failed", r.Errors, r.Requests)
	}
	if int(r.UpstreamTotal) != r.Requests {
		return fmt.Errorf("lb_upstream_requests_total = %v, want %d (no retries were needed)", r.UpstreamTotal, r.Requests)
	}
	if int(r.HistogramCount) != r.Requests {
		return fmt.Errorf("lb_request_duration_seconds_count = %v, want %d", r.HistogramCount, r.Requests)
	}
	served := 0
	for _, v := range r.ByBackend {
		served += v
	}
	if served != r.Requests {
		return fmt.Errorf("X-Served-By counts add up to %d, want %d", served, r.Requests)
	}
	return nil
}

// SumMetric adds up every sample of one metric in a Prometheus text
// exposition (all label combinations).
func SumMetric(text, name string) float64 {
	total := 0.0
	for _, line := range strings.Split(text, "\n") {
		if !strings.HasPrefix(line, name) {
			continue
		}
		rest := line[len(name):]
		if !(strings.HasPrefix(rest, "{") || strings.HasPrefix(rest, " ")) {
			continue
		}
		i := strings.LastIndexByte(line, ' ')
		v, err := strconv.ParseFloat(line[i+1:], 64)
		if err == nil {
			total += v
		}
	}
	return total
}
