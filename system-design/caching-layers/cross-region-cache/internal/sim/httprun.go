// The real-HTTP half of make load-test: the three-region service on a
// loopback port, on the wall clock, with short distances and a short lag.
// Concurrent clients write and read as separate users who change region all
// the time. The run prints speed but checks only correctness: every request
// answered, the service's metrics adding up, no user shown a value older
// than their own write in the modes that promise that, and every region
// equal to the main one once the streams have drained.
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
	"time"

	cr "tutorials/system-design/caching-layers/cross-region-cache"
)

// HTTPResult is what one real run measured.
type HTTPResult struct {
	Mode          string
	Requests      int
	Reads, Writes int
	Failed        int // transport errors and answers other than 200
	Stale         int
	OwnStale      int
	BySource      map[string]int
	Elapsed       time.Duration
	RPS           float64
	P50Ms, P99Ms  float64
	Different     int     // keys that differ from the main region after the drain
	ReadsMetric   float64 // cache_reads_total
	WritesMetric  float64 // cache_writes_total{result="ok"}
	HTTPMetric    float64 // http_requests_total for the item route
	MarkersLeft   float64 // region_markers
}

// httpKeys is how many rows the real run uses: few, so that clients meet.
const httpKeys = 20

// RunHTTP drives the real service over loopback HTTP with one mode.
func RunHTTP(mode string, clients, requests int) (HTTPResult, error) {
	res := HTTPResult{Mode: mode, Requests: requests, BySource: map[string]int{}}
	svc, err := cr.NewService(cr.ServiceConfig{Items: httpKeys, Mode: mode, Regions: []cr.RegionConfig{
		{Name: "us-east", IsMain: true},
		{Name: "eu-west", RTT: 2 * time.Millisecond, Lag: 20 * time.Millisecond},
		{Name: "ap-south", RTT: 4 * time.Millisecond, Lag: 20 * time.Millisecond},
	}})
	if err != nil {
		return res, err
	}
	svc.Start(time.Millisecond)
	defer svc.Close()
	front := httptest.NewServer(svc.Handler())
	defer front.Close()
	c := &httpClient{base: front.URL, http: &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: 2 * clients}, Timeout: 10 * time.Second}}

	var mu sync.Mutex
	var wg sync.WaitGroup
	var samples []float64
	start := time.Now()
	for id := 0; id < clients; id++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			mine := map[string]int64{}
			token := ""
			for n := id; n < requests; n += clients {
				// Every client walks the keys and regions in its own order.
				key := "item-" + strconv.Itoa((n*7+id)%httpKeys)
				region := []string{"us-east", "eu-west", "ap-south"}[(n/clients+id)%3]
				method, body := http.MethodGet, ""
				if n/clients%5 == 0 {
					method, body = http.MethodPut, fmt.Sprintf("written by client %d", id)
				} else if n/clients%5 == 1 { // read the key just written, one region further
					key = "item-" + strconv.Itoa(((n-clients)*7+id)%httpKeys)
				}
				t := time.Now()
				a, next, err := c.do(method, region, key, body, token)
				took := ms(time.Since(t))
				mu.Lock()
				samples = append(samples, took)
				switch {
				case err != nil:
					res.Failed++
				case method == http.MethodPut:
					res.Writes++
					mine[key], token = a.Version, next
				default:
					res.Reads++
					res.BySource[a.Source]++
					if a.Stale {
						res.Stale++
					}
					if a.Version < mine[key] {
						res.OwnStale++
					}
					token = next
				}
				mu.Unlock()
			}
		}()
	}
	wg.Wait()
	res.Elapsed = time.Since(start)
	res.RPS = float64(requests) / res.Elapsed.Seconds()
	res.P50Ms, res.P99Ms = cr.Percentile(samples, 50), cr.Percentile(samples, 99)

	text := svc.Registry().String()
	res.ReadsMetric = SumMetricWhere(text, "cache_reads_total", "")
	res.WritesMetric = SumMetricWhere(text, "cache_writes_total", `result="ok"`)
	res.HTTPMetric = SumMetricWhere(text, "http_requests_total", `route="/regions/{region}/items/{key}"`)

	// Wait for the streams to drain; a busy machine may need longer than the lag.
	for i := 0; i < 500 && SumMetricWhere(svc.Registry().String(), "region_backlog_records", "") > 0; i++ {
		time.Sleep(10 * time.Millisecond)
	}
	res.MarkersLeft = SumMetricWhere(svc.Registry().String(), "region_markers", "")
	for i := 0; i < httpKeys; i++ {
		key := "item-" + strconv.Itoa(i)
		want, _ := svc.Main().Read(key)
		for _, region := range []string{"us-east", "eu-west", "ap-south"} {
			if a, _, err := c.do(http.MethodGet, region, key, "", ""); err != nil || a.Version != want.Version {
				res.Different++
			}
		}
	}
	return res, nil
}

type httpClient struct {
	base string
	http *http.Client
}

// do sends one item request and returns the answer and the next token.
func (c *httpClient) do(method, region, key, body, token string) (cr.Answer, string, error) {
	var a cr.Answer
	req, err := http.NewRequest(method, c.base+"/regions/"+region+"/items/"+key, strings.NewReader(body))
	if err != nil {
		return a, token, err
	}
	req.Header.Set("X-Freshness-Token", token)
	resp, err := c.http.Do(req)
	if err != nil {
		return a, token, err
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	if resp.StatusCode != http.StatusOK {
		return a, token, fmt.Errorf("%s %s: %d %s", method, req.URL, resp.StatusCode, data)
	}
	return a, resp.Header.Get("X-Freshness-Token"), json.Unmarshal(data, &a)
}

// Check returns an error if the run was not correct.
func (r HTTPResult) Check() error {
	promised := r.Mode == cr.ModeToken || r.Mode == cr.ModeBoth || r.Mode == cr.ModeMain
	switch {
	case r.Failed != 0:
		return fmt.Errorf("%s: %d of %d requests failed", r.Mode, r.Failed, r.Requests)
	case r.Reads+r.Writes != r.Requests:
		return fmt.Errorf("%s: %d reads and %d writes, want %d in all", r.Mode, r.Reads, r.Writes, r.Requests)
	case int(r.ReadsMetric) != r.Reads || int(r.WritesMetric) != r.Writes || int(r.HTTPMetric) != r.Requests:
		return fmt.Errorf("%s: /metrics counts %v reads, %v writes and %v requests, the clients %d, %d and %d", r.Mode,
			r.ReadsMetric, r.WritesMetric, r.HTTPMetric, r.Reads, r.Writes, r.Requests)
	case promised && r.OwnStale != 0:
		return fmt.Errorf("%s: %d reads were older than the reader's own write", r.Mode, r.OwnStale)
	case r.Different != 0:
		return fmt.Errorf("%s: %d entries differ from the main region after the streams drained", r.Mode, r.Different)
	case r.MarkersLeft != 0:
		return fmt.Errorf("%s: %v markers left after the streams drained", r.Mode, r.MarkersLeft)
	}
	return nil
}

// SumMetricWhere adds up every sample of one metric in a Prometheus text
// exposition whose line contains filter (empty: all label combinations).
func SumMetricWhere(text, name, filter string) float64 {
	total := 0.0
	for _, line := range strings.Split(text, "\n") {
		rest, ok := strings.CutPrefix(line, name)
		if !ok || !(strings.HasPrefix(rest, "{") || strings.HasPrefix(rest, " ")) || !strings.Contains(line, filter) {
			continue
		}
		if v, err := strconv.ParseFloat(line[strings.LastIndexByte(line, ' ')+1:], 64); err == nil {
			total += v
		}
	}
	return total
}
