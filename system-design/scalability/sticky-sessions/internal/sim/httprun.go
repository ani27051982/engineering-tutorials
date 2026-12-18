// The real-HTTP half of make load-test: a cluster of 4 backends and the
// sticky proxy on random loopback ports, N concurrent clients playing a few
// hundred users (each with its own cookies) and a few thousand requests,
// 30% of them writes. It prints req/s and latency percentiles, overall and
// per backend, but checks only correctness, never speed: every request got
// a 200, every user kept its state on one backend (round robin excepted),
// every user read their own writes (the version they saw equals the writes
// acknowledged so far), and the proxy's and backends' metrics add up.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	sticky "tutorials/system-design/scalability/sticky-sessions"
)

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Method    string
	Clients   int
	Users     int
	Requests  int
	Non200    int
	Errors    int
	Elapsed   time.Duration
	RPS       float64
	P50Ms     float64
	P95Ms     float64
	P99Ms     float64
	PerNode   []NodeLatency
	Problems  []string // read-your-writes or affinity violations
	Responses map[int]int

	ProxyTotal     float64 // sticky_requests_total
	HistogramCount float64 // sticky_request_duration_seconds_count, all backends
	NewSessions    float64 // backend lookups with source "new", summed
	LostSessions   float64
	Spread         sticky.LoadStats
}

type httpUser struct {
	name, sid, lb string
	writes        uint64
	backends      map[string]bool
}

// RunHTTP drives the real proxy over loopback HTTP.
func RunHTTP(method string, clients, users, requests int) (HTTPResult, error) {
	res := HTTPResult{Method: method, Clients: clients, Users: users, Requests: requests, Responses: map[int]int{}}
	var idSeq atomic.Int64
	c, err := sticky.StartCluster(sticky.ClusterConfig{Backends: 4, Method: method, Replication: sticky.ReplicateSync, Migrate: true,
		NewSessionID: func() string { return fmt.Sprintf("load-%06d", idSeq.Add(1)) },
		Transport:    &http.Transport{MaxIdleConnsPerHost: 4 * clients, MaxIdleConns: 16 * clients, ResponseHeaderTimeout: 10 * time.Second}})
	if err != nil {
		return res, err
	}
	defer c.Close()
	front := httptest.NewServer(c.Proxy.Handler())
	defer front.Close()
	client := &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: 2 * clients, MaxIdleConns: 2 * clients}, Timeout: 10 * time.Second}

	all := make([]*httpUser, users)
	for i := range all {
		all[i] = &httpUser{name: fmt.Sprintf("user-%04d", i), backends: map[string]bool{}}
	}
	var next atomic.Int64
	var mu sync.Mutex
	samples := make([]float64, 0, requests)
	perNode := map[string][]float64{}
	var wg sync.WaitGroup
	start := time.Now()
	for k := 0; k < clients; k++ {
		wg.Add(1)
		go func(k int) {
			defer wg.Done()
			// Each client owns the users with index k mod clients, so one
			// user never has two requests in flight (a browser tab would).
			var mine []*httpUser
			for i := k; i < users; i += clients {
				mine = append(mine, all[i])
			}
			local := map[string][]float64{}
			codes := map[int]int{}
			var problems []string
			errs, j := 0, 0
			for {
				n := next.Add(1)
				if n > int64(requests) || len(mine) == 0 {
					break
				}
				u := mine[j%len(mine)]
				j++
				write := n%10 < 3
				var req *http.Request
				if write {
					req, _ = http.NewRequest(http.MethodPost, front.URL+"/session/items?item=i"+strconv.FormatInt(n, 10), nil)
				} else {
					req, _ = http.NewRequest(http.MethodGet, front.URL+"/session", nil)
				}
				if u.sid != "" {
					req.AddCookie(&http.Cookie{Name: "sid", Value: u.sid})
				}
				if u.lb != "" {
					req.AddCookie(&http.Cookie{Name: sticky.CookieName, Value: u.lb})
				}
				t := time.Now()
				resp, err := client.Do(req)
				if err != nil {
					errs++
					continue
				}
				data, _ := io.ReadAll(resp.Body)
				resp.Body.Close()
				ms := float64(time.Since(t)) / float64(time.Millisecond)
				codes[resp.StatusCode]++
				for _, ck := range resp.Cookies() {
					switch ck.Name {
					case "sid":
						u.sid = ck.Value
					case sticky.CookieName:
						u.lb = ck.Value
					}
				}
				var v sticky.SessionView
				if resp.StatusCode != http.StatusOK || json.Unmarshal(data, &v) != nil {
					continue
				}
				local[v.Backend] = append(local[v.Backend], ms)
				u.backends[v.Owner] = true // a bounded-load spill serves elsewhere but keeps the owner
				if write {
					u.writes++
				}
				if v.Version != u.writes {
					problems = append(problems, fmt.Sprintf("%s saw version %d after %d acknowledged writes", u.name, v.Version, u.writes))
				}
			}
			mu.Lock()
			for node, s := range local {
				perNode[node] = append(perNode[node], s...)
				samples = append(samples, s...)
			}
			for code, v := range codes {
				res.Responses[code] += v
			}
			res.Errors += errs
			res.Problems = append(res.Problems, problems...)
			mu.Unlock()
		}(k)
	}
	wg.Wait()
	res.Elapsed = time.Since(start)
	for code, n := range res.Responses {
		if code != http.StatusOK {
			res.Non200 += n
		}
	}
	for _, u := range all {
		// Round robin moves every user on purpose; it only has to stay correct.
		if len(u.backends) > 1 && method != "round-robin" {
			res.Problems = append(res.Problems, fmt.Sprintf("%s had its state on %d backends", u.name, len(u.backends)))
		}
	}
	res.RPS = float64(requests) / res.Elapsed.Seconds()
	res.P50Ms = sticky.Round(sticky.Percentile(samples, 50), 3)
	res.P95Ms = sticky.Round(sticky.Percentile(samples, 95), 3)
	res.P99Ms = sticky.Round(sticky.Percentile(samples, 99), 3)
	nodes := make([]string, 0, len(perNode))
	for n := range perNode {
		nodes = append(nodes, n)
	}
	sort.Strings(nodes)
	var loads []float64
	for _, n := range nodes {
		s := perNode[n]
		loads = append(loads, float64(len(s)))
		res.PerNode = append(res.PerNode, NodeLatency{Node: n, Requests: len(s), P50Ms: sticky.Round(sticky.Percentile(s, 50), 3),
			P95Ms: sticky.Round(sticky.Percentile(s, 95), 3), P99Ms: sticky.Round(sticky.Percentile(s, 99), 3)})
	}
	res.Spread = sticky.Spread(loads)

	text, err := scrape(client, front.URL+"/metrics")
	if err != nil {
		return res, err
	}
	res.ProxyTotal = SumMetricWhere(text, "sticky_requests_total", "")
	res.HistogramCount = SumMetricWhere(text, "sticky_request_duration_seconds_count", "")
	for _, id := range c.Running() {
		bt, err := scrape(client, c.Pool.URL(id)+"/metrics")
		if err != nil {
			return res, err
		}
		res.NewSessions += SumMetricWhere(bt, "sticky_backend_session_lookups_total", `source="new"`)
		res.LostSessions += SumMetricWhere(bt, "sticky_backend_session_lookups_total", `source="lost"`)
	}
	return res, nil
}

func scrape(client *http.Client, u string) (string, error) {
	resp, err := client.Get(u)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	b, err := io.ReadAll(resp.Body)
	return string(b), err
}

// Check returns an error if the run was not correct.
func (r HTTPResult) Check() error {
	if r.Errors != 0 {
		return fmt.Errorf("%d of %d requests failed at the transport level", r.Errors, r.Requests)
	}
	if r.Non200 != 0 {
		return fmt.Errorf("%d of %d requests did not get 200 (codes %v)", r.Non200, r.Requests, r.Responses)
	}
	if len(r.Problems) > 0 {
		return fmt.Errorf("%d consistency problems, first: %s", len(r.Problems), r.Problems[0])
	}
	served := 0
	for _, n := range r.PerNode {
		served += n.Requests
	}
	if served != r.Requests {
		return fmt.Errorf("answers per backend add up to %d, want %d", served, r.Requests)
	}
	for name, v := range map[string]float64{"sticky_requests_total": r.ProxyTotal, "sticky_request_duration_seconds_count": r.HistogramCount} {
		if int(v) != r.Requests {
			return fmt.Errorf("%s = %v, want %d", name, v, r.Requests)
		}
	}
	if want := min(r.Users, r.Requests); int(r.NewSessions) != want {
		return fmt.Errorf("backends created %v sessions, want one per user (%d)", r.NewSessions, want)
	}
	if r.LostSessions != 0 {
		return fmt.Errorf("backends lost %v sessions", r.LostSessions)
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
