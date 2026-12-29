// The scenarios behind `make load-test` and the golden files: approach
// comparison, accuracy against node count and sync interval, store outage
// with each fail mode, clock skew, retry storms, fair sharing, partitioning
// and the lost-update anomaly.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"container/heap"
	"math/rand"
	"strconv"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
	"tutorials/system-design/rate-limiting/distributed"
)

// The tenant policy used everywhere: 1,000 requests per second, bursts of 200.
const (
	TenantRate  = 1000
	TenantBurst = 200
)

// TenantPolicy is the GCRA form of the tenant limit.
var TenantPolicy = ratelimit.NewGCRAPolicy(TenantRate, TenantBurst)

const seed = 20260101

func gcraRef(c ratelimit.Clock) ratelimit.Limiter {
	return ratelimit.NewGCRA(TenantBurst, TenantRate, c)
}
func windowRef(c ratelimit.Clock) ratelimit.Limiter {
	return ratelimit.NewFixedWindow(TenantRate, time.Second, c)
}

// The setups, one constructor per approach.

func localSplit(nodes int) Setup {
	return Setup{Name: "local-split", Reference: gcraRef, Bound: TenantRate + TenantBurst,
		Build: func(f *Fleet, i int) distributed.Strategy {
			return distributed.NewLocalSplit(TenantPolicy, nodes, NodeClock{f.Clock, f.Skew[i]})
		}}
}

func centralCounter(clientTime bool) Setup {
	return Setup{Name: "central-counter", Reference: windowRef, Bound: TenantRate,
		Build: func(f *Fleet, i int) distributed.Strategy {
			return &distributed.CentralCounter{G: f.Guards[i], Limit: TenantRate, Window: time.Second, ClientTime: clientTime}
		}}
}

func localSync(every time.Duration, share float64) Setup {
	return Setup{Name: "local-sync", Reference: gcraRef, Bound: TenantRate + TenantBurst, SyncEvery: every,
		Build: func(f *Fleet, i int) distributed.Strategy {
			return &distributed.LocalSync{G: f.Guards[i], Policy: TenantPolicy, Interval: every, Share: share}
		}}
}

func centralGCRA(cacheDenials, clientTime bool) Setup {
	name := "central-gcra"
	if cacheDenials {
		name += "-deny-cache"
	}
	return Setup{Name: name, Reference: gcraRef, Bound: TenantRate + TenantBurst,
		Build: func(f *Fleet, i int) distributed.Strategy {
			return &distributed.CentralGCRA{G: f.Guards[i], Policy: TenantPolicy, CacheDenials: cacheDenials,
				ClientTime: clientTime}
		}}
}

// HotAbove is the per-node rate above which the hybrid treats a key as hot.
const HotAbove = 400

func hybrid(nodes int) Setup {
	return Setup{Name: "hybrid-hot-keys-local", Reference: gcraRef, Bound: TenantRate + TenantBurst,
		SyncEvery: 100 * time.Millisecond,
		Build: func(f *Fleet, i int) distributed.Strategy {
			return &distributed.Hybrid{
				Exact:    &distributed.CentralGCRA{G: f.Guards[i], Policy: TenantPolicy},
				Approx:   &distributed.LocalSync{G: f.Guards[i], Policy: TenantPolicy, Interval: 100 * time.Millisecond, Share: 1},
				HotAbove: HotAbove,
			}
		}}
}

// ---------------------------------------------------------------------------
// 1. Approach comparison
// ---------------------------------------------------------------------------

// CompareNodes and CompareDuration size the approach comparison.
const (
	CompareNodes    = 8
	CompareDuration = 30 * time.Second
)

// Compare runs every approach on the same bursty multi-tenant traffic over
// CompareNodes gateway nodes. Half of each tenant's traffic sticks to one
// node, as it does behind a load balancer that reuses connections.
func Compare() []Outcome {
	tenants := StandardTenants()
	reqs := Generate(Workload{Tenants: tenants, Duration: CompareDuration, Nodes: CompareNodes, Sticky: 0.5, Seed: seed})
	setups := []Setup{
		localSplit(CompareNodes),
		centralCounter(false),
		localSync(100*time.Millisecond, 1),
		centralGCRA(false, false),
		centralGCRA(true, false),
		hybrid(CompareNodes),
	}
	setups[2].Name = "local-sync-100ms"
	out := make([]Outcome, 0, len(setups))
	for _, s := range setups {
		out = append(out, Run(s, tenants, CompareNodes, reqs, CompareDuration, seed))
	}
	return out
}

// ---------------------------------------------------------------------------
// 2. Accuracy of local buckets with sync against nodes and sync interval
// ---------------------------------------------------------------------------

// GridPoint is one cell of the accuracy grid.
type GridPoint struct {
	Mode         string  `json:"mode"` // optimistic (share 1) or split (share 1/N)
	Nodes        int     `json:"nodes"`
	SyncMs       int64   `json:"sync_ms"`
	AccuracyPct  float64 `json:"accuracy_pct"`
	Worst1sPct   float64 `json:"worst_1s_pct"`
	StoreOpsPerS float64 `json:"store_ops_per_s"`
}

// GridDuration is the length of each grid run.
const GridDuration = 20 * time.Second

// GridNodes and GridSync are the axes of the accuracy grid.
var (
	GridNodes = []int{1, 4, 16}
	GridSync  = []time.Duration{10 * time.Millisecond, 100 * time.Millisecond, time.Second}
)

// AccuracyGrid measures local-sync accuracy for every node count and sync
// interval, in both share modes, plus the central GCRA for comparison.
func AccuracyGrid() []GridPoint {
	tenants := StandardTenants()
	var out []GridPoint
	for _, n := range GridNodes {
		reqs := Generate(Workload{Tenants: tenants, Duration: GridDuration, Nodes: n, Sticky: 0.5, Seed: seed + int64(n)})
		for _, mode := range []string{"optimistic", "split"} {
			for _, every := range GridSync {
				share := 1.0
				if mode == "split" {
					share = 1 / float64(n)
				}
				o := Run(localSync(every, share), tenants, n, reqs, GridDuration, seed)
				out = append(out, GridPoint{Mode: mode, Nodes: n, SyncMs: every.Milliseconds(), AccuracyPct: o.AccuracyPct,
					Worst1sPct: o.Worst1sPct, StoreOpsPerS: o.StoreOpsPerS})
			}
		}
		o := Run(centralGCRA(false, false), tenants, n, reqs, GridDuration, seed)
		out = append(out, GridPoint{Mode: "central-gcra", Nodes: n, AccuracyPct: o.AccuracyPct, Worst1sPct: o.Worst1sPct,
			StoreOpsPerS: o.StoreOpsPerS})
	}
	return out
}

// ---------------------------------------------------------------------------
// 3. Store outage: timeout, breaker and fail mode
// ---------------------------------------------------------------------------

// Outage window inside the 30 s run.
const (
	OutageFrom = 10 * time.Second
	OutageTo   = 15 * time.Second
)

// FailRow is one fail-mode configuration under a store outage.
type FailRow struct {
	Outcome
	OverAdmitPct       float64 `json:"over_admit_pct"`                   // allowed above the reference, percent of the reference
	OutageOverAdmitPct float64 `json:"over_admit_during_the_outage_pct"` // the same, counted only while the store is gone
	SlowAnswers        int64   `json:"slow_answers"`                     // store errors where a healthy store missed the timeout
	Opens              int     `json:"breaker_opens"`
}

// FailModes runs the central GCRA through a 5 s store outage with four
// guard configurations.
func FailModes() []FailRow {
	tenants := StandardTenants()
	reqs := Generate(Workload{Tenants: tenants, Duration: CompareDuration, Nodes: CompareNodes, Sticky: 0.5, Seed: seed})
	type cfg struct {
		name    string
		timeout time.Duration
		breaker bool
		mode    distributed.FailMode
	}
	cfgs := []cfg{
		{"timeout-1s-no-breaker-open", time.Second, false, distributed.FailOpen},
		{"timeout-5ms-breaker-open", 5 * time.Millisecond, true, distributed.FailOpen},
		{"timeout-5ms-breaker-closed", 5 * time.Millisecond, true, distributed.FailClosed},
		{"timeout-5ms-breaker-local", 5 * time.Millisecond, true, distributed.FailLocal},
	}
	var out []FailRow
	for _, c := range cfgs {
		c := c
		s := centralGCRA(false, false)
		s.Name = c.name
		s.WatchFrom, s.WatchTo = OutageFrom, OutageTo
		var breakers []*distributed.Breaker
		s.Guard = func(f *Fleet, i int) *distributed.Guard {
			net := distributed.NewSimNetwork(seed + int64(i))
			net.Outages = []distributed.Outage{{From: Start.Add(OutageFrom), To: Start.Add(OutageTo)}}
			g := &distributed.Guard{Backend: f.Store, Net: net, Timeout: c.timeout, Mode: c.mode,
				Local: distributed.NewLocalSplit(TenantPolicy, CompareNodes, NodeClock{f.Clock, f.Skew[i]}).L}
			if c.breaker {
				g.Breaker = distributed.NewBreaker(5, 500*time.Millisecond)
				breakers = append(breakers, g.Breaker)
			}
			return g
		}
		o := Run(s, tenants, CompareNodes, reqs, CompareDuration, seed)
		row := FailRow{Outcome: o, SlowAnswers: o.Timeouts}
		row.OverAdmitPct = round1(100 * float64(o.Allowed-o.RefAllowed) / float64(max(1, o.RefAllowed)))
		row.OutageOverAdmitPct = round1(100 * float64(o.WatchAllowed-o.WatchRef) / float64(max(1, o.WatchRef)))
		for _, b := range breakers {
			row.Opens += b.Opens()
		}
		out = append(out, row)
	}
	return out
}

// ---------------------------------------------------------------------------
// 4. Clock skew: client timestamps versus the store's own clock
// ---------------------------------------------------------------------------

// SkewOffsets are the node clock offsets of the skew scenario.
var SkewOffsets = []time.Duration{0, 400 * time.Millisecond, -300 * time.Millisecond, 700 * time.Millisecond}

// ClockSkew compares the central counter and the central GCRA when nodes
// send their own (skewed) timestamps and when the store uses its clock.
func ClockSkew() []Outcome {
	tenants := StandardTenants()
	n := len(SkewOffsets)
	reqs := Generate(Workload{Tenants: tenants, Duration: CompareDuration, Nodes: n, Seed: seed + 7})
	var out []Outcome
	for _, clientTime := range []bool{false, true} {
		suffix := "-store-time"
		if clientTime {
			suffix = "-client-time"
		}
		for _, s := range []Setup{centralCounter(clientTime), centralGCRA(false, clientTime)} {
			s.Name += suffix
			s.Skew = SkewOffsets
			out = append(out, Run(s, tenants, n, reqs, CompareDuration, seed))
		}
	}
	return out
}

// ---------------------------------------------------------------------------
// 5. Retry storm: how clients react to 429
// ---------------------------------------------------------------------------

// StormRow is one client policy in the retry-storm scenario.
type StormRow struct {
	Policy      string  `json:"policy"`
	Attempts    int     `json:"attempts"`  // requests that reached the limiter
	Rejected    int     `json:"rejected"`  // 429s served (wasted work)
	Succeeded   int     `json:"succeeded"` // should equal clients * wanted
	DoneAtS     float64 `json:"done_at_s"` // when the last client finished
	PeakPerSec  int     `json:"peak_attempts_per_s"`
	WastedRatio float64 `json:"rejected_per_success"`
}

// Storm parameters: 200 clients each want 20 successful calls against one
// shared limit of 500 per second (burst 50), all starting at t=0.
const (
	StormClients = 200
	StormWanted  = 20
	StormRate    = 500
	StormBurst   = 50
)

type attempt struct {
	at     time.Duration
	client int
}
type attempts []attempt

func (a attempts) Len() int { return len(a) }
func (a attempts) Less(i, j int) bool {
	if a[i].at != a[j].at {
		return a[i].at < a[j].at
	}
	return a[i].client < a[j].client
}
func (a attempts) Swap(i, j int) { a[i], a[j] = a[j], a[i] }
func (a *attempts) Push(x any)   { *a = append(*a, x.(attempt)) }
func (a *attempts) Pop() any     { o := *a; x := o[len(o)-1]; *a = o[:len(o)-1]; return x }

// RetryStorm compares four client behaviours.
func RetryStorm() []StormRow {
	policies := []string{"immediate-retry-10ms", "retry-after-exact", "retry-after-plus-jitter", "proactive-headers-plus-jitter"}
	var out []StormRow
	for _, p := range policies {
		out = append(out, storm(p))
	}
	return out
}

func storm(policy string) StormRow {
	clock := ratelimit.NewFakeClock(Start)
	lim := ratelimit.NewGCRA(StormBurst, StormRate, clock)
	rng := rand.New(rand.NewSource(seed))
	bo := ratelimit.Backoff{Base: 100 * time.Millisecond, Cap: 2 * time.Second, Rand: rng}
	done := make([]int, StormClients)
	tries := make([]int, StormClients) // consecutive rejections
	q := &attempts{}
	for c := 0; c < StormClients; c++ {
		// Everyone starts within the first 10 ms: a deploy, a cron, a reconnect.
		heap.Push(q, attempt{time.Duration(rng.Int63n(int64(10 * time.Millisecond))), c})
	}
	row := StormRow{Policy: policy}
	perSec := map[int64]int{}
	var last time.Duration
	for q.Len() > 0 {
		a := heap.Pop(q).(attempt)
		clock.Advance(Start.Add(a.at).Sub(clock.Now()))
		d := lim.Allow("shared")
		row.Attempts++
		perSec[int64(a.at/time.Second)]++
		next := a.at
		if d.Allowed {
			row.Succeeded++
			done[a.client]++
			tries[a.client] = 0
			if done[a.client] == StormWanted {
				last = max(last, a.at)
				continue
			}
			next += 2 * time.Millisecond // the client's own think time
			if policy == "proactive-headers-plus-jitter" && d.Remaining == 0 {
				// RateLimit-Remaining: 0 -> wait RateLimit-Reset (whole seconds, as sent).
				next += bo.Wait(1, time.Duration(ratelimit.ResetSeconds(d.Reset))*time.Second)
			}
		} else {
			row.Rejected++
			tries[a.client]++
			retryAfter := time.Duration(ratelimit.RetryAfterSeconds(d.RetryAfter)) * time.Second // as the header says
			switch policy {
			case "immediate-retry-10ms":
				next += 10 * time.Millisecond
			case "retry-after-exact":
				next += retryAfter
			default:
				next += bo.Wait(tries[a.client], retryAfter)
			}
		}
		heap.Push(q, attempt{next, a.client})
	}
	row.DoneAtS = round1(last.Seconds())
	for _, v := range perSec {
		row.PeakPerSec = max(row.PeakPerSec, v)
	}
	row.WastedRatio = float64(int(100*float64(row.Rejected)/float64(max(1, row.Succeeded)))) / 100
	return row
}

// ---------------------------------------------------------------------------
// 6. Fair sharing of a global limit between tenants
// ---------------------------------------------------------------------------

// FairRow is one tenant's share of the global limit.
type FairRow struct {
	Tenant       string  `json:"tenant"`
	Weight       float64 `json:"weight"`
	DemandPerS   float64 `json:"demand_per_s"`
	FCFSPerS     float64 `json:"first_come_first_served_per_s"`
	FairPerS     float64 `json:"max_min_fair_per_s"`
	ExpectedFair float64 `json:"expected_fair_per_s"`
}

// FairCapacity is the global limit shared in the fairness scenario.
const FairCapacity = 1000

// FairShare offers 6,250 req/s from four tenants to a global limit of
// 1,000 req/s and measures what each tenant gets with a first-come,
// first-served global limiter and with weighted max-min fair quotas.
func FairShare() []FairRow {
	tenants := []Tenant{
		{Name: "noisy", Rate: 3000, Users: 1},
		{Name: "premium", Rate: 3000, Users: 1},
		{Name: "steady", Rate: 200, Users: 1},
		{Name: "small", Rate: 50, Users: 1},
	}
	weights := map[string]float64{"noisy": 1, "premium": 3, "steady": 1, "small": 1}
	const dur = 10 * time.Second
	reqs := Generate(Workload{Tenants: tenants, Duration: dur, Nodes: 1, Seed: seed + 11})
	measureFrom := 2 * time.Second // skip the first-come-first-served warm-up interval
	run := func(g distributed.GlobalLevel, clock *ratelimit.FakeClock) map[string]float64 {
		got := map[string]float64{}
		for _, r := range reqs {
			clock.Advance(Start.Add(r.At).Sub(clock.Now()))
			name := tenants[r.Tenant].Name
			if d, done := g.Reserve(name, clock.Now()); d.Allowed {
				done(true)
				if r.At >= measureFrom {
					got[name]++
				}
			}
		}
		for k := range got {
			got[k] = round1(got[k] / (dur - measureFrom).Seconds())
		}
		return got
	}
	c1 := ratelimit.NewFakeClock(Start)
	fcfs := run(&distributed.FairQuota{Capacity: FairCapacity, Interval: time.Second, Weights: map[string]float64{}, FirstComeOnly: true}, c1)
	c2 := ratelimit.NewFakeClock(Start)
	fair := run(&distributed.FairQuota{Capacity: FairCapacity, Interval: time.Second, Weights: weights}, c2)
	demand := map[string]float64{}
	for _, t := range tenants {
		demand[t.Name] = t.Rate
	}
	expected := distributed.MaxMinFair(FairCapacity, demand, weights)
	var out []FairRow
	for _, t := range tenants {
		out = append(out, FairRow{Tenant: t.Name, Weight: weights[t.Name], DemandPerS: t.Rate, FCFSPerS: fcfs[t.Name],
			FairPerS: fair[t.Name], ExpectedFair: round1(expected[t.Name])})
	}
	return out
}

// ---------------------------------------------------------------------------
// 7. Partitioning: shards, hot keys, leases and rebalancing
// ---------------------------------------------------------------------------

// ShardRow is one partitioning configuration.
type ShardRow struct {
	Config       string  `json:"config"`
	Shards       int     `json:"shards"`
	StoreOps     int64   `json:"store_ops"`
	MaxShardOps  int64   `json:"max_shard_ops"`
	MeanShardOps int64   `json:"mean_shard_ops"`
	Imbalance    float64 `json:"max_over_mean"`
	HotTenantPct float64 `json:"hot_tenant_share_pct"` // of all store ops
	AccuracyPct  float64 `json:"accuracy_pct"`
}

// Partitioning runs the central GCRA over a Redis-style cluster with
// 1, 4 and 8 shards, then 8 shards with the hybrid strategy (the hot-key
// mitigation: a tenant above HotAbove req/s per node is limited locally
// with background syncs, so its shard stops taking one call per request).
func Partitioning() []ShardRow {
	tenants := StandardTenants()
	reqs := Generate(Workload{Tenants: tenants, Duration: GridDuration, Nodes: CompareNodes, Seed: seed + 3})
	hotKey := Key(tenants[0].Name)
	type cfg struct {
		name   string
		shards int
		hybrid bool
	}
	var out []ShardRow
	for _, c := range []cfg{{"1-shard", 1, false}, {"4-shards", 4, false}, {"8-shards", 8, false}, {"8-shards-hot-keys-local", 8, true}} {
		var cluster *distributed.Cluster
		hot := &tally{key: hotKey}
		s := centralGCRA(false, false)
		if c.hybrid {
			s = hybrid(CompareNodes)
		}
		s.Name = c.name
		s.Store = func(clock ratelimit.Clock) distributed.Backend {
			cluster = distributed.NewCluster(c.shards, clock)
			hot.Backend = cluster
			return hot
		}
		o := Run(s, tenants, CompareNodes, reqs, GridDuration, seed)
		row := ShardRow{Config: c.name, Shards: c.shards, StoreOps: o.StoreOps, AccuracyPct: o.AccuracyPct}
		for _, sh := range cluster.Shards() {
			row.MaxShardOps = max(row.MaxShardOps, sh.Ops())
		}
		row.MeanShardOps = o.StoreOps / int64(c.shards)
		row.Imbalance = float64(int(100*float64(row.MaxShardOps)/float64(max(1, row.MeanShardOps)))) / 100
		row.HotTenantPct = round1(100 * float64(hot.hot) / float64(max(1, hot.all)))
		out = append(out, row)
	}
	return out
}

// tally counts store calls, and those for one hot key, on the way through.
type tally struct {
	distributed.Backend
	key      string
	hot, all int64
}

func (t *tally) Ops() int64 { return t.Backend.(interface{ Ops() int64 }).Ops() }

func (t *tally) note(key string) {
	t.all++
	if key == t.key {
		t.hot++
	}
}

func (t *tally) GCRA(cells []distributed.Cell, cost int, now *time.Time) (ratelimit.Decision, int, error) {
	t.note(cells[0].Key)
	return t.Backend.GCRA(cells, cost, now)
}

func (t *tally) SyncBucket(c distributed.Cell, used int, since time.Time, now *time.Time) (time.Duration, error) {
	t.note(c.Key)
	return t.Backend.SyncBucket(c, used, since, now)
}

// RebalanceResult shows what adding a shard moves.
type RebalanceResult struct {
	ShardsBefore     int     `json:"shards_before"`
	ShardsAfter      int     `json:"shards_after"`
	MovedSlots       int     `json:"moved_slots"`
	MovedSlotsPct    float64 `json:"moved_slots_pct"`
	TenantsMoved     int     `json:"tenants_moved"`
	Tenants          int     `json:"tenants"`
	DecisionsChanged int     `json:"decisions_changed_after_move"`
}

// Rebalance grows a 4-shard cluster to 5 while 1,000 tenants hold state
// and checks that migrated keys keep their limits.
func Rebalance() RebalanceResult {
	clock := ratelimit.NewFakeClock(Start)
	moving := distributed.NewCluster(4, clock)
	still := distributed.NewStore(clock) // the same traffic on one store, never moved
	const tenants = 1000
	before := make([]int, tenants)
	ask := func(b distributed.Backend, t int) bool {
		d, _, _ := b.GCRA([]distributed.Cell{{Key: Key("t" + strconv.Itoa(t)), Policy: TenantPolicy}}, 1, nil)
		return d.Allowed
	}
	for round := 0; round < 25; round++ { // drain most of every tenant's burst
		for t := 0; t < tenants; t++ {
			ask(moving, t)
			ask(still, t)
		}
	}
	for t := 0; t < tenants; t++ {
		before[t] = moving.ShardOf(Key("t" + strconv.Itoa(t)))
	}
	moved := moving.AddShard()
	res := RebalanceResult{ShardsBefore: 4, ShardsAfter: 5, MovedSlots: moved, Tenants: tenants,
		MovedSlotsPct: round1(100 * float64(moved) / distributed.Slots)}
	clock.Advance(50 * time.Millisecond)
	for t := 0; t < tenants; t++ {
		if moving.ShardOf(Key("t"+strconv.Itoa(t))) != before[t] {
			res.TenantsMoved++
		}
		for k := 0; k < 3; k++ {
			if ask(moving, t) != ask(still, t) {
				res.DecisionsChanged++
			}
		}
	}
	return res
}

// ---------------------------------------------------------------------------
// 8. Consistency: atomic script versus read-then-write
// ---------------------------------------------------------------------------

// ConsistencyRow compares the atomic counter with the naive one.
type ConsistencyRow struct {
	Approach   string  `json:"approach"`
	Offered    int     `json:"offered"`
	Allowed    int     `json:"allowed"`
	Limit      int     `json:"limit_total"` // limit per window * windows
	OverPct    float64 `json:"over_limit_pct"`
	LostWrites int     `json:"lost_increments"`
}

type write struct {
	at    time.Duration
	key   string
	value int
	seq   int
}
type writes []write

func (w writes) Len() int { return len(w) }
func (w writes) Less(i, j int) bool {
	if w[i].at != w[j].at {
		return w[i].at < w[j].at
	}
	return w[i].seq < w[j].seq
}
func (w writes) Swap(i, j int) { w[i], w[j] = w[j], w[i] }
func (w *writes) Push(x any)   { *w = append(*w, x.(write)) }
func (w *writes) Pop() any     { o := *w; x := o[len(o)-1]; *w = o[:len(o)-1]; return x }

// Consistency sends 10,000 req/s for one key from 8 nodes for 10 s against
// a limit of 1,000 per second: once through the atomic script, once as
// GET, decide on the node, SET one round trip later.
func Consistency() []ConsistencyRow {
	const dur = 10 * time.Second
	tenants := []Tenant{{Name: "one", Rate: 10 * TenantRate, Users: 1}}
	reqs := Generate(Workload{Tenants: tenants, Duration: dur, Nodes: 8, Seed: seed + 5})
	limitTotal := TenantRate * int(dur/time.Second)

	clock := ratelimit.NewFakeClock(Start)
	atomicStore := distributed.NewStore(clock)
	atomicAllowed := 0
	for _, r := range reqs {
		clock.Advance(Start.Add(r.At).Sub(clock.Now()))
		if d, _ := atomicStore.IncrWindow("rl:{one}", TenantRate, time.Second, nil); d.Allowed {
			atomicAllowed++
		}
	}

	clock2 := ratelimit.NewFakeClock(Start)
	store := distributed.NewStore(clock2)
	naive := distributed.NaiveCounter{Store: store, Limit: TenantRate}
	nets := make([]*distributed.SimNetwork, 8)
	for i := range nets {
		nets[i] = distributed.NewSimNetwork(seed + int64(i))
	}
	pending := &writes{}
	allowed, increments := 0, 0
	for i, r := range reqs {
		for pending.Len() > 0 && (*pending)[0].at <= r.At {
			w := heap.Pop(pending).(write)
			clock2.Advance(Start.Add(w.at).Sub(clock2.Now()))
			store.Set(w.key, w.value)
		}
		clock2.Advance(Start.Add(r.At).Sub(clock2.Now()))
		key := "rl:{one}:" + strconv.FormatInt(int64(r.At/time.Second), 10)
		seen := naive.Read(key) // first round trip: the value as of now
		rtt, _ := nets[r.Node].Trip(clock2.Now())
		if seen < TenantRate {
			allowed++
			increments++
			// Second round trip: the write lands one RTT later and
			// overwrites whatever another node wrote in between.
			heap.Push(pending, write{at: r.At + rtt, key: key, value: seen + 1, seq: i})
		}
	}
	for pending.Len() > 0 {
		w := heap.Pop(pending).(write)
		store.Set(w.key, w.value)
	}
	stored := 0
	for s := 0; s < int(dur/time.Second); s++ {
		stored += store.Get("rl:{one}:" + strconv.Itoa(s))
	}
	return []ConsistencyRow{
		{Approach: "atomic-script", Offered: len(reqs), Allowed: atomicAllowed, Limit: limitTotal,
			OverPct: round1(100 * float64(atomicAllowed-limitTotal) / float64(limitTotal))},
		{Approach: "read-then-write", Offered: len(reqs), Allowed: allowed, Limit: limitTotal,
			OverPct: round1(100 * float64(allowed-limitTotal) / float64(limitTotal)), LostWrites: increments - stored},
	}
}
