// The real-HTTP half of make load-test: the service and its fake
// downstream on random loopback ports, N concurrent clients and a few
// thousand requests. The downstream's price route fails for the second
// quarter of the run, so the breaker opens and the cache answers. It prints
// speed numbers but checks only correctness (every caller got a 200, and
// the service's own metrics add up), never speed, because speed depends on
// the machine.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	cb "tutorials/system-design/patterns/circuit-breaker"
)

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Clients   int
	Requests  int
	Non200    int
	Errors    int
	Elapsed   time.Duration
	RPS       float64
	P50Ms     float64
	P95Ms     float64
	P99Ms     float64
	BySource  map[string]int
	Responses map[int]int

	DownstreamCalls int     // what the fake downstream counted
	Permitted       float64 // circuit_breaker_calls_total{outcome=success|failure|late|canceled}
	Rejected        float64 // circuit_breaker_calls_total{outcome=rejected}
	Opens           float64 // circuit_breaker_transitions_total{to="open"}
	HTTPTotal       float64 // http_requests_total
	FallbackTotal   float64 // fallback_responses_total
	HistogramCount  float64 // http_request_duration_seconds_count
}

// RunHTTP drives the real service over loopback HTTP.
func RunHTTP(clients, requests int) (HTTPResult, error) {
	res := HTTPResult{Clients: clients, Requests: requests, BySource: map[string]int{}, Responses: map[int]int{}}
	down := cb.NewDownstream(2 * time.Second)
	ds := httptest.NewServer(down.Handler())
	defer ds.Close()

	// Short open durations, so the breaker can close again within the run.
	bc := cb.DefaultConfig("")
	bc.OpenDuration, bc.MaxOpenDuration = 20*time.Millisecond, 200*time.Millisecond
	svc, err := cb.NewService(cb.ServiceConfig{
		DownstreamURL: ds.URL,
		Scope:         cb.PerEndpoint,
		Breaker:       bc,
		Retry:         cb.NewRetryPolicy(2, time.Millisecond, 5*time.Millisecond, cb.NewRetryBudget(0.1, 5, 10, nil), 1),
		Timeout:       500 * time.Millisecond,
		Client:        &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: 4 * clients, MaxIdleConns: 4 * clients}},
		Seed:          1,
	})
	if err != nil {
		return res, err
	}
	front := httptest.NewServer(svc.Handler())
	defer front.Close()
	client := &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: 2 * clients, MaxIdleConns: 2 * clients}, Timeout: 10 * time.Second}

	failFrom, failTo := int64(requests/4), int64(requests/2)
	// Few enough skus that each is requested (and cached) several times
	// before the outage starts.
	skus := int64(max(1, min(50, requests/8)))
	var next atomic.Int64
	var mu sync.Mutex
	samples := make([]float64, 0, requests)
	var wg sync.WaitGroup
	start := time.Now()
	for c := 0; c < clients; c++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			local := make([]float64, 0, requests/clients+1)
			bySource := map[string]int{}
			codes := map[int]int{}
			errs := 0
			for {
				n := next.Add(1)
				if n > int64(requests) {
					break
				}
				// The request that crosses a boundary flips the downstream.
				switch n {
				case failFrom:
					_ = down.SetMode("price", cb.ModeFail)
				case failTo:
					_ = down.SetMode("price", cb.ModeOK)
				}
				t := time.Now()
				resp, err := client.Get(front.URL + "/price/sku-" + strconv.FormatInt(n%skus, 10))
				if err != nil {
					errs++
					continue
				}
				var body struct {
					Source string `json:"source"`
				}
				data, _ := io.ReadAll(resp.Body)
				resp.Body.Close()
				local = append(local, float64(time.Since(t))/float64(time.Millisecond))
				codes[resp.StatusCode]++
				if resp.StatusCode == http.StatusOK && json.Unmarshal(data, &body) == nil {
					bySource[body.Source]++
				}
			}
			mu.Lock()
			samples = append(samples, local...)
			res.Errors += errs
			for k, v := range bySource {
				res.BySource[k] += v
			}
			for k, v := range codes {
				res.Responses[k] += v
			}
			mu.Unlock()
		}()
	}
	wg.Wait()
	res.Elapsed = time.Since(start)
	for code, n := range res.Responses {
		if code != http.StatusOK {
			res.Non200 += n
		}
	}
	res.RPS = float64(requests) / res.Elapsed.Seconds()
	res.P50Ms = cb.Percentile(samples, 50)
	res.P95Ms = cb.Percentile(samples, 95)
	res.P99Ms = cb.Percentile(samples, 99)
	res.DownstreamCalls = down.TotalCalls()

	resp, err := client.Get(front.URL + "/metrics")
	if err != nil {
		return res, err
	}
	text, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	m := string(text)
	res.Permitted = SumMetricWhere(m, "circuit_breaker_calls_total", `outcome="success"`) +
		SumMetricWhere(m, "circuit_breaker_calls_total", `outcome="failure"`) +
		SumMetricWhere(m, "circuit_breaker_calls_total", `outcome="late"`) +
		SumMetricWhere(m, "circuit_breaker_calls_total", `outcome="canceled"`)
	res.Rejected = SumMetricWhere(m, "circuit_breaker_calls_total", `outcome="rejected"`)
	res.Opens = SumMetricWhere(m, "circuit_breaker_transitions_total", `to="open"`)
	res.HTTPTotal = SumMetricWhere(m, "http_requests_total", "")
	res.FallbackTotal = SumMetricWhere(m, "fallback_responses_total", "")
	res.HistogramCount = SumMetricWhere(m, "http_request_duration_seconds_count", "")
	return res, nil
}

// Check returns an error if the run was not correct.
func (r HTTPResult) Check() error {
	if r.Errors != 0 {
		return fmt.Errorf("%d of %d requests failed at the transport level", r.Errors, r.Requests)
	}
	if r.Non200 != 0 {
		return fmt.Errorf("%d of %d requests did not get 200 (codes %v); every sku was cached before the outage", r.Non200, r.Requests, r.Responses)
	}
	served := 0
	for _, v := range r.BySource {
		served += v
	}
	if served != r.Requests {
		return fmt.Errorf("answers by source add up to %d, want %d", served, r.Requests)
	}
	for name, v := range map[string]float64{"http_requests_total": r.HTTPTotal, "fallback_responses_total": r.FallbackTotal,
		"http_request_duration_seconds_count": r.HistogramCount} {
		if int(v) != r.Requests {
			return fmt.Errorf("%s = %v, want %d", name, v, r.Requests)
		}
	}
	if int(r.Permitted) != r.DownstreamCalls {
		return fmt.Errorf("breaker permitted %v calls but the downstream received %d", r.Permitted, r.DownstreamCalls)
	}
	if r.Requests >= 400 && r.Opens < 1 {
		return fmt.Errorf("the breaker never opened although the downstream failed for %d requests", r.Requests/4)
	}
	if r.Requests >= 400 && r.BySource["cache"] == 0 {
		return fmt.Errorf("no answer came from the cache during the outage")
	}
	return nil
}

// SumMetricWhere adds up every sample of one metric in a Prometheus text
// exposition whose line contains filter (empty: all label combinations).
func SumMetricWhere(text, name, filter string) float64 {
	total := 0.0
	for _, line := range strings.Split(text, "\n") {
		if !strings.HasPrefix(line, name) {
			continue
		}
		rest := line[len(name):]
		if !(strings.HasPrefix(rest, "{") || strings.HasPrefix(rest, " ")) {
			continue
		}
		if filter != "" && !strings.Contains(line, filter) {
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
