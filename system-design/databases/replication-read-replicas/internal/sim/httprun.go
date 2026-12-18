// The real HTTP half of make load-test: the service on a loopback port
// chosen by the OS, N concurrent clients, each a session that writes its
// own keys and reads them back with consistency=session (and sometimes
// any), carrying the X-Session-LSN token. It reports requests per second
// and latency percentiles (machine dependent) and checks only correctness:
// every request answered, no session ever read an older value than its own
// last write or than it had already seen, and the metrics add up.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	repl "tutorials/system-design/databases/replication-read-replicas"
)

// HTTPResult is one real run.
type HTTPResult struct {
	Mode           string
	Requests       int
	Puts, Gets     int
	Elapsed        time.Duration
	RPS            float64
	P50Ms, P95Ms   float64
	P99Ms          float64
	Errors         int // transport errors
	Non2xx         int // anything but 200 (or 404 on a never-written key)
	RYWViolations  int // a session read an older version than its own last write
	MonoViolations int // a session read an older version than it had seen
	ServedBy       map[string]int
	Committed      float64 // repl_commits_total{mode,result="committed"} from /metrics
	ReadsCounted   float64 // sum of repl_reads_total from /metrics
}

// RunHTTP starts the service on 127.0.0.1:0 with 3 replicas in commit mode
// m, runs clients sessions of perClient requests each, and stops it.
func RunHTTP(m repl.Mode, clients, perClient int) (HTTPResult, error) {
	svc := repl.NewService(repl.ServiceConfig{Replicas: 3, Mode: m, LagThreshold: 50 * time.Millisecond})
	defer svc.Close()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return HTTPResult{}, err
	}
	srv := &http.Server{Handler: svc.Handler(), ReadHeaderTimeout: 5 * time.Second}
	go func() { _ = srv.Serve(ln) }()
	defer srv.Close()
	base := "http://" + ln.Addr().String()
	tr := &http.Transport{MaxIdleConnsPerHost: clients}
	defer tr.CloseIdleConnections()
	hc := &http.Client{Transport: tr, Timeout: 10 * time.Second}

	res := HTTPResult{Mode: m.String(), ServedBy: map[string]int{}}
	var mu sync.Mutex
	var lat []float64
	var wg sync.WaitGroup
	start := time.Now()
	for i := 0; i < clients; i++ {
		wg.Add(1)
		go func(id int) {
			defer wg.Done()
			var token uint64
			own := map[string]uint64{} // key -> LSN of my last write
			seen := map[string]uint64{}
			local := HTTPResult{ServedBy: map[string]int{}}
			var mine []float64
			for j := 0; j < perClient; j++ {
				k := fmt.Sprintf("c%d-k%d", id, j%5)
				var req *http.Request
				isPut := j%3 == 0
				cons := "session"
				if j%7 == 6 {
					cons = "any"
				}
				if isPut {
					req, _ = http.NewRequest(http.MethodPut, base+"/kv/"+k, strings.NewReader(fmt.Sprintf("v%d", j)))
				} else {
					req, _ = http.NewRequest(http.MethodGet, base+"/kv/"+k+"?consistency="+cons, nil)
				}
				req.Header.Set("X-Session-LSN", strconv.FormatUint(token, 10))
				t0 := time.Now()
				resp, err := hc.Do(req)
				if err != nil {
					local.Errors++
					continue
				}
				body, _ := io.ReadAll(resp.Body)
				resp.Body.Close()
				mine = append(mine, float64(time.Since(t0).Microseconds())/1000)
				if isPut {
					local.Puts++
				} else {
					local.Gets++
				}
				if resp.StatusCode == http.StatusNotFound && !isPut && own[k] == 0 {
					continue // read before the first write of that key
				}
				if resp.StatusCode != http.StatusOK {
					local.Non2xx++
					continue
				}
				if t, err := strconv.ParseUint(resp.Header.Get("X-Session-LSN"), 10, 64); err == nil && cons == "session" {
					token = max(token, t)
				}
				if isPut {
					var pr repl.PutResult
					if json.Unmarshal(body, &pr) == nil {
						own[k] = pr.LSN
						token = max(token, pr.LSN)
					}
					continue
				}
				var gr repl.GetResult
				if json.Unmarshal(body, &gr) != nil {
					local.Non2xx++
					continue
				}
				local.ServedBy[gr.Role]++
				if cons == "session" {
					if gr.Version < own[k] {
						local.RYWViolations++
					}
					if gr.Version < seen[k] {
						local.MonoViolations++
					}
					seen[k] = max(seen[k], gr.Version)
				}
			}
			mu.Lock()
			defer mu.Unlock()
			lat = append(lat, mine...)
			res.Puts += local.Puts
			res.Gets += local.Gets
			res.Errors += local.Errors
			res.Non2xx += local.Non2xx
			res.RYWViolations += local.RYWViolations
			res.MonoViolations += local.MonoViolations
			for k, v := range local.ServedBy {
				res.ServedBy[k] += v
			}
		}(i)
	}
	wg.Wait()
	res.Elapsed = time.Since(start)
	res.Requests = res.Puts + res.Gets
	res.RPS = float64(res.Requests) / res.Elapsed.Seconds()
	res.P50Ms = repl.Percentile(lat, 50)
	res.P95Ms = repl.Percentile(lat, 95)
	res.P99Ms = repl.Percentile(lat, 99)
	resp, err := hc.Get(base + "/metrics")
	if err != nil {
		return res, err
	}
	text, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	res.Committed = SumMetricWhere(string(text), "repl_commits_total", `result="committed`) // and committed_degraded
	res.ReadsCounted = SumMetricWhere(string(text), "repl_reads_total", "")
	return res, nil
}

// Check returns an error if the run was not correct.
func (r HTTPResult) Check() error {
	var problems []string
	if r.Errors > 0 || r.Non2xx > 0 {
		problems = append(problems, fmt.Sprintf("%d transport errors, %d bad statuses", r.Errors, r.Non2xx))
	}
	if r.RYWViolations > 0 || r.MonoViolations > 0 {
		problems = append(problems, fmt.Sprintf("%d read-your-writes and %d monotonic violations with session reads",
			r.RYWViolations, r.MonoViolations))
	}
	if int(r.Committed) != r.Puts {
		problems = append(problems, fmt.Sprintf("%d PUTs but /metrics counts %.0f commits", r.Puts, r.Committed))
	}
	if int(r.ReadsCounted) != r.Gets {
		problems = append(problems, fmt.Sprintf("%d GETs but /metrics counts %.0f reads", r.Gets, r.ReadsCounted))
	}
	if len(problems) > 0 {
		return fmt.Errorf("%s: %s", r.Mode, strings.Join(problems, "; "))
	}
	return nil
}

// SumMetricWhere sums every sample of metric name whose labels contain
// filter ("" for all) in a Prometheus text exposition.
func SumMetricWhere(text, name, filter string) float64 {
	sum := 0.0
	for _, line := range strings.Split(text, "\n") {
		if !strings.HasPrefix(line, name+"{") && !strings.HasPrefix(line, name+" ") {
			continue
		}
		if filter != "" && !strings.Contains(line, filter) {
			continue
		}
		i := strings.LastIndexByte(line, ' ')
		v, err := strconv.ParseFloat(line[i+1:], 64)
		if err == nil {
			sum += v
		}
	}
	return sum
}

// SortedKeys returns m's keys in order.
func SortedKeys(m map[string]int) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}
