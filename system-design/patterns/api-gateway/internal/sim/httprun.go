// The real-HTTP half of make load-test: the three fake services and the
// gateway on random loopback ports, N concurrent clients and a few thousand
// requests over a mix of routes, with route reloads happening during the
// run. It prints speed numbers but checks only correctness (no errors, and
// the gateway's own /metrics add up to what the clients sent), never speed,
// because speed depends on the machine.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	gw "tutorials/system-design/patterns/api-gateway"
	"tutorials/system-design/patterns/api-gateway/internal/services"
)

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Clients, Requests, Errors, Reloads int
	Elapsed                            time.Duration
	RPS, P50Ms, P95Ms, P99Ms           float64
	ByRoute                            map[string]int
	MetricRequests                     float64 // sum of gateway_requests_total
	MetricHistogram                    float64 // sum of gateway_request_duration_seconds_count
	MetricByRoute                      map[string]float64
	ConnsNew, ConnsReused              float64
	OverheadP50Ms, OverheadP99Ms       float64 // from the gateway's own histogram, all routes
}

var httpMix = []struct {
	route, method, path string
	auth                bool
}{
	{"catalog", "GET", "/api/v1/catalog/sku-%d", false},
	{"catalog", "GET", "/api/v1/catalog/sku-%d", false},
	{"users-v1", "GET", "/api/v1/users/%d", true},
	{"users-v2", "GET", "/api/v2/users/%d", true},
	{"orders", "GET", "/api/v1/orders?user=%d", true},
	{"profile", "GET", "/api/v1/profile/%d", true},
}

// RunHTTP sends requests through a real gateway to real loopback services.
func RunHTTP(clients, requests int) (HTTPResult, error) {
	res := HTTPResult{Clients: clients, Requests: requests, ByRoute: map[string]int{}, MetricByRoute: map[string]float64{}}
	svc := services.NewSet()
	urls, stop := svc.Servers()
	defer stop()
	keys := gw.NewKeyRing(nil)
	_ = keys.Rotate("k1", []byte("load-test-secret-0001"), 0)
	cfg := gw.DemoConfig(urls["users"], urls["orders"], urls["catalog"])
	for i := range cfg.Routes {
		// A shared laptop can stall for a few hundred milliseconds; this run
		// checks correctness, so give the fan-out room instead of flaking.
		if cfg.Routes[i].Name == "profile" {
			cfg.Routes[i].TimeoutMs, cfg.Routes[i].TryTimeoutMs = 5000, 4000
		}
	}
	g, err := gw.New(cfg, gw.Options{
		Instance: "gw-load", Keys: keys, Limiter: gw.NewLocalLimiter(gw.Limits{Rate: 1e6, Burst: 1e6}),
		Cache: gw.NewResponseCache(10_000, 64<<10, nil), RetryBudget: gw.NewRetryBudget(0.2, 100),
		NewTransport: func(gw.UpstreamSpec) http.RoundTripper { return gw.NewPooledTransport(2 * clients) },
	})
	if err != nil {
		return res, err
	}
	front := httptest.NewServer(g.Handler())
	defer front.Close()
	tokens := make([]string, clients)
	for i := range tokens {
		tokens[i], _ = keys.Sign(gw.Claims{Subject: fmt.Sprintf("client-%d", i), Expiry: time.Now().Add(time.Hour).Unix()})
	}
	client := &http.Client{Transport: &http.Transport{Proxy: nil, MaxIdleConnsPerHost: 2 * clients, MaxIdleConns: 2 * clients}, Timeout: 10 * time.Second}

	// Reload the routes a few times while the clients run: no request may fail.
	done := make(chan struct{})
	var reloads sync.WaitGroup
	reloads.Add(1)
	go func() {
		defer reloads.Done()
		for v := 2; ; v++ {
			select {
			case <-done:
				return
			case <-time.After(20 * time.Millisecond):
			}
			cfg := g.Table().Config
			cfg.Version = v
			if g.Apply(cfg) == nil {
				res.Reloads++
			}
		}
	}()

	var next atomic.Int64
	var mu sync.Mutex
	samples := make([]float64, 0, requests)
	var wg sync.WaitGroup
	start := time.Now()
	for c := 0; c < clients; c++ {
		wg.Add(1)
		go func(c int) {
			defer wg.Done()
			var local []float64
			byRoute := map[string]int{}
			errs := 0
			for {
				n := next.Add(1)
				if n > int64(requests) {
					break
				}
				m := httpMix[n%int64(len(httpMix))]
				req, _ := http.NewRequest(m.method, front.URL+fmt.Sprintf(m.path, n%200), nil)
				if m.auth {
					req.Header.Set("Authorization", "Bearer "+tokens[c])
				}
				t := time.Now()
				resp, err := client.Do(req)
				if err != nil {
					errs++
					continue
				}
				_, _ = io.Copy(io.Discard, resp.Body)
				resp.Body.Close()
				local = append(local, float64(time.Since(t))/float64(time.Millisecond))
				if resp.StatusCode != http.StatusOK || resp.Header.Get("X-Partial") != "" {
					errs++
				}
				byRoute[m.route]++
			}
			mu.Lock()
			samples = append(samples, local...)
			res.Errors += errs
			for k, v := range byRoute {
				res.ByRoute[k] += v
			}
			mu.Unlock()
		}(c)
	}
	wg.Wait()
	res.Elapsed = time.Since(start)
	close(done)
	reloads.Wait()
	res.RPS = float64(requests) / res.Elapsed.Seconds()
	res.P50Ms = gw.Percentile(samples, 50)
	res.P95Ms = gw.Percentile(samples, 95)
	res.P99Ms = gw.Percentile(samples, 99)

	resp, err := client.Get(front.URL + "/metrics")
	if err != nil {
		return res, err
	}
	text, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	res.MetricRequests = SumMetric(string(text), "gateway_requests_total")
	res.MetricHistogram = SumMetric(string(text), "gateway_request_duration_seconds_count")
	for route := range res.ByRoute {
		res.MetricByRoute[route] = SumMetric(string(text), `gateway_requests_total{route="`+route+`"`)
	}
	res.ConnsNew = SumMetric(string(text), `gateway_upstream_connections_total{upstream="catalog",reused="false"}`) +
		SumMetric(string(text), `gateway_upstream_connections_total{upstream="orders",reused="false"}`) +
		SumMetric(string(text), `gateway_upstream_connections_total{upstream="users",reused="false"}`)
	res.ConnsReused = SumMetric(string(text), "gateway_upstream_connections_total") - res.ConnsNew
	res.OverheadP50Ms, res.OverheadP99Ms = overheadQuantiles(g, []string{"catalog", "users-v1", "users-v2", "orders", "profile"})
	return res, nil
}

// overheadQuantiles merges the per-route overhead histograms by taking the
// worst route's quantile (a conservative summary for one printed line).
func overheadQuantiles(g *gw.Gateway, routes []string) (p50, p99 float64) {
	for _, r := range routes {
		if q := g.M.Overhead.Quantile(0.5, r) * 1000; q > p50 {
			p50 = q
		}
		if q := g.M.Overhead.Quantile(0.99, r) * 1000; q > p99 {
			p99 = q
		}
	}
	return
}

// Check returns an error if the run was not correct.
func (r HTTPResult) Check() error {
	if r.Errors != 0 {
		return fmt.Errorf("%d of %d requests failed or were partial", r.Errors, r.Requests)
	}
	if int(r.MetricRequests) != r.Requests {
		return fmt.Errorf("gateway_requests_total = %v, want %d", r.MetricRequests, r.Requests)
	}
	if int(r.MetricHistogram) != r.Requests {
		return fmt.Errorf("gateway_request_duration_seconds_count = %v, want %d", r.MetricHistogram, r.Requests)
	}
	for route, n := range r.ByRoute {
		if int(r.MetricByRoute[route]) != n {
			return fmt.Errorf("route %s: /metrics counted %v, clients sent %d", route, r.MetricByRoute[route], n)
		}
	}
	if r.Reloads == 0 {
		return fmt.Errorf("no route reload happened during the run")
	}
	return nil
}

// SumMetric adds every sample whose line starts with prefix (a metric name,
// or a name with the start of its labels).
func SumMetric(text, prefix string) float64 {
	total := 0.0
	for _, line := range strings.Split(text, "\n") {
		if !strings.HasPrefix(line, prefix) || strings.HasPrefix(line, "#") {
			continue
		}
		rest := line[len(prefix):]
		if !strings.Contains(prefix, "{") && !(strings.HasPrefix(rest, "{") || strings.HasPrefix(rest, " ")) {
			continue
		}
		i := strings.LastIndexByte(line, ' ')
		if v, err := strconv.ParseFloat(line[i+1:], 64); err == nil {
			total += v
		}
	}
	return total
}
