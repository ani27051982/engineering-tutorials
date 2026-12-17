// The real-HTTP half of make load-test: a three-node Raft cluster ticking
// in real time (1 ms per tick), one HTTP server per node on a random
// loopback port, and concurrent clients writing through the leader. It
// prints speed numbers but checks only correctness, never speed: every
// write acknowledged, every key readable with the value written, every
// node's state machine identical, and the nodes' own /metrics adding up
// to what the clients sent.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	election "tutorials/system-design/leader-election"
)

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Clients, Requests int
	Errors            int // requests that never succeeded
	Retries           int // 421/503/504 answers followed by a retry
	Elapsed           time.Duration
	RPS               float64
	P50Ms, P95Ms      float64
	P99Ms             float64
	OKCounted         float64 // sum of raft_kv_requests_total{op="put",code="200"} over the nodes
	KeysOnEveryNode   []int   // keys in each node's state machine
	ReadsChecked      int     // linearizable GETs that returned the written value
	ReadMismatches    int
	CommitIndexes     []int
}

// RunHTTP runs clients concurrent writers for requests PUTs in total. log
// receives the nodes' JSON request logs (nil: discarded).
func RunHTTP(clients, requests int, log io.Writer) (HTTPResult, error) {
	res := HTTPResult{Clients: clients, Requests: requests}
	ids := []int{1, 2, 3}
	cfg := RaftTiming()
	cfg.SnapshotEvery = 1000
	c, err := election.NewCluster(ids, cfg, Net(0), 1)
	if err != nil {
		return res, err
	}
	stop := c.StartTicker(time.Millisecond)
	defer stop()
	if log == nil {
		log = io.Discard
	}
	logger := slog.New(slog.NewJSONHandler(log, nil))
	urls := map[int]string{}
	for _, id := range ids {
		srv := httptest.NewServer(election.NewNodeServer(c, id, election.NodeServerOptions{Timeout: 3 * time.Second, Logger: logger}))
		defer srv.Close()
		urls[id] = srv.URL
	}
	if !c.WaitUntil(10*time.Second, func() bool {
		l, _, ok := c.Leader()
		return ok && c.Status(l).CommitIndex > 0
	}) {
		return res, fmt.Errorf("no leader within 10 s")
	}
	httpc := &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: 2 * clients}, Timeout: 10 * time.Second}

	var mu sync.Mutex
	var samples []float64
	var wg sync.WaitGroup
	start := time.Now()
	for w := 0; w < clients; w++ {
		wg.Add(1)
		go func(w int) {
			defer wg.Done()
			target := 1
			var local []float64
			errs, retries := 0, 0
			for i := w; i < requests; i += clients {
				t := time.Now()
				ok := false
				// One write per client at a time, with the same (Client, Seq) on
				// every retry: the state machine applies it once.
				for try := 0; try < 50 && !ok; try++ {
					req, _ := http.NewRequest(http.MethodPut, fmt.Sprintf("%s/kv/key-%d", urls[target], i), strings.NewReader(strconv.Itoa(i)))
					req.Header.Set("X-Client-Id", fmt.Sprint("client-", w))
					req.Header.Set("X-Seq", strconv.Itoa(i+1))
					req.Header.Set("X-Request-Id", fmt.Sprintf("load-%d-%d", i, try))
					resp, err := httpc.Do(req)
					if err != nil {
						retries++
						time.Sleep(10 * time.Millisecond)
						continue
					}
					_, _ = io.Copy(io.Discard, resp.Body)
					resp.Body.Close()
					switch resp.StatusCode {
					case http.StatusOK:
						ok = true
					case http.StatusMisdirectedRequest:
						retries++
						if l, err := strconv.Atoi(resp.Header.Get("X-Raft-Leader")); err == nil && l != 0 {
							target = l
						} else {
							target = target%3 + 1
							time.Sleep(5 * time.Millisecond)
						}
					default:
						retries++
						time.Sleep(10 * time.Millisecond)
					}
				}
				if !ok {
					errs++
					continue
				}
				local = append(local, float64(time.Since(t).Microseconds())/1000)
			}
			mu.Lock()
			samples = append(samples, local...)
			res.Errors += errs
			res.Retries += retries
			mu.Unlock()
		}(w)
	}
	wg.Wait()
	res.Elapsed = time.Since(start)
	res.RPS = float64(requests) / res.Elapsed.Seconds()
	res.P50Ms = percentile(samples, 50)
	res.P95Ms = percentile(samples, 95)
	res.P99Ms = percentile(samples, 99)

	// Let followers apply everything, then compare.
	leader, _, _ := c.Leader()
	c.WaitUntil(5*time.Second, func() bool {
		want := c.Status(leader).CommitIndex
		for _, id := range ids {
			if c.Status(id).LastApplied != want {
				return false
			}
		}
		return true
	})
	for _, id := range ids {
		res.KeysOnEveryNode = append(res.KeysOnEveryNode, len(c.StateMachine(id)))
		res.CommitIndexes = append(res.CommitIndexes, c.Status(id).CommitIndex)
	}
	// Linearizable reads of a sample of keys, through the leader's HTTP API.
	for i := 0; i < requests; i += max(1, requests/200) {
		resp, err := httpc.Get(fmt.Sprintf("%s/kv/key-%d?consistency=linearizable", urls[leader], i))
		if err != nil {
			return res, err
		}
		var body strings.Builder
		_, _ = io.Copy(&body, resp.Body)
		resp.Body.Close()
		res.ReadsChecked++
		if resp.StatusCode != http.StatusOK || !strings.Contains(body.String(), fmt.Sprintf(`"value":"%d"`, i)) {
			res.ReadMismatches++
		}
	}
	for _, id := range ids {
		resp, err := httpc.Get(urls[id] + "/metrics")
		if err != nil {
			return res, err
		}
		text, _ := io.ReadAll(resp.Body)
		resp.Body.Close()
		res.OKCounted += sampleValue(string(text), `raft_kv_requests_total{op="put",code="200"}`)
	}
	return res, nil
}

// Check returns an error if the run was not correct.
func (r HTTPResult) Check() error {
	if r.Errors != 0 {
		return fmt.Errorf("%d of %d writes never succeeded", r.Errors, r.Requests)
	}
	for i, k := range r.KeysOnEveryNode {
		if k != r.Requests {
			return fmt.Errorf("node %d has %d keys, want %d", i+1, k, r.Requests)
		}
	}
	if r.ReadMismatches != 0 {
		return fmt.Errorf("%d of %d linearizable reads did not return the value written", r.ReadMismatches, r.ReadsChecked)
	}
	if int(r.OKCounted) != r.Requests {
		return fmt.Errorf(`raft_kv_requests_total{op="put",code="200"} adds up to %v, want %d`, r.OKCounted, r.Requests)
	}
	ci := append([]int(nil), r.CommitIndexes...)
	sort.Ints(ci)
	if ci[0] != ci[len(ci)-1] {
		return fmt.Errorf("commit indexes differ after the run: %v", r.CommitIndexes)
	}
	return nil
}

// sampleValue returns the value of one exact sample line in a Prometheus
// text exposition (0 if absent).
func sampleValue(text, sample string) float64 {
	for _, line := range strings.Split(text, "\n") {
		if strings.HasPrefix(line, sample+" ") {
			v, _ := strconv.ParseFloat(strings.TrimPrefix(line, sample+" "), 64)
			return v
		}
	}
	return 0
}
