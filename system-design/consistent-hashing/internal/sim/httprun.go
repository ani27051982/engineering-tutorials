// The real-HTTP half of make load-test: the router on a random loopback
// port, N concurrent clients looking up Zipf-distributed keys. It prints
// speed numbers but checks only correctness (no errors, every answer agrees
// with an embedded ring, and the router's own metrics add up to what the
// clients sent), never speed, because speed depends on the machine.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"encoding/json"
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

	chash "tutorials/system-design/consistent-hashing"
)

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Clients       int
	Requests      int
	Errors        int
	WrongOwner    int // answers that disagree with the embedded ring
	Elapsed       time.Duration
	RPS           float64
	P50Ms         float64
	P95Ms         float64
	P99Ms         float64
	RouteRequests float64 // chash_http_requests_total{handler="route",code="200"}
	Lookups       float64 // sum of chash_route_lookups_total
	HistCount     float64 // chash_http_request_duration_seconds_count (includes nothing but route calls)
	HottestKey    string  // top of GET /hotkeys
	TopKeyByZipf  string  // the key the workload made hottest
}

// RunHTTP sends requests GET /route/{key}?replicas=2 to a real router over
// a ring of five nodes on 127.0.0.1.
func RunHTTP(clients, requests int) (HTTPResult, error) {
	res := HTTPResult{Clients: clients, Requests: requests, TopKeyByZipf: KeyName(0)}
	ring := chash.NewRing(160, "a", "b", "c", "d", "e")
	metrics := chash.NewRouterMetrics()
	front := httptest.NewServer(chash.NewRouterWith(ring, chash.RouterConfig{Replicas: 2, Metrics: metrics}))
	defer front.Close()
	client := &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: 2 * clients, MaxIdleConns: 2 * clients},
		Timeout: 10 * time.Second}

	// The keys are drawn up front from a seeded Zipf, so the work is the
	// same on every run; only the interleaving of the clients varies.
	rng := rand.New(rand.NewPCG(7, 11))
	zipf := rand.NewZipf(rng, 1.1, 1, 49999)
	keys := make([]string, requests)
	for i := range keys {
		keys[i] = KeyName(int(zipf.Uint64()))
	}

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
			errs, wrong := 0, 0
			for {
				i := int(next.Add(1)) - 1
				if i >= requests {
					break
				}
				t := time.Now()
				resp, err := client.Get(front.URL + "/route/" + keys[i] + "?replicas=2")
				if err != nil {
					errs++
					continue
				}
				var body chash.RouteResponse
				derr := json.NewDecoder(resp.Body).Decode(&body)
				_, _ = io.Copy(io.Discard, resp.Body)
				resp.Body.Close()
				local = append(local, float64(time.Since(t))/float64(time.Millisecond))
				if resp.StatusCode != http.StatusOK || derr != nil {
					errs++
					continue
				}
				if want, _ := ring.Replicas(keys[i], 2); body.Node != want[0] || len(body.Replicas) != 2 || body.Replicas[1] != want[1] {
					wrong++
				}
			}
			mu.Lock()
			samples = append(samples, local...)
			res.Errors += errs
			res.WrongOwner += wrong
			mu.Unlock()
		}()
	}
	wg.Wait()
	res.Elapsed = time.Since(start)
	res.RPS = float64(requests) / res.Elapsed.Seconds()
	res.P50Ms = chash.Percentile(samples, 50)
	res.P95Ms = chash.Percentile(samples, 95)
	res.P99Ms = chash.Percentile(samples, 99)

	// Read the hot-key table before /metrics: neither call is a route
	// lookup, so the counters checked below stay exactly at `requests`.
	resp, err := client.Get(front.URL + "/hotkeys?n=1")
	if err != nil {
		return res, err
	}
	var hot chash.HotKeysResponse
	_ = json.NewDecoder(resp.Body).Decode(&hot)
	resp.Body.Close()
	if len(hot.Top) > 0 {
		res.HottestKey = hot.Top[0].Key
	}
	resp, err = client.Get(front.URL + "/metrics")
	if err != nil {
		return res, err
	}
	text, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	res.RouteRequests = SumMetric(string(text), `chash_http_requests_total{handler="route",code="200"}`)
	res.Lookups = SumMetric(string(text), "chash_route_lookups_total")
	// Every request so far was a route lookup except /hotkeys (the
	// /metrics request is observed after its body is written).
	res.HistCount = SumMetric(string(text), "chash_http_request_duration_seconds_count") - 1
	return res, nil
}

// Check returns an error if the run was not correct.
func (r HTTPResult) Check() error {
	switch {
	case r.Errors != 0:
		return fmt.Errorf("%d of %d requests failed", r.Errors, r.Requests)
	case r.WrongOwner != 0:
		return fmt.Errorf("%d answers disagreed with the embedded ring", r.WrongOwner)
	case int(r.RouteRequests) != r.Requests:
		return fmt.Errorf(`chash_http_requests_total{handler="route",code="200"} = %v, want %d`, r.RouteRequests, r.Requests)
	case int(r.Lookups) != r.Requests:
		return fmt.Errorf("chash_route_lookups_total = %v, want %d", r.Lookups, r.Requests)
	case int(r.HistCount) != r.Requests:
		return fmt.Errorf("chash_http_request_duration_seconds_count = %v, want %d", r.HistCount, r.Requests)
	case r.HottestKey != r.TopKeyByZipf:
		return fmt.Errorf("GET /hotkeys says %q is hottest, the workload says %q", r.HottestKey, r.TopKeyByZipf)
	}
	return nil
}

// SumMetric adds up every sample of a metric in a Prometheus text
// exposition. name may include a full label set to pick one series.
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
