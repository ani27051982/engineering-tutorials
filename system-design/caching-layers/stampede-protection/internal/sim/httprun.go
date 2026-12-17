// The real-HTTP half of make load-test: the service on a random loopback
// port, N concurrent clients and a few thousand requests per mode, with a
// short TTL so keys expire many times during the run. It prints speed
// numbers but checks only correctness (every request got a 200, and the
// service's own metrics add up: requests, answers by result, recomputes
// against database queries, no waiter left behind), never speed, because
// speed depends on the machine.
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

	sp "tutorials/system-design/caching-layers/stampede-protection"
)

// HTTPResult is what one real run measured.
type HTTPResult struct {
	Mode      string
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

	DBQueries     uint64  // what the database counted
	DBPeak        int     // most reads in flight at once
	Recomputes    float64 // cache_recomputes_total
	DBQueriesOK   float64 // db_queries_total{result="ok"}
	HTTPTotal     float64 // http_requests_total{route="/items/{key}"}
	ResultsTotal  float64 // cache_requests_total
	HistCount     float64 // http_request_duration_seconds_count
	Waiters       float64 // cache_waiters (should be 0 at the end)
	WaitersTotal  float64 // cache_waiters_total
	FlightsLeft   float64 // cache_flights_inflight (should be 0 at the end)
	LeaseRequests float64 // lease_requests_total{result="granted"}
}

// HTTPModes are the modes the real run compares.
var HTTPModes = []string{sp.ModeNone, sp.ModeSingleFlight, sp.ModeLease, sp.ModeAll}

// RunHTTP drives the real service over loopback HTTP with one mode.
func RunHTTP(mode string, clients, requests int) (HTTPResult, error) {
	res := HTTPResult{Mode: mode, Clients: clients, Requests: requests, BySource: map[string]int{}, Responses: map[int]int{}}
	db := sp.NewDB(5 * time.Millisecond)
	svc, err := sp.NewService(sp.ServiceConfig{Instances: 4, Shards: 4, TTL: 20 * time.Millisecond, DB: db,
		DBLatency: 5 * time.Millisecond, LeaseTTL: time.Second, LeaseRetry: 2 * time.Millisecond})
	if err != nil {
		return res, err
	}
	front := httptest.NewServer(svc.Handler())
	defer front.Close()
	client := &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: 2 * clients, MaxIdleConns: 2 * clients},
		Timeout: 10 * time.Second}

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
			bySource, codes, errs := map[string]int{}, map[int]int{}, 0
			for {
				n := next.Add(1)
				if n > int64(requests) {
					break
				}
				// Half the requests go to one hot key, the rest to 19 others.
				key := "item-0"
				if n%2 == 1 {
					key = "item-" + strconv.FormatInt(1+n%19, 10)
				}
				t := time.Now()
				resp, err := client.Get(front.URL + "/items/" + key + "?mode=" + mode)
				if err != nil {
					errs++
					continue
				}
				var body sp.Item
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
	svc.Close() // let background refreshes finish before counting
	for code, n := range res.Responses {
		if code != http.StatusOK {
			res.Non200 += n
		}
	}
	res.RPS = float64(requests) / res.Elapsed.Seconds()
	res.P50Ms = sp.Percentile(samples, 50)
	res.P95Ms = sp.Percentile(samples, 95)
	res.P99Ms = sp.Percentile(samples, 99)
	res.DBQueries, res.DBPeak = db.Queries(), db.Peak()

	resp, err := client.Get(front.URL + "/metrics")
	if err != nil {
		return res, err
	}
	text, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	m := string(text)
	res.Recomputes = SumMetricWhere(m, "cache_recomputes_total", "")
	res.DBQueriesOK = SumMetricWhere(m, "db_queries_total", `result="ok"`)
	res.HTTPTotal = SumMetricWhere(m, "http_requests_total", `route="/items/{key}"`)
	res.ResultsTotal = SumMetricWhere(m, "cache_requests_total", "")
	res.HistCount = SumMetricWhere(m, "http_request_duration_seconds_count", "")
	res.Waiters = SumMetricWhere(m, "cache_waiters", "")
	res.WaitersTotal = SumMetricWhere(m, "cache_waiters_total", "")
	res.FlightsLeft = SumMetricWhere(m, "cache_flights_inflight", "")
	res.LeaseRequests = SumMetricWhere(m, "lease_requests_total", `result="granted"`)
	return res, nil
}

// Check returns an error if the run was not correct.
func (r HTTPResult) Check() error {
	if r.Errors != 0 {
		return fmt.Errorf("%s: %d of %d requests failed at the transport level", r.Mode, r.Errors, r.Requests)
	}
	if r.Non200 != 0 {
		return fmt.Errorf("%s: %d of %d requests did not get 200 (codes %v)", r.Mode, r.Non200, r.Requests, r.Responses)
	}
	served := 0
	for _, v := range r.BySource {
		served += v
	}
	if served != r.Requests {
		return fmt.Errorf("%s: answers by source add up to %d, want %d", r.Mode, served, r.Requests)
	}
	for name, v := range map[string]float64{"http_requests_total": r.HTTPTotal, "cache_requests_total": r.ResultsTotal,
		"http_request_duration_seconds_count": r.HistCount} {
		if int(v) != r.Requests {
			return fmt.Errorf("%s: %s = %v, want %d", r.Mode, name, v, r.Requests)
		}
	}
	if uint64(r.Recomputes) != r.DBQueries || uint64(r.DBQueriesOK) != r.DBQueries {
		return fmt.Errorf("%s: %v recomputes and %v successful queries in /metrics, but the database counted %d reads",
			r.Mode, r.Recomputes, r.DBQueriesOK, r.DBQueries)
	}
	if r.Waiters != 0 || r.FlightsLeft != 0 {
		return fmt.Errorf("%s: %v requests still waiting and %v flights still open after the run", r.Mode, r.Waiters, r.FlightsLeft)
	}
	if r.DBQueries == 0 {
		return fmt.Errorf("%s: no recompute at all, the TTL never expired", r.Mode)
	}
	if r.BySource["recomputed"] == 0 {
		return fmt.Errorf("%s: no request recomputed a value (answers %v)", r.Mode, r.BySource)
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
