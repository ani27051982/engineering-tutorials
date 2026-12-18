// The real-HTTP half of make load-test: the service on a random loopback
// port with few workers, N concurrent clients and a few thousand requests
// of every route, so the server is overloaded and sheds. It prints speed
// numbers but checks only correctness (every attempt got a 200 or a 503
// with a known reason, the client's counts equal the server's metrics, no
// checkout left a reservation without an order), never speed, because
// speed depends on the machine.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"context"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	ls "tutorials/system-design/scalability/load-shedding"
)

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Clients, Requests int
	Attempts          int
	Throttled         int
	Errors            int
	BadStatus         int
	Replays           int
	ByStatus          map[int]int
	ByReason          map[string]int
	CheckoutOK        int
	Elapsed           time.Duration
	RPS               float64
	P50Ms, P95Ms      float64
	P99Ms             float64

	// from the server
	HTTPTotal      map[string]float64 // code -> http_requests_total
	Served, Shed   float64
	HistogramCount float64
	Arrived        uint64
	Reserved       int
	Ordered        int
	Orders         int
}

// RunHTTP drives the real service over loopback HTTP.
func RunHTTP(clients, requests int) (HTTPResult, error) {
	res := HTTPResult{Clients: clients, Requests: requests, ByStatus: map[int]int{}, ByReason: map[string]int{}}
	cfg := ls.MustPreset(ls.StrategyFull, 4, time.Millisecond)
	svc, err := ls.NewService(ls.ServiceConfig{Shed: cfg})
	if err != nil {
		return res, err
	}
	srv := httptest.NewServer(svc.Handler())
	defer srv.Close()
	transport := &http.Transport{MaxIdleConnsPerHost: 2 * clients, MaxIdleConns: 2 * clients}
	defer transport.CloseIdleConnections()
	hc := &http.Client{Transport: transport}
	// No client-side throttle here: these clients loop without pause, so a
	// throttle would turn most of the run into local rejections (the
	// simulation and the tests cover it). The retry budget stays.
	client := &ls.Client{Base: srv.URL, HTTP: hc, Timeout: 10 * time.Second, MaxRetries: 1, Backoff: 2 * time.Millisecond,
		Budget: ls.NewRetryBudget(0.1, 10), Seed: 7}

	var next atomic.Int64
	var mu sync.Mutex
	var lat []float64
	var wg sync.WaitGroup
	start := time.Now()
	for c := 0; c < clients; c++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for {
				i := int(next.Add(1)) - 1
				if i >= requests {
					return
				}
				method, path, body, key := requestFor(i)
				id := fmt.Sprintf("load-%06d", i)
				t0 := time.Now()
				o := client.Do(context.Background(), method, path, body, key, id)
				d := time.Since(t0)
				mu.Lock()
				res.Attempts += o.Attempts
				if o.Throttled {
					res.Throttled++
				}
				if o.Err != nil && !o.Throttled {
					res.Errors++
				}
				for _, st := range o.Statuses {
					res.ByStatus[st]++
					if st != http.StatusOK && st != http.StatusServiceUnavailable {
						res.BadStatus++
					}
				}
				if o.Status == http.StatusServiceUnavailable {
					res.ByReason[o.Reason]++
				}
				if o.Status == http.StatusOK {
					lat = append(lat, float64(d.Microseconds())/1000)
					if strings.Contains(string(o.Body), `"replayed":true`) {
						res.Replays++
					}
					if method == http.MethodPost {
						res.CheckoutOK++
					}
				}
				mu.Unlock()
			}
		}()
	}
	wg.Wait()
	res.Elapsed = time.Since(start)
	res.RPS = float64(requests) / res.Elapsed.Seconds()
	res.P50Ms, res.P95Ms, res.P99Ms = ls.Percentile(lat, 50), ls.Percentile(lat, 95), ls.Percentile(lat, 99)

	text, err := get(hc, srv.URL+"/metrics")
	if err != nil {
		return res, err
	}
	res.HTTPTotal = map[string]float64{}
	for _, line := range strings.Split(text, "\n") {
		name, value, ok := sample(line)
		if !ok {
			continue
		}
		switch {
		case strings.HasPrefix(name, "http_requests_total{"):
			code := name[strings.Index(name, `code="`)+6:]
			res.HTTPTotal[code[:strings.Index(code, `"`)]] += value
		case strings.HasPrefix(name, "requests_served_total{"):
			res.Served += value
		case strings.HasPrefix(name, "requests_shed_total{"):
			res.Shed += value
		case name == "request_duration_seconds_count":
			res.HistogramCount = value
		}
	}
	for _, l := range svc.Shards().Limiters() {
		c := l.Counters()
		for _, v := range c.Arrived {
			res.Arrived += v
		}
	}
	res.Reserved, res.Ordered, res.Orders = svc.Store().Totals()
	return res, nil
}

// requestFor spreads the requests over the routes: per 20, 2 checkouts,
// 12 browses, 2 searches and 4 prefetches.
func requestFor(i int) (method, path string, body []byte, key string) {
	item := "sku-" + strconv.Itoa(i%100)
	switch r := i % 20; {
	case r < 2:
		return http.MethodPost, "/checkout", []byte(`{"item":"` + item + `","qty":1}`), "key-" + strconv.Itoa(i)
	case r < 14:
		return http.MethodGet, "/browse/" + item, nil, ""
	case r < 16:
		return http.MethodGet, "/search?q=" + item, nil, ""
	default:
		return http.MethodGet, "/prefetch/" + item, nil, ""
	}
}

func get(hc *http.Client, url string) (string, error) {
	resp, err := hc.Get(url)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(resp.Body)
	return string(b), err
}

func sample(line string) (string, float64, bool) {
	if line == "" || strings.HasPrefix(line, "#") {
		return "", 0, false
	}
	i := strings.LastIndex(line, " ")
	if i < 0 {
		return "", 0, false
	}
	v, err := strconv.ParseFloat(line[i+1:], 64)
	return line[:i], v, err == nil
}

// Check returns an error if anything does not add up.
func (r HTTPResult) Check() error {
	var problems []string
	add := func(format string, a ...any) { problems = append(problems, fmt.Sprintf(format, a...)) }
	if r.Errors > 0 {
		add("%d requests failed without an HTTP answer", r.Errors)
	}
	if r.BadStatus > 0 {
		add("%d attempts got a status other than 200 or 503", r.BadStatus)
	}
	total := 0.0
	for _, v := range r.HTTPTotal {
		total += v
	}
	if int(total) != r.Attempts {
		add("client sent %d attempts, server counted %.0f responses", r.Attempts, total)
	}
	if int(r.HTTPTotal["200"]) != r.ByStatus[200] || int(r.HTTPTotal["503"]) != r.ByStatus[503] {
		add("status counts differ: client 200=%d 503=%d, server 200=%.0f 503=%.0f", r.ByStatus[200], r.ByStatus[503], r.HTTPTotal["200"], r.HTTPTotal["503"])
	}
	if int(r.Served)+r.Replays != r.ByStatus[200] {
		add("served %.0f + replays %d != 200s %d", r.Served, r.Replays, r.ByStatus[200])
	}
	if int(r.Shed) != r.ByStatus[503] {
		add("shed %.0f != 503s %d", r.Shed, r.ByStatus[503])
	}
	if r.HistogramCount != r.Served {
		add("latency histogram has %.0f samples, served %.0f", r.HistogramCount, r.Served)
	}
	if float64(r.Arrived) != r.Served+r.Shed {
		add("limiter saw %d arrivals, served + shed = %.0f", r.Arrived, r.Served+r.Shed)
	}
	if r.Reserved != r.Ordered {
		add("checkout left %d units reserved but %d ordered", r.Reserved, r.Ordered)
	}
	if r.Orders != r.CheckoutOK-r.Replays {
		add("%d orders for %d successful checkouts", r.Orders, r.CheckoutOK-r.Replays)
	}
	if len(problems) > 0 {
		return fmt.Errorf("%s", strings.Join(problems, "; "))
	}
	return nil
}
