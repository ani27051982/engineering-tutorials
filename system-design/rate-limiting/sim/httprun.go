// The real HTTP half of the load test: an in-process gateway on 127.0.0.1
// (port 0), concurrent clients, a few thousand requests. It reports req/s
// and latency percentiles (machine dependent) and checks only correctness.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"fmt"
	"io"
	"net"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
	"tutorials/system-design/rate-limiting/distributed"
	"tutorials/system-design/rate-limiting/gateway"
	"tutorials/system-design/rate-limiting/metrics"
)

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Addr          string
	Requests      int
	OK, Limited   int
	Errors        int
	Elapsed       time.Duration
	P50, P95, P99 time.Duration
	MetricsTotal  int // allowed + limited as counted by /metrics
}

// ReqPerSec is the measured throughput.
func (r HTTPResult) ReqPerSec() float64 { return float64(r.Requests) / r.Elapsed.Seconds() }

// HTTPRun starts a gateway on a free port and sends clients*perClient
// requests from `clients` goroutines spread over 5 tenants and 20 users.
func HTTPRun(clients, perClient int) (HTTPResult, error) {
	g := gateway.New(gateway.DefaultConfig(ratelimit.SystemClock{}, distributed.FailOpen, nil))
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return HTTPResult{}, err
	}
	srv := &http.Server{Handler: g, ReadHeaderTimeout: 5 * time.Second}
	go func() { _ = srv.Serve(ln) }()
	defer srv.Close()
	base := "http://" + ln.Addr().String()
	client := &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: clients}, Timeout: 10 * time.Second}

	res := HTTPResult{Addr: base, Requests: clients * perClient}
	var mu sync.Mutex
	lat := make([]time.Duration, 0, res.Requests)
	var wg sync.WaitGroup
	began := time.Now()
	for c := 0; c < clients; c++ {
		wg.Add(1)
		go func(c int) {
			defer wg.Done()
			for i := 0; i < perClient; i++ {
				n := c*perClient + i
				req, _ := http.NewRequest(http.MethodGet, base+"/api/search", nil)
				req.Header.Set("X-Tenant", "tenant-"+strconv.Itoa(n%5))
				req.Header.Set("X-User", "user-"+strconv.Itoa(n%20))
				t := time.Now()
				resp, err := client.Do(req)
				d := time.Since(t)
				mu.Lock()
				lat = append(lat, d)
				switch {
				case err != nil:
					res.Errors++
				case resp.StatusCode == http.StatusOK:
					res.OK++
				case resp.StatusCode == http.StatusTooManyRequests:
					res.Limited++
				default:
					res.Errors++
				}
				mu.Unlock()
				if err == nil {
					_, _ = io.Copy(io.Discard, resp.Body)
					resp.Body.Close()
				}
			}
		}(c)
	}
	wg.Wait()
	res.Elapsed = time.Since(began)
	res.P50, res.P95, res.P99 = metrics.Percentiles(lat)

	resp, err := client.Get(base + "/metrics")
	if err != nil {
		return res, err
	}
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	for _, line := range strings.Split(string(body), "\n") {
		if strings.HasPrefix(line, "ratelimit_requests_total{") {
			v, _ := strconv.Atoi(line[strings.LastIndexByte(line, ' ')+1:])
			res.MetricsTotal += v
		}
	}
	if res.Errors > 0 {
		return res, fmt.Errorf("%d requests failed", res.Errors)
	}
	if res.OK+res.Limited != res.Requests || res.MetricsTotal != res.Requests {
		return res, fmt.Errorf("counts do not add up: ok %d + limited %d, metrics %d, sent %d",
			res.OK, res.Limited, res.MetricsTotal, res.Requests)
	}
	return res, nil
}
