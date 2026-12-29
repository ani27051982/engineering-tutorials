// The real-HTTP half of make load-test: the scheduler (3 scheduler nodes,
// 16 workers, in-memory database) behind its HTTP API on a random loopback
// port. Concurrent clients create a few thousand one-off jobs due within
// the next 2 s (some fail once, some "crash" after their effect and before
// the ack) plus a handful of every-second cron jobs; a third of the way in
// one scheduler node is crashed through the admin API and later restarted.
//
// It checks correctness only: every one-off job ended with exactly one run,
// every effect was applied exactly once, every cron job fired every second
// exactly once while it was active, and lateness stayed under the misfire
// threshold even across the failover. It prints speed numbers but never
// asserts on them, because speed depends on the machine.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"math/rand/v2"
	"net/http"
	"net/http/httptest"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	js "tutorials/system-design/full-systems/job-scheduler"
)

// HTTPConfig sizes the real run.
type HTTPConfig struct {
	Clients  int // concurrent HTTP clients
	OneOff   int // one-off jobs to create
	Cron     int // every-second cron jobs
	CronSecs int // how long the cron jobs stay active, in seconds
	Seed     uint64
	LeaseTTL time.Duration // partition lease: a crashed node's partitions wait up to this long, default 1 s
}

// DefaultHTTPConfig is the size make load-test uses.
func DefaultHTTPConfig() HTTPConfig {
	return HTTPConfig{Clients: 16, OneOff: 2000, Cron: 10, CronSecs: 6, Seed: 7}
}

// LatenessBound is the check: no run may start later than this after its
// planned time (the misfire threshold of the cluster).
const LatenessBound = 5 * time.Second

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Config          HTTPConfig
	Requests        int // every HTTP request the clients made
	CreateRequests  int
	Replays         int // repeated POSTs with the same Idempotency-Key
	ReplayedOK      int // ... answered 200 with the same job id
	BadStatus       int
	CreateElapsed   time.Duration
	CreateRPS       float64
	P50Ms, P95Ms    float64
	P99Ms           float64
	Elapsed         time.Duration
	FailoverAt      time.Duration
	OneOffOK        int // one-off jobs whose single run succeeded
	OneOffWrong     int // one-off jobs with zero or two runs, or not succeeded
	CronFires       int
	CronGaps        int // missing seconds inside a cron job's active span
	CronDuplicates  int // a cron second that got two runs
	EffectKeys      int
	AppliedTwice    int
	Retries         float64 // run_retries_total
	CrashRedeliver  int     // runs that needed a redelivery after a simulated crash
	Lateness        Pcts    // ms, every run with a first start
	MaxLatenessMs   float64
	OwnedBefore     map[string]int
	OwnedAfterCrash map[string]int
	MetricsStarted  float64 // runs_started_total summed
	MetricsFinished float64 // runs_finished_total{state="succeeded"}
	Problems        []string
}

// OK reports whether every check passed.
func (r HTTPResult) OK() bool { return len(r.Problems) == 0 }

type client struct {
	base string
	http *http.Client
	mu   sync.Mutex
	n    int
	lat  []float64
}

func (c *client) do(method, path string, body any, hdr map[string]string) (int, []byte, error) {
	var rd io.Reader
	if body != nil {
		b, _ := json.Marshal(body)
		rd = bytes.NewReader(b)
	}
	req, err := http.NewRequest(method, c.base+path, rd)
	if err != nil {
		return 0, nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	for k, v := range hdr {
		req.Header.Set(k, v)
	}
	start := time.Now()
	resp, err := c.http.Do(req)
	took := time.Since(start)
	c.mu.Lock()
	c.n++
	c.mu.Unlock()
	if err != nil {
		return 0, nil, err
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(resp.Body)
	if method == http.MethodPost && path == "/v1/jobs" {
		c.mu.Lock()
		c.lat = append(c.lat, float64(took.Microseconds())/1000)
		c.mu.Unlock()
	}
	return resp.StatusCode, data, err
}

// getStats reads GET /stats.
func (c *client) getStats() (js.Stats, error) {
	var out struct {
		Store js.Stats `json:"store"`
	}
	err := c.getJSON("/stats", &out)
	return out.Store, err
}

func (c *client) getJSON(path string, v any) error {
	code, data, err := c.do(http.MethodGet, path, nil, nil)
	if err != nil {
		return err
	}
	if code != http.StatusOK {
		return fmt.Errorf("GET %s: %d %s", path, code, strings.TrimSpace(string(data)))
	}
	return json.Unmarshal(data, v)
}

// RunHTTP drives the real service over loopback HTTP.
func RunHTTP(cfg HTTPConfig) (HTTPResult, error) {
	if cfg.LeaseTTL <= 0 {
		cfg.LeaseTTL = time.Second
	}
	res := HTTPResult{Config: cfg}
	store := js.NewStore(js.StoreConfig{Partitions: 64, Fairness: js.FairWFQ, Visibility: time.Second,
		Backoff: js.Backoff{Base: 100 * time.Millisecond, Max: time.Second, Factor: 2, Jitter: js.JitterFull},
		Seed:    cfg.Seed})
	cluster := js.NewCluster(js.ClusterConfig{Store: store, Nodes: 3, Workers: 16, Tick: 20 * time.Millisecond,
		LeaseTTL: cfg.LeaseTTL, MisfireThreshold: LatenessBound})
	svc := js.NewService(js.ServiceConfig{Store: store, Cluster: cluster})
	srv := httptest.NewServer(svc.Handler()) // 127.0.0.1, port 0
	defer srv.Close()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	cluster.Start(ctx)
	defer cluster.Stop()
	c := &client{base: srv.URL, http: &http.Client{Timeout: 10 * time.Second,
		Transport: &http.Transport{MaxIdleConnsPerHost: cfg.Clients * 2}}}

	// Wait until every partition has an owner and all 3 nodes hold some
	// (the first node to tick grabs everything; the rebalance spreads it).
	deadline := time.Now().Add(10 * time.Second)
	for {
		st, err := c.getStats()
		if err != nil {
			return res, err
		}
		owned := 0
		for _, n := range st.OwnedByNode {
			owned += n
		}
		if owned == 64 && len(st.OwnedByNode) == 3 {
			res.OwnedBefore = st.OwnedByNode
			break
		}
		if time.Now().After(deadline) {
			return res, fmt.Errorf("partitions never all owned: %v", st.OwnedByNode)
		}
		time.Sleep(20 * time.Millisecond)
	}
	begin := time.Now()

	// Cron jobs: every second, with seconds field. A failover may take longer
	// than a second (the lease, plus the wait until a node next looks at it),
	// and then one commit catches up two or more seconds of the same job.
	// They must be allowed to overlap: under the default, forbid, the store
	// would rightly skip the second one, and the check below wants them all.
	cronIDs := make([]string, cfg.Cron)
	for i := range cronIDs {
		code, data, err := c.do(http.MethodPost, "/v1/jobs", map[string]any{
			"tenant": fmt.Sprintf("cron-%d", i%3), "name": fmt.Sprintf("tick-%d", i), "cron": "* * * * * *",
			"concurrency": js.ConcurrencyAllow,
			"work":        map[string]any{"duration_ms": 20}}, nil)
		if err != nil || code != http.StatusCreated {
			return res, fmt.Errorf("create cron job: %d %v %s", code, err, data)
		}
		var jr js.JobResponse
		_ = json.Unmarshal(data, &jr)
		cronIDs[i] = jr.JobID
	}

	// One-off jobs from concurrent clients.
	type created struct {
		id   string
		key  string
		fail int
	}
	jobs := make([]created, cfg.OneOff)
	var wg sync.WaitGroup
	var mu sync.Mutex
	next := 0
	crashAt := cfg.OneOff / 3
	crashed := make(chan struct{})
	for w := 0; w < cfg.Clients; w++ {
		wg.Add(1)
		go func(w int) {
			defer wg.Done()
			rng := rand.New(rand.NewPCG(cfg.Seed, uint64(w)+1))
			for {
				mu.Lock()
				i := next
				next++
				mu.Unlock()
				if i >= cfg.OneOff {
					return
				}
				if i == crashAt {
					code, _, err := c.do(http.MethodPost, "/v1/admin/nodes/sched-1/crash", nil, nil)
					if err != nil || code != http.StatusOK {
						mu.Lock()
						res.Problems = append(res.Problems, fmt.Sprintf("crash sched-1: %d %v", code, err))
						mu.Unlock()
					}
					mu.Lock()
					res.FailoverAt = time.Since(begin)
					mu.Unlock()
					close(crashed)
				}
				work := map[string]any{"duration_ms": rng.IntN(10)}
				switch u := rng.IntN(100); {
				case u < 10:
					work["fail_attempts"] = 1
				case u < 13:
					work["crash_attempts"] = 1
				}
				body := map[string]any{"tenant": fmt.Sprintf("tenant-%02d", rng.IntN(20)),
					"name": fmt.Sprintf("once-%d", i), "run_in_ms": 300 + rng.IntN(1700), "work": work,
					"max_attempts": 4}
				key := fmt.Sprintf("client-%d-job-%d", w, i)
				hdr := map[string]string{"Idempotency-Key": key, js.HeaderRequestID: fmt.Sprintf("lt-%d", i)}
				code, data, err := c.do(http.MethodPost, "/v1/jobs", body, hdr)
				var jr js.JobResponse
				if err == nil {
					err = json.Unmarshal(data, &jr)
				}
				mu.Lock()
				res.CreateRequests++
				if err != nil || code != http.StatusCreated {
					res.BadStatus++
					res.Problems = append(res.Problems, fmt.Sprintf("create %d: %d %v", i, code, err))
				}
				jobs[i] = created{id: jr.JobID, key: key}
				mu.Unlock()
				if i%20 == 0 { // a client retry after a lost response: same key, same job
					code, data, err := c.do(http.MethodPost, "/v1/jobs", body, hdr)
					var again js.JobResponse
					if err == nil {
						_ = json.Unmarshal(data, &again)
					}
					mu.Lock()
					res.Replays++
					res.CreateRequests++
					if err == nil && code == http.StatusOK && again.JobID == jr.JobID {
						res.ReplayedOK++
					} else {
						res.Problems = append(res.Problems, fmt.Sprintf("replay %d: %d %v %s/%s", i, code, err, again.JobID, jr.JobID))
					}
					mu.Unlock()
				}
			}
		}(w)
	}
	wg.Wait()
	res.CreateElapsed = time.Since(begin)
	if res.CreateElapsed > 0 {
		res.CreateRPS = Round1(float64(res.CreateRequests) / res.CreateElapsed.Seconds())
	}
	if cfg.OneOff > crashAt {
		<-crashed
	}
	c.mu.Lock()
	lat := append([]float64(nil), c.lat...)
	c.mu.Unlock()
	sort.Float64s(lat)
	res.P50Ms, res.P95Ms, res.P99Ms = pctF(lat, 50), pctF(lat, 95), pctF(lat, 99)

	// Look at ownership while sched-1 is down, then bring it back.
	time.Sleep(cfg.LeaseTTL + 500*time.Millisecond)
	st, err := c.getStats()
	if err != nil {
		return res, err
	}
	res.OwnedAfterCrash = st.OwnedByNode
	if _, ok := st.OwnedByNode["sched-1"]; ok {
		res.Problems = append(res.Problems, "sched-1 still owns partitions after its lease expired")
	}
	if code, _, err := c.do(http.MethodPost, "/v1/admin/nodes/sched-1/restart", nil, nil); err != nil || code != http.StatusOK {
		res.Problems = append(res.Problems, fmt.Sprintf("restart sched-1: %d %v", code, err))
	}

	// Let the cron jobs run for their span, then pause them.
	if rest := time.Duration(cfg.CronSecs)*time.Second - time.Since(begin); rest > 0 {
		time.Sleep(rest)
	}
	for _, id := range cronIDs {
		if code, _, err := c.do(http.MethodPost, "/v1/jobs/"+id+"/pause", nil, nil); err != nil || code != http.StatusOK {
			res.Problems = append(res.Problems, fmt.Sprintf("pause %s: %d %v", id, code, err))
		}
	}

	// Wait for the system to drain.
	deadline = time.Now().Add(30 * time.Second)
	for {
		if st, err = c.getStats(); err != nil {
			return res, err
		}
		if st.Queued == 0 && st.Delayed == 0 && st.Running == 0 {
			break
		}
		if time.Now().After(deadline) {
			res.Problems = append(res.Problems, fmt.Sprintf("did not drain: queued %d delayed %d running %d", st.Queued, st.Delayed, st.Running))
			break
		}
		time.Sleep(50 * time.Millisecond)
	}
	res.Elapsed = time.Since(begin)

	// Check every one-off job: exactly one run, succeeded.
	var lateness []float64
	type runsResp struct {
		Runs []js.RunResponse `json:"runs"`
	}
	for i, j := range jobs {
		if j.id == "" {
			continue
		}
		var rr runsResp
		if err := c.getJSON("/v1/jobs/"+j.id+"/runs", &rr); err != nil {
			return res, err
		}
		if len(rr.Runs) == 1 && rr.Runs[0].State == js.RunSucceeded {
			res.OneOffOK++
			if rr.Runs[0].Attempt > 1 {
				res.CrashRedeliver++
			}
		} else {
			res.OneOffWrong++
			if len(res.Problems) < 20 {
				res.Problems = append(res.Problems, fmt.Sprintf("one-off %d (%s): %d runs", i, j.id, len(rr.Runs)))
			}
		}
		for _, r := range rr.Runs {
			if r.LatenessMs != nil {
				lateness = append(lateness, *r.LatenessMs)
			}
		}
	}
	// Check every cron job: one run per second, no gaps, no duplicates.
	for _, id := range cronIDs {
		var rr runsResp
		if err := c.getJSON("/v1/jobs/"+id+"/runs?limit=200", &rr); err != nil {
			return res, err
		}
		seen := map[int64]int{}
		var lo, hi int64
		for k, r := range rr.Runs {
			s := r.ScheduledAt.Unix()
			seen[s]++
			if k == 0 || s < lo {
				lo = s
			}
			if k == 0 || s > hi {
				hi = s
			}
			if r.State != js.RunSucceeded {
				res.Problems = append(res.Problems, fmt.Sprintf("cron %s run %s: %s", id, r.ScheduledAt.Format("15:04:05"), r.State))
			}
			if r.LatenessMs != nil {
				lateness = append(lateness, *r.LatenessMs)
			}
		}
		res.CronFires += len(rr.Runs)
		for s := lo; s <= hi && len(rr.Runs) > 0; s++ {
			switch seen[s] {
			case 0:
				res.CronGaps++
			case 1:
			default:
				res.CronDuplicates += seen[s] - 1
			}
		}
	}
	sort.Float64s(lateness)
	res.Lateness = Pcts{N: len(lateness), P50: Round3(pctF(lateness, 50)), P95: Round3(pctF(lateness, 95)),
		P99: Round3(pctF(lateness, 99)), Max: Round3(pctF(lateness, 100))}
	res.MaxLatenessMs = res.Lateness.Max

	var audit js.Audit
	if err := c.getJSON("/v1/audit", &audit); err != nil {
		return res, err
	}
	res.EffectKeys, res.AppliedTwice = audit.EffectKeys, audit.AppliedTwice

	// Cross-check the Prometheus metrics.
	_, metrics, err := c.do(http.MethodGet, "/metrics", nil, nil)
	if err != nil {
		return res, err
	}
	res.MetricsStarted = sumMetric(string(metrics), "runs_started_total")
	res.MetricsFinished = sumMetric(string(metrics), `runs_finished_total{state="succeeded"}`)
	res.Retries = sumMetric(string(metrics), "run_retries_total")
	c.mu.Lock()
	res.Requests = c.n
	c.mu.Unlock()

	if res.OneOffWrong > 0 {
		res.Problems = append(res.Problems, fmt.Sprintf("%d one-off jobs did not run exactly once", res.OneOffWrong))
	}
	if res.AppliedTwice > 0 {
		res.Problems = append(res.Problems, fmt.Sprintf("%d effects applied more than once", res.AppliedTwice))
	}
	if want := res.OneOffOK + res.CronFires; res.EffectKeys != want {
		res.Problems = append(res.Problems, fmt.Sprintf("effect keys %d, want %d", res.EffectKeys, want))
	}
	if res.CronGaps > 0 || res.CronDuplicates > 0 {
		res.Problems = append(res.Problems, fmt.Sprintf("cron: %d gaps, %d duplicates", res.CronGaps, res.CronDuplicates))
	}
	if minFires := cfg.Cron * (cfg.CronSecs - 1); res.CronFires < minFires {
		res.Problems = append(res.Problems, fmt.Sprintf("cron fired %d times, want at least %d", res.CronFires, minFires))
	}
	if res.MaxLatenessMs > float64(LatenessBound.Milliseconds()) {
		res.Problems = append(res.Problems, fmt.Sprintf("max lateness %.0f ms over the %v bound", res.MaxLatenessMs, LatenessBound))
	}
	if int(res.MetricsFinished) != res.OneOffOK+res.CronFires {
		res.Problems = append(res.Problems, fmt.Sprintf("metrics: %v succeeded runs, want %d", res.MetricsFinished, res.OneOffOK+res.CronFires))
	}
	return res, nil
}

func pctF(sorted []float64, p float64) float64 {
	if len(sorted) == 0 {
		return 0
	}
	i := int(float64(len(sorted)-1) * p / 100)
	return sorted[i]
}

// sumMetric adds every sample whose line starts with prefix.
func sumMetric(text, prefix string) float64 {
	total := 0.0
	for _, line := range strings.Split(text, "\n") {
		if !strings.HasPrefix(line, prefix) {
			continue
		}
		rest := line[len(prefix):]
		if len(rest) > 0 && rest[0] != ' ' && rest[0] != '{' {
			continue // a longer metric name
		}
		f := strings.Fields(line)
		if v, err := strconv.ParseFloat(f[len(f)-1], 64); err == nil {
			total += v
		}
	}
	return total
}

// HTTPReport formats the result.
func HTTPReport(r HTTPResult) string {
	var b strings.Builder
	fmt.Fprintf(&b, "clients %d, one-off jobs %d (10%% fail once, 3%% crash after the effect), cron jobs %d every second for %d s\n",
		r.Config.Clients, r.Config.OneOff, r.Config.Cron, r.Config.CronSecs)
	fmt.Fprintf(&b, "scheduler node sched-1 crashed through the admin API %.2f s in (a third of the way through the creates), restarted %.1f s later\n", r.FailoverAt.Seconds(), (r.Config.LeaseTTL + 500*time.Millisecond).Seconds())
	fmt.Fprintf(&b, "partitions by owner: before %v, after the crash %v\n", r.OwnedBefore, r.OwnedAfterCrash)
	t := &Table{Head: []string{"check", "result"}}
	t.Add("one-off jobs with exactly one succeeded run", fmt.Sprintf("%d of %d", r.OneOffOK, r.Config.OneOff))
	t.Add("idempotent create replays (same Idempotency-Key, same job)", fmt.Sprintf("%d of %d", r.ReplayedOK, r.Replays))
	t.Add("cron fires (gaps, duplicates)", fmt.Sprintf("%d (%d, %d)", r.CronFires, r.CronGaps, r.CronDuplicates))
	t.Add("effects applied / applied twice", fmt.Sprintf("%d / %d", r.EffectKeys, r.AppliedTwice))
	t.Add("retries (run_retries_total)", fmt.Sprintf("%.0f", r.Retries))
	t.Add("lateness p50 / p95 / p99 / max (ms)", fmt.Sprintf("%.1f / %.1f / %.1f / %.1f (bound %v)", r.Lateness.P50, r.Lateness.P95, r.Lateness.P99, r.Lateness.Max, LatenessBound))
	t.Add("metrics agree (runs_finished_total succeeded)", fmt.Sprintf("%.0f", r.MetricsFinished))
	b.WriteString(t.String())
	fmt.Fprintf(&b, "speed (machine dependent): %d requests in %.2f s, create phase %.0f req/s, create p50 %.2f ms, p95 %.2f ms, p99 %.2f ms\n",
		r.Requests, r.Elapsed.Seconds(), r.CreateRPS, r.P50Ms, r.P95Ms, r.P99Ms)
	if r.OK() {
		b.WriteString("PASS: every due run executed exactly once, lateness within bound\n")
	} else {
		fmt.Fprintf(&b, "FAIL: %d problems\n", len(r.Problems))
		for i, p := range r.Problems {
			if i == 15 {
				break
			}
			fmt.Fprintln(&b, " -", p)
		}
	}
	return b.String()
}
