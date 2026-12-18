// The real-HTTP half of make load-test: the ingestion API on a random
// loopback port, N concurrent clients posting batches of 10 events for four
// tenants (one of them noisy, over its edge rate of 1,000 events/s), and a slow sink that drops from 20 to 4
// slots for the second quarter of the run. Clients honour the answers: a
// 503 means "send the rejected tail again", a 429 means "send the batch
// again later" (after 10 ms here, not the advised Retry-After seconds, so
// the run stays short). It prints speed numbers but checks only
// correctness (every event was written exactly once, nothing was lost, and
// the service's own metrics add up), never speed, because speed depends on
// the machine.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"bytes"
	"context"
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

	bp "tutorials/system-design/messaging/back-pressure"
)

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Clients, Events, Batches int
	Requests                 int // HTTP requests made, retries included
	Errors                   int // transport errors
	GaveUp                   int // batches never accepted
	Elapsed                  time.Duration
	EventsPerS               float64
	P50Ms, P95Ms, P99Ms      float64 // request latency (waits for room included)
	E2EP50Ms, E2EP99Ms       float64 // event arrival to sink write (from the histogram)
	Codes                    map[int]int
	Rejected503, Limited429  int // events named rejected in 503 and 429 bodies
	PeakEntry, PeakMemoryKB  int
	LimitMin, LimitMax       int
	SinkWrites, Delivered    uint64
	Accepted                 uint64

	// From GET /metrics.
	MAccepted, MDelivered, MRejectedFull, MRateLimited, MHTTP, MHistogram float64
}

// RunHTTP drives the real service over loopback HTTP.
func RunHTTP(clients, events int) (HTTPResult, error) {
	const batch = 10
	res := HTTPResult{Clients: clients, Events: events, Batches: (events + batch - 1) / batch, Codes: map[int]int{}, LimitMin: 1 << 30}
	sink := bp.NewSink(bp.SinkConfig{Slots: 20, Base: 5 * time.Millisecond, Contention: 0.5})
	svc, err := bp.NewService(bp.ServiceConfig{
		Pipeline: bp.PipelineConfig{
			EntryPolicy:   bp.Block,
			EntryCapacity: 500,
			StageCapacity: 64,
			Limit:         bp.NewWindowedLimit(bp.NewVegasLimit(20, 200), 20),
			Sink:          sink,
		},
		EdgeRate:   1000,
		EdgeBurst:  200,
		SubmitWait: 50 * time.Millisecond,
	})
	if err != nil {
		return res, err
	}
	svc.Start()
	defer svc.Stop()
	front := httptest.NewServer(svc.Handler())
	defer front.Close()
	client := &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: 2 * clients, MaxIdleConns: 2 * clients}, Timeout: 10 * time.Second}

	// Watch the pipeline while the clients run.
	stopWatch := make(chan struct{})
	var watch sync.WaitGroup
	watch.Add(1)
	go func() {
		defer watch.Done()
		t := time.NewTicker(5 * time.Millisecond)
		defer t.Stop()
		for {
			s := svc.Pipeline().Snapshot()
			res.PeakEntry = max(res.PeakEntry, s.EntryDepth)
			res.PeakMemoryKB = max(res.PeakMemoryKB, int(s.MemoryBytes/1024))
			res.LimitMin = min(res.LimitMin, s.Limiter.Current)
			res.LimitMax = max(res.LimitMax, s.Limiter.Current)
			select {
			case <-stopWatch:
				return
			case <-t.C:
			}
		}
	}()

	slowFrom, slowTo := int64(res.Batches/4), int64(res.Batches/2)
	var next atomic.Int64
	var mu sync.Mutex
	samples := make([]float64, 0, 2*res.Batches)
	var wg sync.WaitGroup
	start := time.Now()
	for c := 0; c < clients; c++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			var local []float64
			codes := map[int]int{}
			requests, errs, gaveUp, rej, lim := 0, 0, 0, 0, 0
			for {
				n := next.Add(1)
				if n > int64(res.Batches) {
					break
				}
				switch n {
				case slowFrom:
					sink.SetSlots(4)
				case slowTo:
					sink.SetSlots(20)
				}
				// Two batches in five come from the noisy tenant, which is
				// over its edge rate, so it sees 429s and the others do not.
				tenant := "t" + strconv.FormatInt(n%3+1, 10)
				if n%5 < 2 {
					tenant = "noisy"
				}
				first := int(n-1) * batch
				evs := make([]bp.Event, 0, batch)
				for i := first; i < min(first+batch, events); i++ {
					evs = append(evs, bp.Event{Key: "key-" + strconv.Itoa(i%997), Payload: "event-" + strconv.Itoa(i)})
				}
				for attempt := 0; len(evs) > 0; attempt++ {
					if attempt == 2000 {
						gaveUp++
						break
					}
					body, _ := json.Marshal(evs)
					req, _ := http.NewRequest(http.MethodPost, front.URL+"/events", bytes.NewReader(body))
					req.Header.Set("X-Tenant", tenant)
					t := time.Now()
					resp, err := client.Do(req)
					requests++
					if err != nil {
						errs++
						time.Sleep(10 * time.Millisecond)
						continue
					}
					var sr bp.SubmitResponse
					data, _ := io.ReadAll(resp.Body)
					resp.Body.Close()
					local = append(local, float64(time.Since(t))/float64(time.Millisecond))
					codes[resp.StatusCode]++
					_ = json.Unmarshal(data, &sr)
					switch resp.StatusCode {
					case http.StatusAccepted:
						evs = nil
					case http.StatusServiceUnavailable:
						rej += sr.Rejected
						evs = evs[sr.FirstRejected:]
						time.Sleep(10 * time.Millisecond)
					case http.StatusTooManyRequests:
						lim += sr.Rejected
						time.Sleep(10 * time.Millisecond)
					default:
						errs++
						evs = nil
					}
				}
			}
			mu.Lock()
			samples = append(samples, local...)
			res.Requests += requests
			res.Errors += errs
			res.GaveUp += gaveUp
			res.Rejected503 += rej
			res.Limited429 += lim
			for k, v := range codes {
				res.Codes[k] += v
			}
			mu.Unlock()
		}()
	}
	wg.Wait()
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	derr := svc.Drain(ctx)
	res.Elapsed = time.Since(start)
	close(stopWatch)
	watch.Wait()
	if derr != nil {
		return res, derr
	}
	res.EventsPerS = float64(events) / res.Elapsed.Seconds()
	res.P50Ms = bp.Percentile(samples, 50)
	res.P95Ms = bp.Percentile(samples, 95)
	res.P99Ms = bp.Percentile(samples, 99)
	e2e := svc.Metrics().E2E
	res.E2EP50Ms, res.E2EP99Ms = e2e.Quantile(0.5)*1000, e2e.Quantile(0.99)*1000
	snap := svc.Pipeline().Snapshot()
	res.SinkWrites, res.Delivered, res.Accepted = snap.Sink.Writes, snap.Delivered, snap.Accepted

	resp, err := client.Get(front.URL + "/metrics")
	if err != nil {
		return res, err
	}
	text, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	m := string(text)
	res.MAccepted = SumMetricWhere(m, "pipeline_messages_total", `outcome="accepted"`)
	res.MDelivered = SumMetricWhere(m, "pipeline_messages_total", `outcome="delivered"`)
	res.MRejectedFull = SumMetricWhere(m, "pipeline_messages_total", `outcome="rejected_full"`)
	res.MRateLimited = SumMetricWhere(m, "pipeline_messages_total", `outcome="rate_limited"`)
	res.MHTTP = SumMetricWhere(m, "http_requests_total", `route="/events"`)
	res.MHistogram = SumMetricWhere(m, "http_request_duration_seconds_count", "")
	return res, nil
}

// Check returns an error if the run was not correct.
func (r HTTPResult) Check() error {
	if r.Errors != 0 {
		return fmt.Errorf("%d requests failed at the transport level or got an unexpected status (codes %v)", r.Errors, r.Codes)
	}
	if r.GaveUp != 0 {
		return fmt.Errorf("%d batches were never accepted", r.GaveUp)
	}
	n := uint64(r.Events)
	if r.Accepted != n || r.Delivered != n || r.SinkWrites != n {
		return fmt.Errorf("accepted %d, delivered %d, sink wrote %d; want %d each (block policy: nothing lost, nothing twice)",
			r.Accepted, r.Delivered, r.SinkWrites, n)
	}
	for name, got := range map[string]float64{
		`pipeline_messages_total{outcome="accepted"}`:      r.MAccepted,
		`pipeline_messages_total{outcome="delivered"}`:     r.MDelivered,
		`pipeline_messages_total{outcome="rejected_full"}`: r.MRejectedFull - float64(r.Rejected503),
		`pipeline_messages_total{outcome="rate_limited"}`:  r.MRateLimited - float64(r.Limited429),
		`http_requests_total{route="/events"}`:             r.MHTTP - float64(r.Requests),
		"http_request_duration_seconds_count":              r.MHistogram - float64(r.Requests),
	} {
		want := 0.0
		if strings.HasSuffix(name, `"accepted"}`) || strings.HasSuffix(name, `"delivered"}`) {
			want = float64(r.Events)
		}
		if got != want {
			return fmt.Errorf("%s does not add up: off by %v", name, got-want)
		}
	}
	return nil
}

// String prints the run as a small table.
func (r HTTPResult) String() string {
	var b strings.Builder
	fmt.Fprintf(&b, "| clients | events | requests | 202 | 503 (events) | 429 (events) | events/s | request p50/p95/p99 ms | e2e p50/p99 ms | peak entry | peak memory | limit min..max |\n")
	fmt.Fprintf(&b, "|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n")
	fmt.Fprintf(&b, "| %d | %d | %d | %d | %d (%d) | %d (%d) | %.0f | %.1f / %.1f / %.1f | %.0f / %.0f | %d | %d KiB | %d..%d |\n",
		r.Clients, r.Events, r.Requests, r.Codes[202], r.Codes[503], r.Rejected503, r.Codes[429], r.Limited429,
		r.EventsPerS, r.P50Ms, r.P95Ms, r.P99Ms, r.E2EP50Ms, r.E2EP99Ms, r.PeakEntry, r.PeakMemoryKB, r.LimitMin, r.LimitMax)
	return b.String()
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
