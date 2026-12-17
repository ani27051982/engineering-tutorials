// Package scenarios holds the deterministic scripts behind the worked
// examples and the regression golden files. cmd/golden writes their output
// to tests/regression/golden, cmd/demo prints it, and the regression tests
// run them again and compare, so the three can never drift apart.
//
// Every scenario runs the real code of the lesson (Instance, Store,
// LeaseService, TopK, Warmer, Ramp, NearCache) on a manual clock or inside
// the virtual-clock simulation.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"fmt"
	"math"
	"math/rand/v2"
	"sort"
	"time"

	sp "tutorials/system-design/caching-layers/stampede-protection"
	"tutorials/system-design/caching-layers/stampede-protection/internal/sim"
)

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// Examples are the worked examples, in README order.
var Examples = []string{"stampede_reproduced", "lease_fencing", "stale_while_revalidate", "xfetch_beta",
	"jitter_and_hot_keys", "warm_up"}

// All runs every scenario, the simulations included.
func All() Golden {
	g := Golden{
		"stampede_reproduced":    StampedeReproduced(),
		"lease_fencing":          LeaseFencing(),
		"stale_while_revalidate": StaleWhileRevalidate(),
		"xfetch_beta":            XFetchBeta(),
		"jitter_and_hot_keys":    JitterAndHotKeys(),
		"warm_up":                WarmUp(),
		"partitioning":           Partitioning(),
	}
	for k, v := range Simulations() {
		g[k] = v
	}
	return g
}

// Simulations runs the three load-test simulations.
func Simulations() Golden {
	return Golden{
		"load_test_simulation": map[string]any{"workload": sim.Workload(), "results": sim.RunAll(sim.ModeComparison())},
		"instances_simulation": map[string]any{
			"workload": "same fleet and keys, first expiry wave only (14 s); lock service round trip 1 ms or 250 ms",
			"results":  sim.RunAll(sim.InstanceComparison())},
		"flush_simulation": map[string]any{
			"workload": "same fleet and keys, TTL 60 s, the whole cache is emptied at 3 s (or traffic moves to a new empty cluster at 3 s); 12 s",
			"results":  sim.RunAll(sim.FlushComparison())},
	}
}

func secs(d time.Duration) float64 { return math.Round(d.Seconds()*1000) / 1000 }

// ---------------------------------------------------------------------------
// 1. The stampede, reproduced.

// ModeOutcome is one mode's result in the reproduced stampede.
type ModeOutcome struct {
	Mode           string         `json:"mode"`
	DBQueries      int            `json:"db_queries"`
	WaitedRequests int            `json:"waited_for_recompute"`
	StaleAnswers   int            `json:"stale_answers"`
	Answers        map[string]int `json:"answers"`
	P50Ms          float64        `json:"p50_ms"`
	MaxMs          float64        `json:"max_ms"`
	LockCalls      int            `json:"lock_calls"`
}

// StampedeReproduced: one hot key with a 1 s TTL, 5 app instances, 50
// requests in the 200 ms it takes to recompute it, under each mode.
func StampedeReproduced() map[string]any {
	var arrivals []sim.Arrival
	for i := 0; i < 50; i++ {
		arrivals = append(arrivals, sim.Arrival{At: time.Second + time.Duration(i)*4*time.Millisecond, Key: sim.KeyName(0), Instance: i % 5})
	}
	var rows []ModeOutcome
	for _, mode := range []string{sp.ModeNone, sp.ModeSingleFlight, sp.ModeLease, sp.ModeStale, sp.ModeAll} {
		c := sim.MainWorkload(mode, mode)
		c.Instances, c.Keys, c.TTL, c.Duration, c.Jitter, c.SeriesStep = 5, 1, time.Second, 2*time.Second, 0, 0
		c.Arrivals, c.Record = arrivals, true
		r := sim.Run(c)
		o := ModeOutcome{Mode: mode, DBQueries: r.DBQueries, WaitedRequests: r.Waited, StaleAnswers: r.StaleResponses,
			Answers: map[string]int{}, P50Ms: r.P50Ms, MaxMs: r.MaxMs, LockCalls: r.LockCalls}
		for _, t := range r.Trace {
			o.Answers[t.Source]++
		}
		rows = append(rows, o)
	}
	return map[string]any{
		"setup": "one key, TTL 1 s, written at t = 0; 5 app instances; 50 requests from t = 1.000 s, one every 4 ms, " +
			"round robin over the instances; a recompute takes 200 ms",
		"modes": rows,
	}
}

// ---------------------------------------------------------------------------
// A tiny driver for the scripted examples: one or more instances on a
// manual clock, a database whose reads complete Cost after they start, and
// a lease service with no network latency.

type pending struct {
	at time.Time
	in *sp.Instance
	f  *sp.Flight
	v  int64
}

type script struct {
	clock    *sp.ManualClock
	store    *sp.Store
	leases   *sp.LeaseService
	versions map[string]int64
	cost     time.Duration
	loads    []pending
	queries  int
	stored   []sp.Finished
}

func newScript(cost time.Duration) *script {
	return &script{clock: sp.NewManualClock(sp.Epoch), store: sp.NewStore(1), leases: sp.NewLeaseService(),
		versions: map[string]int64{}, cost: cost}
}

func (s *script) now() time.Time { return s.clock.Now() }
func (s *script) t() float64     { return secs(s.now().Sub(sp.Epoch)) }

func (s *script) version(key string) int64 {
	if s.versions[key] == 0 {
		return 1
	}
	return s.versions[key]
}

// run carries out d's flight steps that happen at once (lease calls) and
// queues database loads; it returns the decision that ended the step.
func (s *script) run(in *sp.Instance, d sp.Decision) sp.Decision {
	f, act := d.Flight, d.Action
	if d.Refresh != nil {
		f, act = d.Refresh, d.Next
	}
	for f != nil {
		switch act {
		case sp.ActLease:
			act = in.OnLeaseReply(f, s.leases.Acquire(f.Key, in.ID, f.Policy.LeaseTTL, s.now()), s.now()).Action
		case sp.ActLoad:
			s.queries++
			s.loads = append(s.loads, pending{at: s.now().Add(s.cost), in: in, f: f, v: s.version(f.Key)})
			return d
		default:
			return d
		}
	}
	return d
}

// advance moves the clock to t, finishing the loads due on the way.
func (s *script) advance(to time.Time) {
	for {
		sort.SliceStable(s.loads, func(i, j int) bool { return s.loads[i].at.Before(s.loads[j].at) })
		if len(s.loads) == 0 || s.loads[0].at.After(to) {
			break
		}
		l := s.loads[0]
		s.loads = s.loads[1:]
		s.clock.Set(l.at)
		res := l.in.Finish(l.f, fmt.Sprintf("v%d", l.v), l.v, s.now())
		if res.Release > 0 {
			s.leases.Release(l.f.Key, res.Release, s.now())
		}
		s.stored = append(s.stored, res)
	}
	s.clock.Set(to)
}

func (s *script) at(d time.Duration) { s.advance(sp.Epoch.Add(d)) }

// ---------------------------------------------------------------------------
// 2. Leases: expiry, a crashed holder, a paused holder and fencing.

// LeaseStep is one line of the lease trace.
type LeaseStep struct {
	AtS    float64 `json:"at_s"`
	Who    string  `json:"who"`
	Action string  `json:"action"`
	Result string  `json:"result"`
}

// LeaseFencing scripts the lease's failure cases on one key.
func LeaseFencing() map[string]any {
	const key = "item-7"
	p := sp.MustPolicy(sp.ModeLease, 30*time.Second)
	p.LeaseTTL = time.Second
	run := func(checks bool) (sp.Entry, bool, []LeaseStep, map[string]uint64) {
		s := newScript(200 * time.Millisecond)
		s.store.CheckFence, s.store.CheckVersion = checks, checks
		app := make([]*sp.Instance, 4)
		for i := range app {
			app[i] = sp.NewInstance(fmt.Sprintf("app-%d", i), s.store, uint64(i+1))
		}
		var out []LeaseStep
		log := func(who, action, result string) { out = append(out, LeaseStep{s.t(), who, action, result}) }
		acquire := func(in *sp.Instance, f *sp.Flight) sp.LeaseReply {
			r := s.leases.Acquire(key, in.ID, p.LeaseTTL, s.now())
			in.OnLeaseReply(f, r, s.now())
			return r
		}
		finish := func(in *sp.Instance, f *sp.Flight, v int64) sp.Finished {
			res := in.Finish(f, fmt.Sprintf("v%d", v), v, s.now())
			return res
		}
		released := func(ok bool) string {
			if ok {
				return "released"
			}
			return "ignored: not the current lease"
		}

		// (a) A holder that crashes: its lease expires and app-1 takes over.
		d0 := app[0].Lookup(&p, key, s.now())
		r0 := acquire(app[0], d0.Flight)
		log("app-0", "miss; acquires the lease", fmt.Sprintf("granted, token %d, expires at 1.0 s", r0.Token))
		log("app-0", "crashes before storing anything", "the lease is still held")
		s.at(100 * time.Millisecond)
		d1 := app[1].Lookup(&p, key, s.now())
		polls := 1
		r1 := acquire(app[1], d1.Flight)
		log("app-1", "miss; asks for the lease", fmt.Sprintf("busy: held by %s for %d ms more", r1.Holder, r1.ExpiresIn.Milliseconds()))
		for !r1.Granted {
			s.advance(s.now().Add(p.LeaseRetry))
			app[1].Retry(d1.Flight, s.now())
			r1 = acquire(app[1], d1.Flight)
			polls++
		}
		log("app-1", fmt.Sprintf("polls every 20 ms: cache, then lease (%d lease calls in all)", polls),
			fmt.Sprintf("app-0's lease expired: granted, token %d", r1.Token))
		s.advance(s.now().Add(200 * time.Millisecond))
		res1 := finish(app[1], d1.Flight, 1)
		log("app-1", "reads v1, stores it, releases", fmt.Sprintf("%s; %s", res1.Write, released(s.leases.Release(key, res1.Release, s.now()))))

		// (b) A holder that is only paused (a long GC pause, a stuck disk).
		s.advance(s.now().Add(800 * time.Millisecond))
		s.store.Expire(key, s.now())
		d2 := app[2].Lookup(&p, key, s.now())
		r2 := acquire(app[2], d2.Flight)
		log("app-2", "expired; acquires the lease, reads v1", fmt.Sprintf("token %d; then pauses for 1.5 s", r2.Token))
		s.advance(s.now().Add(300 * time.Millisecond))
		s.versions[key] = 2
		log("writer", "updates the row (no invalidation)", "the database has v2")
		s.advance(s.now().Add(800 * time.Millisecond))
		d3 := app[3].Lookup(&p, key, s.now())
		r3 := acquire(app[3], d3.Flight)
		log("app-3", "miss on the expired entry", fmt.Sprintf("app-2's lease expired: granted, token %d", r3.Token))
		s.advance(s.now().Add(200 * time.Millisecond))
		res3 := finish(app[3], d3.Flight, 2)
		log("app-3", "reads v2, stores it, releases", fmt.Sprintf("%s; %s", res3.Write, released(s.leases.Release(key, res3.Release, s.now()))))
		s.advance(s.now().Add(200 * time.Millisecond))
		res2 := finish(app[2], d2.Flight, 1)
		log("app-2", fmt.Sprintf("wakes up, stores v1 with token %d", r2.Token), string(res2.Write))
		log("app-2", fmt.Sprintf("releases token %d", r2.Token), released(s.leases.Release(key, res2.Release, s.now())))

		// (c) The row changes while app-1 recomputes: the invalidation
		// raises the fence, so the value app-1 read cannot land.
		s.advance(s.now().Add(time.Second))
		s.store.Expire(key, s.now())
		d4 := app[1].Lookup(&p, key, s.now())
		r4 := acquire(app[1], d4.Flight)
		log("app-1", "expired; acquires the lease, reads v2", fmt.Sprintf("token %d", r4.Token))
		s.advance(s.now().Add(100 * time.Millisecond))
		s.versions[key] = 3
		tok := s.leases.Invalidate(key, s.now())
		s.store.Invalidate(key, 3, tok)
		log("writer", "updates the row to v3 and invalidates the key", fmt.Sprintf("entry deleted, lease dropped, fence raised to %d", tok))
		s.advance(s.now().Add(100 * time.Millisecond))
		res4 := finish(app[1], d4.Flight, 2)
		log("app-1", fmt.Sprintf("stores v2 with token %d", r4.Token), string(res4.Write))
		e, ok := s.store.Peek(key)
		return e, ok, out, s.leases.Counts()
	}
	final, cached, steps, counts := run(true)
	bad, badCached, _, _ := run(false)
	show := func(e sp.Entry, ok bool) map[string]any {
		if !ok {
			return map[string]any{"cached": false, "note": "nothing cached: the next read loads v3"}
		}
		return map[string]any{"cached": true, "value": e.Value, "version": e.Version}
	}
	return map[string]any{
		"setup":                       "one key, lease TTL 1 s, poll every 20 ms, recompute 200 ms; four app instances",
		"steps":                       steps,
		"lease_service_counts":        counts,
		"cache_at_end":                show(final, cached),
		"cache_at_end_without_guards": show(bad, badCached),
		"without_guards_note": "with the fence and version checks off, the paused app-2 puts v1 back over v2, and app-1 puts v2 " +
			"back after the v3 invalidation: the cache serves an old version until the TTL ends",
	}
}

// ---------------------------------------------------------------------------
// 3. Stale-while-revalidate, stale-if-error and the staleness bound.

// SWRRow is one request of the stale-while-revalidate timeline.
type SWRRow struct {
	AtS     float64 `json:"at_s"`
	Answer  string  `json:"answer"`
	Value   string  `json:"value"`
	AgeS    float64 `json:"age_s"`
	Refresh string  `json:"refresh,omitempty"`
	Note    string  `json:"note,omitempty"`
}

// StaleWhileRevalidate follows one key with TTL 10 s and a 10 s stale window.
func StaleWhileRevalidate() map[string]any {
	const key = "item-1"
	s := newScript(200 * time.Millisecond)
	p := sp.MustPolicy(sp.ModeStale, 10*time.Second)
	in := sp.NewInstance("app-0", s.store, 1)
	var rows []SWRRow
	failing := false
	get := func(at time.Duration, note string) {
		s.at(at)
		d := in.Lookup(&p, key, s.now())
		row := SWRRow{AtS: s.t(), Note: note}
		switch d.Action {
		case sp.ActHit, sp.ActStale:
			row.Answer, row.Value = d.Action.String(), d.Entry.Value
			row.AgeS = secs(s.now().Sub(d.Entry.WrittenAt))
			if d.Refresh != nil {
				if failing {
					in.Fail(d.Refresh, sp.ErrDBDown)
					row.Refresh = "background refresh failed (database down); stale value kept"
				} else {
					s.run(in, d)
					row.Refresh = "background refresh started"
				}
			} else if d.Action == sp.ActStale {
				row.Refresh = "refresh already running: none started"
			}
		case sp.ActJoin:
			row.Answer = "joined"
		default:
			if failing {
				in.Fail(d.Flight, sp.ErrDBDown)
				row.Answer, row.Value = "error", "database down and no stale value: 503"
				break
			}
			s.run(in, d)
			start := s.now()
			s.advance(start.Add(s.cost))
			e, _ := d.Flight.Result()
			row.Answer, row.Value = "recomputed", e.Value
			row.Refresh = fmt.Sprintf("caller waited %d ms", s.now().Sub(start).Milliseconds())
		}
		rows = append(rows, row)
	}
	get(0, "cold: the first request pays for the recompute")
	get(5*time.Second, "fresh")
	s.at(8 * time.Second)
	s.versions[key] = 2 // the row changes, nobody invalidates
	get(9*time.Second, "the database has v2 now: a stale read within the TTL")
	get(12*time.Second, "past the soft TTL (10.2 s): served stale at once")
	get(12*time.Second+100*time.Millisecond, "one refresh per instance")
	get(12*time.Second+300*time.Millisecond, "the refresh finished at 12.2 s")
	failing = true
	get(23*time.Second, "past the soft TTL, database down: stale-if-error")
	get(32*time.Second+300*time.Millisecond, "past the hard TTL (22.2 + 10 s), database down: nothing left to serve")
	return map[string]any{
		"setup":   "one key, soft TTL 10 s, stale window 10 s (hard TTL 20 s), recompute 200 ms, one instance",
		"rows":    rows,
		"queries": s.queries,
	}
}

// ---------------------------------------------------------------------------
// 4. XFetch: how beta and traffic decide when the recompute starts.

// XFetchRow is one (rate, beta) combination over many expiry cycles.
type XFetchRow struct {
	RatePerS       float64 `json:"rate_per_s"`
	Beta           float64 `json:"beta"`
	Cycles         int     `json:"cycles"`
	RecomputesPer  float64 `json:"recomputes_per_cycle"`
	EarlyPct       float64 `json:"refreshed_before_expiry_pct"`
	MeanLeadMs     float64 `json:"mean_lead_ms"`
	ExpiredWaiting int     `json:"requests_that_found_it_expired"`
}

// XFetchBeta measures, with the real XFetchEarly and Instance, how early
// the first recompute starts and how many run per cycle.
func XFetchBeta() map[string]any {
	delta := 200 * time.Millisecond
	// The chance that one request recomputes, by time left before expiry.
	type probRow struct {
		LeftMs int     `json:"time_left_ms"`
		Beta   float64 `json:"beta"`
		Pct    float64 `json:"chance_pct"`
	}
	var probs []probRow
	rng := rand.New(rand.NewPCG(1, 2))
	e := sp.Entry{FreshUntil: sp.Epoch.Add(10 * time.Second), Delta: delta}
	for _, beta := range []float64{0.5, 1, 2} {
		for _, left := range []int{1000, 500, 200, 100, 20} {
			now := e.FreshUntil.Add(-time.Duration(left) * time.Millisecond)
			hits := 0
			for i := 0; i < 20000; i++ {
				if sp.XFetchEarly(e, now, beta, 1-rng.Float64()) {
					hits++
				}
			}
			probs = append(probs, probRow{left, beta, math.Round(float64(hits)/200*10) / 10})
		}
	}
	var rows []XFetchRow
	for _, rate := range []float64{10, 100, 1000} {
		for _, beta := range []float64{0.5, 1, 2} {
			rows = append(rows, xfetchCycles(rate, beta, delta))
		}
	}
	return map[string]any{
		"setup":       "one key, TTL 10 s, recompute 200 ms (delta), XFetch without any lock, one instance, Poisson requests, 50 expiry cycles",
		"probability": probs,
		"cycles":      rows,
	}
}

func xfetchCycles(rate, beta float64, delta time.Duration) XFetchRow {
	const cycles = 50
	s := newScript(delta)
	p := sp.MustPolicy(sp.ModeXFetch, 10*time.Second)
	p.Beta = beta
	in := sp.NewInstance("app-0", s.store, uint64(rate)*10+uint64(beta*10))
	rng := rand.New(rand.NewPCG(uint64(rate), uint64(beta*100)))
	in.Seed(&p, "k", "v1", 1, delta, s.now())
	row := XFetchRow{RatePerS: rate, Beta: beta, Cycles: cycles}
	t := time.Duration(0)
	expiry := sp.Epoch.Add(10 * time.Second)
	cycle, leadSum, early := 0, 0.0, 0
	counted := false
	for cycle < cycles {
		t += time.Duration(rng.ExpFloat64() / rate * float64(time.Second))
		s.at(t)
		// A recompute finished: the next cycle starts. A second recompute
		// of the same cycle (no lock) finishes a few ms later and only
		// moves the expiry a little, so it does not start another cycle.
		if cur, ok := s.store.Peek("k"); ok && cur.FreshUntil.After(expiry.Add(5*time.Second)) {
			expiry, counted = cur.FreshUntil, false
			cycle++
		}
		d := in.Lookup(&p, "k", s.now())
		if d.Action != sp.ActLoad {
			continue
		}
		s.run(in, d)
		if d.Flight.Reason == "early" {
			if !counted {
				leadSum += expiry.Sub(s.now()).Seconds() * 1000
				early++
				counted = true
			}
		} else {
			row.ExpiredWaiting++
			counted = true
		}
	}
	row.RecomputesPer = math.Round(float64(s.queries)/float64(cycles)*100) / 100
	row.EarlyPct = math.Round(float64(early)/float64(cycles)*1000) / 10
	if early > 0 {
		row.MeanLeadMs = math.Round(leadSum / float64(early))
	}
	return row
}

// ---------------------------------------------------------------------------
// 5. TTL jitter, and finding the hot keys to refresh ahead.

// JitterRow is one jitter setting.
type JitterRow struct {
	JitterPct       float64 `json:"jitter_pct"`
	FirstExpiryS    float64 `json:"first_expiry_s"`
	LastExpiryS     float64 `json:"last_expiry_s"`
	BusiestSecond   int     `json:"keys_expiring_in_busiest_second"`
	BusiestTenthSec int     `json:"keys_expiring_in_busiest_100ms"`
}

// JitterAndHotKeys: 1,000 keys written at once with TTL 60 s and 0, 10 or
// 20% jitter; then the top-K tracker on a Zipf stream.
func JitterAndHotKeys() map[string]any {
	var rows []JitterRow
	for _, j := range []float64{0, 0.1, 0.2} {
		s := newScript(0)
		p := sp.MustPolicy(sp.ModeNone, 60*time.Second)
		p.Jitter = j
		in := sp.NewInstance("app-0", s.store, 42)
		perSec, perTenth := map[int64]int{}, map[int64]int{}
		first, last := time.Duration(math.MaxInt64), time.Duration(0)
		for i := 0; i < 1000; i++ {
			e := in.Seed(&p, sim.KeyName(i), "v1", 1, 200*time.Millisecond, s.now())
			at := e.FreshUntil.Sub(sp.Epoch)
			perSec[int64(at/time.Second)]++
			perTenth[int64(at/(100*time.Millisecond))]++
			first, last = min(first, at), max(last, at)
		}
		r := JitterRow{JitterPct: j * 100, FirstExpiryS: secs(first), LastExpiryS: secs(last)}
		for _, n := range perSec {
			r.BusiestSecond = max(r.BusiestSecond, n)
		}
		for _, n := range perTenth {
			r.BusiestTenthSec = max(r.BusiestTenthSec, n)
		}
		rows = append(rows, r)
	}

	// Hot keys: 20,000 requests over 1,000 keys (Zipf s = 1) through a
	// top-K tracker of 100 slots.
	keys, cdf := zipf(1000, 1)
	rng := rand.New(rand.NewPCG(5, 6))
	tk := sp.NewTopK(100)
	truth := map[string]int{}
	for i := 0; i < 20000; i++ {
		k := keys[sort.SearchFloat64s(cdf, rng.Float64())]
		tk.Add(k)
		truth[k]++
	}
	top := tk.Top(10)
	type hot struct {
		Key       string `json:"key"`
		Estimated uint64 `json:"estimated"`
		True      int    `json:"true"`
	}
	var hots []hot
	for _, kc := range top[:5] {
		hots = append(hots, hot{kc.Key, kc.Count, truth[kc.Key]})
	}
	found := func(n int) int {
		got := map[string]bool{}
		for _, kc := range tk.Top(n) {
			got[kc.Key] = true
		}
		c := 0
		for i := 0; i < n; i++ {
			if got[keys[i]] {
				c++
			}
		}
		return c
	}
	return map[string]any{
		"jitter_setup": "1,000 keys written at t = 0 with TTL 60 s",
		"jitter":       rows,
		"hot_keys": map[string]any{
			"setup":               "20,000 requests over 1,000 keys (Zipf s = 1), top-K tracker with 100 slots",
			"top5":                hots,
			"true_top10_found":    found(10),
			"true_top50_found":    found(50),
			"hottest_key_share":   math.Round(float64(truth[keys[0]])/200) / 100,
			"requests_to_top_100": share(truth, keys[:100], 20000),
		},
	}
}

func share(truth map[string]int, keys []string, total int) float64 {
	n := 0
	for _, k := range keys {
		n += truth[k]
	}
	return math.Round(float64(n)/float64(total)*1000) / 1000
}

func zipf(n int, s float64) ([]string, []float64) {
	keys := make([]string, n)
	cdf := make([]float64, n)
	total := 0.0
	for i := 0; i < n; i++ {
		keys[i] = sim.KeyName(i)
		total += 1 / math.Pow(float64(i+1), s)
		cdf[i] = total
	}
	for i := range cdf {
		cdf[i] /= total
	}
	return keys, cdf
}

// ---------------------------------------------------------------------------
// 6. Warming a cold cache.

// WarmUp compares a cut-over to an empty cache cluster with and without a
// warm-up and a traffic ramp, second by second, on a small fleet.
func WarmUp() map[string]any {
	base := func(name string) sim.Config {
		c := sim.MainWorkload(name, sp.ModeAll)
		c.Instances, c.Rate, c.Keys, c.DBConnections, c.TTL, c.Duration = 10, 2000, 200, 50, 60*time.Second, 12*time.Second
		c.SeriesStep = time.Second
		return c
	}
	coldNone := base("cold, no protection: all traffic moves at 2 s")
	coldNone.Mode = sp.ModeNone
	coldNone.Deploy = &sim.Deploy{At: 2 * time.Second, RampStart: 2 * time.Second}
	cold := base("cold, all protections: all traffic moves at 2 s")
	cold.Deploy = &sim.Deploy{At: 2 * time.Second, RampStart: 2 * time.Second}
	warm := base("warm-up 100 keys/s from 2 s, then ramp 4 s to 8 s (all)")
	warm.Deploy = &sim.Deploy{At: 2 * time.Second, WarmRate: 100, WarmConcurrency: 20, RampStart: 4 * time.Second,
		RampDuration: 4 * time.Second}
	type row struct {
		Name      string    `json:"name"`
		DBQPS     []float64 `json:"db_qps_per_second"`
		DBQueries int       `json:"db_queries"`
		PeakDBQPS float64   `json:"peak_db_qps"`
		MaxQueue  int       `json:"max_db_queue"`
		P99Ms     float64   `json:"p99_ms"`
		MaxMs     float64   `json:"max_ms"`
	}
	var rows []row
	for _, c := range []sim.Config{coldNone, cold, warm} {
		r := sim.Run(c)
		rows = append(rows, row{c.Name, r.DBQPSSeries, r.DBQueries, r.PeakDBQPS, r.MaxDBQueue, r.P99Ms, r.MaxMs})
	}
	ramp := sp.Ramp{Start: sp.Epoch.Add(4 * time.Second), Duration: 4 * time.Second}
	var shares []float64
	for s := 0; s <= 12; s += 2 {
		shares = append(shares, ramp.Share(sp.Epoch.Add(time.Duration(s)*time.Second)))
	}
	return map[string]any{
		"setup": "10 instances, 2,000 req/s, 200 keys (Zipf s = 1), recompute 200 ms, 50 database " +
			"connections (250 recomputes/s); the old cluster is warm, the new one empty",
		"ramp_share_every_2s": shares,
		"runs":                rows,
	}
}

// ---------------------------------------------------------------------------
// Partitioning: the ring, a rebalance, and hot-key skew per shard.

// Partitioning measures key movement on a rebalance and the load skew a
// hot key puts on its shard, with and without a near cache.
func Partitioning() map[string]any {
	keys := make([]string, 10000)
	for i := range keys {
		keys[i] = fmt.Sprintf("user-%05d", i)
	}
	ring := sp.NewRing(64, sp.ShardNames(8)...)
	before := map[string]string{}
	perShard := map[string]int{}
	for _, k := range keys {
		before[k] = ring.Owner(k)
		perShard[before[k]]++
	}
	minS, maxS := len(keys), 0
	for _, n := range perShard {
		minS, maxS = min(minS, n), max(maxS, n)
	}
	ring.Add("shard-8")
	movedRing, movedMod := 0, 0
	for _, k := range keys {
		if ring.Owner(k) != before[k] {
			movedRing++
		}
		if sp.HashKey(k)%8 != sp.HashKey(k)%9 {
			movedMod++
		}
	}
	// Rebalance on a live store: entries that moved are dropped.
	st := sp.NewStore(8)
	in := sp.NewInstance("app-0", st, 1)
	p := sp.MustPolicy(sp.ModeNone, time.Minute)
	for _, k := range keys {
		in.Seed(&p, k, "v1", 1, 0, sp.Epoch)
	}
	dropped := st.AddShard("shard-8")

	// Hot-key skew: 20,000 req/s for 10 s over 1,000 Zipf keys, 100
	// instances, 8 shards; then the same with a near cache (1 s) in each
	// instance for the 10 hottest keys.
	zkeys, cdf := zipf(1000, 1)
	skew := func(near bool) map[string]any {
		store := sp.NewStore(8)
		inst := make([]*sp.NearCache, 100)
		for i := range inst {
			inst[i] = sp.NewNearCache(zkeys[:10], time.Second)
		}
		rng := rand.New(rand.NewPCG(11, 12))
		t := time.Duration(0)
		reads := map[string]int{}
		total := 0
		for t < 10*time.Second {
			t += time.Duration(rng.ExpFloat64() / 20000 * float64(time.Second))
			k := zkeys[sort.SearchFloat64s(cdf, rng.Float64())]
			i := rng.IntN(100)
			now := sp.Epoch.Add(t)
			if near {
				if _, ok := inst[i].Get(k, now); ok {
					continue
				}
			}
			reads[store.Owner(k)]++
			total++
			if near {
				inst[i].Put(k, sp.Entry{Value: "v1"}, now)
			}
		}
		maxR, minR := 0, total
		for _, n := range reads {
			maxR, minR = max(maxR, n), min(minR, n)
		}
		return map[string]any{
			"store_reads":            total,
			"busiest_shard_share":    math.Round(float64(maxR)/float64(total)*1000) / 1000,
			"quietest_shard_share":   math.Round(float64(minR)/float64(total)*1000) / 1000,
			"busiest_shard_reads_ps": maxR / 10,
			"hottest_key_shard":      store.Owner(zkeys[0]),
		}
	}
	return map[string]any{
		"ring": map[string]any{
			"keys": len(keys), "shards": 8, "vnodes_per_shard": 64,
			"min_keys_per_shard": minS, "max_keys_per_shard": maxS,
			"moved_adding_9th_shard_ring_pct": math.Round(float64(movedRing)/float64(len(keys))*1000) / 10,
			"moved_adding_9th_shard_mod_pct":  math.Round(float64(movedMod)/float64(len(keys))*1000) / 10,
			"cached_entries_dropped_on_add":   dropped,
		},
		"hot_key_skew": map[string]any{
			"setup":               "20,000 req/s for 10 s, 1,000 keys (Zipf s = 1), 100 instances, 8 shards (ideal share 0.125)",
			"no_near_cache":       skew(false),
			"near_cache_top10_1s": skew(true),
		},
	}
}
