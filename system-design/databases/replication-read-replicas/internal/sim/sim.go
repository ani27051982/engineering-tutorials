// Package sim is the deterministic load test of the lesson: a discrete-event
// simulation on a virtual clock that drives the real cluster (WAL, group
// commit, shipping, acks, apply, router, leases, failover) with a modelled
// workload: Poisson arrivals, a read/write mix, Zipf-skewed keys, client
// sessions that re-read what they wrote, and node CPU modelled as a pool of
// workers with a bounded queue (a read that would wait longer is shed).
//
// Four experiments, each a table in make load-test and a golden file:
//
//	write latency  write-heavy mix, 1/3/7 replicas x async/semisync/quorum
//	read scaling   read-heavy mix, 0/1/3/7 replicas behind a lag-aware router
//	routing        3 replicas, one in another region: stale reads per policy
//	failover       the primary crashes mid-load: writes lost and failover time per mode
//
// Same seed, same numbers, on any machine.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"errors"
	"fmt"
	"math"
	"math/rand/v2"
	"sort"
	"strings"
	"time"

	repl "tutorials/system-design/databases/replication-read-replicas"
)

// Workload is the traffic.
type Workload struct {
	Name       string        `json:"name"`
	OpsPerSec  float64       `json:"ops_per_s"`
	WriteFrac  float64       `json:"write_fraction"`
	Keys       int           `json:"keys"`
	ZipfS      float64       `json:"zipf_s"`
	Sessions   int           `json:"sessions"`
	OwnKeyFrac float64       `json:"own_key_read_fraction"` // reads of a key the session wrote recently
	ValueBytes int           `json:"value_bytes"`
	Duration   time.Duration `json:"-"`
	Warmup     time.Duration `json:"-"`
}

// Capacity models one database server's CPU: Workers requests at a time,
// each read costs ReadCost and each write WriteCost (before the WAL), and a
// request that would queue longer than MaxQueue is shed.
type Capacity struct {
	Workers   int           `json:"workers"`
	ReadCost  time.Duration `json:"-"`
	WriteCost time.Duration `json:"-"`
	MaxQueue  time.Duration `json:"-"`
}

// DefaultCapacity: 16 workers, 2 ms per read (8,000 reads/s per node),
// 0.2 ms of CPU per write, 50 ms queue.
var DefaultCapacity = Capacity{Workers: 16, ReadCost: 2 * time.Millisecond, WriteCost: 200 * time.Microsecond,
	MaxQueue: 50 * time.Millisecond}

// Setup is one configuration (one row of a table).
type Setup struct {
	Name         string
	N            int             // replicas (StandardReplicas(N) unless Specs is set)
	Specs        []repl.NodeSpec // replica placement, overrides N
	Mode         repl.Mode
	Policy       repl.Policy
	LagThreshold time.Duration
	CrashAt      time.Duration // crash the primary this long after warm-up (0: never)
	LeaseTTL     time.Duration
	Seed         uint64
}

// Result is one row.
type Result struct {
	Name     string `json:"name"`
	Replicas int    `json:"replicas"`
	Mode     string `json:"mode"`
	Policy   string `json:"policy"`

	Writes         int     `json:"writes_acked"`
	WritesPerSec   float64 `json:"writes_per_s"`
	WriteP50       float64 `json:"write_p50_ms"`
	WriteP95       float64 `json:"write_p95_ms"`
	WriteP99       float64 `json:"write_p99_ms"`
	WriteErrors    int     `json:"write_errors"`    // refused (no primary, fenced): retried; or dropped, the primary's queue was full
	WriteUnknown   int     `json:"write_unknown"`   // outcome unknown (crash, timeout): not retried
	WriteDegraded  int     `json:"writes_degraded"` // semisync gave up waiting
	Reads          int     `json:"reads_served"`
	ReadsPerSec    float64 `json:"reads_per_s"`
	ReadsShed      int     `json:"reads_shed"`
	ReadP50        float64 `json:"read_p50_ms"`
	ReadP99        float64 `json:"read_p99_ms"`
	StaleReads     int     `json:"stale_reads"` // older than the primary's value at that moment
	RYWViolations  int     `json:"read_your_writes_violations"`
	MonoViolations int     `json:"monotonic_violations"` // older than what the session read before
	Fallbacks      int     `json:"primary_fallbacks"`
	PrimaryReads   int     `json:"reads_on_primary"`
	MaxLagBytes    uint64  `json:"max_lag_bytes"`
	MaxLagMs       float64 `json:"max_lag_ms"`
	MeanLagMs      float64 `json:"mean_worst_lag_ms"`
	WALMBPerSec    float64 `json:"wal_mb_per_s"`

	// Failover runs only.
	AckedLost     int     `json:"acked_writes_lost,omitempty"`
	ElectedAfter  float64 `json:"elected_after_ms,omitempty"`
	FailoverMs    float64 `json:"failover_ms,omitempty"` // crash to the first write acknowledged by the new primary
	RewoundAcked  int     `json:"rewound_acked,omitempty"`
	FailoverEpoch uint64  `json:"epoch_after,omitempty"`
}

func key(i int) string { return fmt.Sprintf("user:%05d", i) }

type zipf struct{ cdf []float64 }

func newZipf(n int, s float64) *zipf {
	z := &zipf{cdf: make([]float64, n)}
	sum := 0.0
	for i := 0; i < n; i++ {
		sum += 1 / math.Pow(float64(i+1), s)
		z.cdf[i] = sum
	}
	for i := range z.cdf {
		z.cdf[i] /= sum
	}
	return z
}

func (z *zipf) sample(r *rand.Rand) int {
	u := r.Float64()
	return sort.SearchFloat64s(z.cdf, u)
}

type pool struct{ free []time.Time }

func newPool(n int) *pool { return &pool{free: make([]time.Time, n)} }

// take reserves a worker for cost from now; it returns when the work ends,
// or false if it would have to queue longer than maxQ.
func (p *pool) take(now time.Time, cost, maxQ time.Duration) (time.Time, bool) {
	best := 0
	for i := range p.free {
		if p.free[i].Before(p.free[best]) {
			best = i
		}
	}
	start := p.free[best]
	if start.Before(now) {
		start = now
	}
	if start.Sub(now) > maxQ {
		return time.Time{}, false
	}
	p.free[best] = start.Add(cost)
	return p.free[best], true
}

type session struct {
	s      repl.Session
	own    map[string]uint64 // key -> LSN of the session's own acknowledged write
	recent []string
	seen   map[string]uint64 // key -> newest version the session has read
}

func (ss *session) wrote(k string, lsn uint64) {
	ss.s.Wrote(lsn)
	if _, ok := ss.own[k]; !ok {
		ss.recent = append(ss.recent, k)
		if len(ss.recent) > 8 {
			delete(ss.own, ss.recent[0])
			ss.recent = ss.recent[1:]
		}
	}
	ss.own[k] = lsn
}

func ms(d time.Duration) float64 { return math.Round(float64(d.Microseconds())/10) / 100 }

func round(v float64, digits int) float64 {
	p := math.Pow(10, float64(digits))
	return math.Round(v*p) / p
}

// Run runs one setup under one workload.
func Run(w Workload, st Setup, capa Capacity) Result {
	specs := st.Specs
	if specs == nil {
		specs = repl.StandardReplicas(st.N)
	}
	seed := st.Seed
	if seed == 0 {
		seed = 42
	}
	c := repl.New(repl.Config{Replicas: specs, Mode: st.Mode, LeaseTTL: st.LeaseTTL, Seed: seed})
	rows := make(map[string]string, w.Keys)
	val := strings.Repeat("x", w.ValueBytes)
	for i := 0; i < w.Keys; i++ {
		rows[key(i)] = val
	}
	c.Load(rows)
	rng := rand.New(rand.NewPCG(seed, 99))
	z := newZipf(w.Keys, w.ZipfS)
	rt := &repl.Router{LagThreshold: st.LagThreshold}
	pols := map[string]*pool{}
	for _, id := range c.Nodes() {
		pols[id] = newPool(capa.Workers)
	}
	sess := make([]*session, w.Sessions)
	for i := range sess {
		sess[i] = &session{s: repl.Session{ID: fmt.Sprint(i)}, own: map[string]uint64{}, seen: map[string]uint64{}}
	}
	start := c.Now()
	from := start.Add(w.Warmup)
	end := from.Add(w.Duration)
	crashAt := time.Time{}
	if st.CrashAt > 0 {
		crashAt = from.Add(st.CrashAt)
	}
	res := Result{Name: st.Name, Replicas: len(specs), Mode: st.Mode.String(), Policy: string(st.Policy)}
	var wlat, rlat []float64
	var acked []*repl.Commit
	var firstNew time.Time
	var lagSum float64
	var lagN int
	shipped0 := uint64(0)

	var sched *repl.Sched
	c.Do(func(s *repl.Sched) { sched = s })
	measured := func(t time.Time) bool { return !t.Before(from) && t.Before(end) }

	var write func(ss *session, k string, arrived time.Time, attempt int)
	write = func(ss *session, k string, arrived time.Time, attempt int) {
		now := sched.Now()
		target := c.PrimaryLocked()
		done, ok := pols[target].take(now, capa.WriteCost, capa.MaxQueue)
		if !ok {
			if measured(arrived) {
				res.WriteErrors++
			}
			return
		}
		sched.At(done, func() {
			c.WriteLocked(target, k, val, st.Mode, func(cm *repl.Commit) {
				switch {
				case cm.Err == nil:
					ss.wrote(k, cm.LSN)
					acked = append(acked, cm)
					if cm.Epoch > 1 && firstNew.IsZero() {
						firstNew = cm.Done
					}
					if measured(arrived) {
						res.Writes++
						wlat = append(wlat, ms(cm.Done.Sub(arrived)))
						if cm.Degraded {
							res.WriteDegraded++
						}
					}
				case errors.Is(cm.Err, repl.ErrNodeDown), errors.Is(cm.Err, repl.ErrNotPrimary),
					errors.Is(cm.Err, repl.ErrLeaseExpired):
					// Refused before anything was written: safe to retry
					// against whoever is primary after a jittered backoff.
					if measured(arrived) {
						res.WriteErrors++
					}
					if sched.Now().Sub(arrived) < 10*time.Second {
						back := time.Duration(10<<min(attempt, 5)) * time.Millisecond
						back = time.Duration(rng.Float64() * float64(back))
						sched.After(back, func() { write(ss, k, arrived, attempt+1) })
					}
				default:
					if measured(arrived) {
						res.WriteUnknown++
					}
				}
			})
		})
	}

	read := func(ss *session, k string, arrived time.Time) {
		// The guarantees are about operations that finished before this read
		// started: a session's own write still in flight does not count.
		ownAt, wroteIt := ss.own[k]
		seenAt := ss.seen[k]
		d, err := rt.RouteLocked(c, st.Policy, &ss.s)
		if err != nil {
			if measured(arrived) {
				res.ReadsShed++
			}
			return
		}
		done, ok := pols[d.Node].take(sched.Now(), capa.ReadCost, capa.MaxQueue)
		if !ok {
			if measured(arrived) {
				res.ReadsShed++
			}
			return
		}
		sched.At(done, func() {
			r, err := c.ReadLocked(d.Node, k)
			if err != nil {
				if measured(arrived) {
					res.ReadsShed++
				}
				return
			}
			ss.s.Observe(r.Applied)
			if r.Version > ss.seen[k] {
				ss.seen[k] = r.Version
			}
			if !measured(arrived) {
				return
			}
			res.Reads++
			rlat = append(rlat, ms(done.Sub(arrived)))
			if d.Fallback {
				res.Fallbacks++
			}
			p := c.PrimaryLocked()
			if d.Node == p {
				res.PrimaryReads++
			}
			if pv, ok := c.ValueLocked(p, k); ok && r.Version < pv.LSN {
				res.StaleReads++
			}
			if wroteIt && r.Version < ownAt {
				res.RYWViolations++
			}
			if r.Version < seenAt {
				res.MonoViolations++
			}
		})
	}

	var arrive func()
	arrive = func() {
		now := sched.Now()
		if !now.Before(end) {
			return
		}
		sched.After(time.Duration(-math.Log(1-rng.Float64())/w.OpsPerSec*float64(time.Second)), arrive)
		ss := sess[rng.IntN(len(sess))]
		if rng.Float64() < w.WriteFrac {
			write(ss, key(z.sample(rng)), now, 0)
			return
		}
		k := key(z.sample(rng))
		if len(ss.recent) > 0 && rng.Float64() < w.OwnKeyFrac {
			k = ss.recent[rng.IntN(len(ss.recent))]
		}
		read(ss, k, now)
	}
	var sample func()
	sample = func() {
		now := sched.Now()
		if !now.Before(end) {
			return
		}
		sched.After(10*time.Millisecond, sample)
		if now.Before(from) {
			return
		}
		worst := 0.0
		for _, ns := range c.StatusLocked() {
			if ns.Role != "replica" || !ns.Up {
				continue
			}
			if ns.LagBytes > res.MaxLagBytes {
				res.MaxLagBytes = ns.LagBytes
			}
			worst = math.Max(worst, ns.LagSeconds*1000)
		}
		res.MaxLagMs = math.Max(res.MaxLagMs, worst)
		lagSum += worst
		lagN++
	}
	c.Do(func(s *repl.Sched) {
		s.At(start, arrive)
		s.At(start, sample)
	})
	c.RunUntil(from)
	shipped0 = c.Stats().WALBytesShipped
	if !crashAt.IsZero() {
		c.RunUntil(crashAt)
		_ = c.Crash(c.Primary())
	}
	c.RunUntil(end)
	shippedN := c.Stats().WALBytesShipped
	c.RunUntil(end.Add(12 * time.Second)) // let retries and failover finish

	secs := w.Duration.Seconds()
	res.WritesPerSec = round(float64(res.Writes)/secs, 0)
	res.ReadsPerSec = round(float64(res.Reads)/secs, 0)
	res.WriteP50 = repl.Percentile(wlat, 50)
	res.WriteP95 = repl.Percentile(wlat, 95)
	res.WriteP99 = repl.Percentile(wlat, 99)
	res.ReadP50 = repl.Percentile(rlat, 50)
	res.ReadP99 = repl.Percentile(rlat, 99)
	res.MaxLagMs = round(res.MaxLagMs, 2)
	if lagN > 0 {
		res.MeanLagMs = round(lagSum/float64(lagN), 2)
	}
	res.WALMBPerSec = round(float64(shippedN-shipped0)/secs/1e6, 2)
	if !crashAt.IsZero() {
		for _, cm := range acked {
			if c.IsLost(cm) {
				res.AckedLost++
			}
		}
		h := c.History()
		if len(h) > 1 {
			res.ElectedAfter = ms(h[1].At.Sub(crashAt))
		}
		if !firstNew.IsZero() {
			res.FailoverMs = ms(firstNew.Sub(crashAt))
		}
		res.RewoundAcked = c.Stats().RewoundAcked
		res.FailoverEpoch = c.Epoch()
	}
	return res
}

// RunAll runs every setup.
func RunAll(w Workload, setups []Setup) []Result {
	out := make([]Result, len(setups))
	for i, s := range setups {
		out[i] = Run(w, s, DefaultCapacity)
	}
	return out
}

// ---------------------------------------------------------------------------
// The four experiments.

// WriteHeavy: 10,000 ops/s, 70% writes, 100,000 keys.
var WriteHeavy = Workload{Name: "write-heavy", OpsPerSec: 10000, WriteFrac: 0.7, Keys: 100000, ZipfS: 0.9,
	Sessions: 1000, OwnKeyFrac: 0.2, ValueBytes: 100, Duration: 2 * time.Second, Warmup: 200 * time.Millisecond}

// ReadHeavy: 40,000 ops/s, 5% writes.
var ReadHeavy = Workload{Name: "read-heavy", OpsPerSec: 40000, WriteFrac: 0.05, Keys: 100000, ZipfS: 0.9,
	Sessions: 1000, OwnKeyFrac: 0.2, ValueBytes: 100, Duration: 2 * time.Second, Warmup: 200 * time.Millisecond}

// RoutingMix: 8,000 ops/s, 10% writes, 1,000 hot keys, sessions that
// re-read their own writes.
var RoutingMix = Workload{Name: "routing", OpsPerSec: 8000, WriteFrac: 0.1, Keys: 1000, ZipfS: 1.1,
	Sessions: 100, OwnKeyFrac: 0.3, ValueBytes: 100, Duration: 2 * time.Second, Warmup: 200 * time.Millisecond}

// FailoverMix: 5,000 ops/s, 80% writes; the primary crashes 1 s in.
var FailoverMix = Workload{Name: "failover", OpsPerSec: 5000, WriteFrac: 0.8, Keys: 100000, ZipfS: 0.9,
	Sessions: 1000, OwnKeyFrac: 0.2, ValueBytes: 100, Duration: 4 * time.Second, Warmup: 200 * time.Millisecond}

// WriteLatencySetups: 1, 3 and 7 replicas in each commit mode.
func WriteLatencySetups() []Setup {
	var out []Setup
	for _, n := range []int{1, 3, 7} {
		for _, m := range repl.Modes {
			out = append(out, Setup{Name: fmt.Sprintf("%v, %d replica%s", m, n, plural(n)), N: n, Mode: m,
				Policy: repl.PolicyLagAware, LagThreshold: time.Second})
		}
	}
	return out
}

// ReadScalingSetups: 0, 1, 3 and 7 replicas behind a lag-aware router.
func ReadScalingSetups() []Setup {
	var out []Setup
	for _, n := range []int{0, 1, 3, 7} {
		name := fmt.Sprintf("%d replica%s", n, plural(n))
		if n == 0 {
			name = "primary only"
		}
		out = append(out, Setup{Name: name, N: n, Mode: repl.Async, Policy: repl.PolicyLagAware, LagThreshold: time.Second})
	}
	return out
}

// RoutingReplicas: replica-1 in the primary's zone (well under 1 ms
// behind), replica-2 in another zone and busy (it applies 5 ms late),
// replica-3 in another region (about 37 ms behind).
func RoutingReplicas() []repl.NodeSpec {
	return []repl.NodeSpec{
		{ID: "replica-1", Zone: "us-east-1a", Region: "us-east-1"},
		{ID: "replica-2", Zone: "us-east-1b", Region: "us-east-1", ApplyDelay: 5 * time.Millisecond},
		{ID: "replica-3", Zone: "eu-west-1a", Region: "eu-west-1"},
	}
}

// RoutingSetups: every read policy on the same three replicas.
func RoutingSetups() []Setup {
	var out []Setup
	for _, p := range []repl.Policy{repl.PolicyAny, repl.PolicyLagAware, repl.PolicySession, repl.PolicyPinned,
		repl.PolicyLSNFloor, repl.PolicyPrimary} {
		name := string(p)
		if p == repl.PolicyLagAware {
			name = "lag-aware (10 ms)"
		}
		out = append(out, Setup{Name: name, Specs: RoutingReplicas(), Mode: repl.Async, Policy: p,
			LagThreshold: 10 * time.Millisecond})
	}
	return out
}

// FailoverSetups: the primary crashes 1 s after warm-up.
func FailoverSetups() []Setup {
	far := []repl.NodeSpec{
		{ID: "replica-1", Zone: "us-west-2a", Region: "us-west-2"},
		{ID: "replica-2", Zone: "us-west-2b", Region: "us-west-2"},
		{ID: "replica-3", Zone: "us-west-2c", Region: "us-west-2"},
	}
	return []Setup{
		{Name: "async, 3 replicas", N: 3, Mode: repl.Async, Policy: repl.PolicyLagAware, CrashAt: time.Second},
		{Name: "semisync, 3 replicas", N: 3, Mode: repl.SemiSync, Policy: repl.PolicyLagAware, CrashAt: time.Second},
		{Name: "quorum, 3 replicas", N: 3, Mode: repl.Quorum, Policy: repl.PolicyLagAware, CrashAt: time.Second},
		{Name: "async, 3 replicas in another region", Specs: far, Mode: repl.Async, Policy: repl.PolicyLagAware,
			CrashAt: time.Second},
		{Name: "quorum, 3 replicas, lease 500 ms", N: 3, Mode: repl.Quorum, Policy: repl.PolicyLagAware,
			CrashAt: time.Second, LeaseTTL: 500 * time.Millisecond},
	}
}

func plural(n int) string {
	if n == 1 {
		return ""
	}
	return "s"
}

// ---------------------------------------------------------------------------
// Tables.

// Table renders results as a Markdown table for one experiment kind:
// "write", "read", "routing" or "failover".
func Table(rs []Result, kind string) string {
	var b strings.Builder
	row := func(cells ...string) { b.WriteString("| " + strings.Join(cells, " | ") + " |\n") }
	f := func(v float64) string { return fmt.Sprintf("%.2f", v) }
	n := func(v int) string { return fmt.Sprint(v) }
	switch kind {
	case "write":
		row("configuration", "writes/s", "p50 ms", "p95 ms", "p99 ms", "degraded", "max lag", "max lag ms", "WAL MB/s")
		row("---", "---", "---", "---", "---", "---", "---", "---", "---")
		for _, r := range rs {
			row(r.Name, fmt.Sprintf("%.0f", r.WritesPerSec), f(r.WriteP50), f(r.WriteP95), f(r.WriteP99),
				n(r.WriteDegraded), fmt.Sprintf("%d B", r.MaxLagBytes), f(r.MaxLagMs), f(r.WALMBPerSec))
		}
	case "read":
		row("configuration", "reads served/s", "shed", "read p50 ms", "read p99 ms", "on primary", "writes/s", "writes dropped", "write p99 ms")
		row("---", "---", "---", "---", "---", "---", "---", "---", "---")
		for _, r := range rs {
			row(r.Name, fmt.Sprintf("%.0f", r.ReadsPerSec), n(r.ReadsShed), f(r.ReadP50), f(r.ReadP99), n(r.PrimaryReads),
				fmt.Sprintf("%.0f", r.WritesPerSec), n(r.WriteErrors), f(r.WriteP99))
		}
	case "routing":
		row("policy", "reads", "stale vs primary", "read-your-writes violations", "monotonic violations", "primary fallbacks", "read p99 ms")
		row("---", "---", "---", "---", "---", "---", "---")
		for _, r := range rs {
			row(r.Name, n(r.Reads), fmt.Sprintf("%d (%.1f%%)", r.StaleReads, pct(r.StaleReads, r.Reads)), n(r.RYWViolations),
				n(r.MonoViolations), fmt.Sprintf("%d (%.1f%%)", r.Fallbacks, pct(r.Fallbacks, r.Reads)), f(r.ReadP99))
		}
	case "failover":
		row("configuration", "acked writes lost", "elected after ms", "first new write ms", "refused, retried", "unknown outcome", "write p99 ms", "reads refused")
		row("---", "---", "---", "---", "---", "---", "---", "---")
		for _, r := range rs {
			row(r.Name, n(r.AckedLost), f(r.ElectedAfter), f(r.FailoverMs), n(r.WriteErrors), n(r.WriteUnknown), f(r.WriteP99),
				n(r.ReadsShed))
		}
	}
	return b.String()
}

func pct(a, b int) float64 {
	if b == 0 {
		return 0
	}
	return 100 * float64(a) / float64(b)
}
