// Package sim is the deterministic load simulation behind make load-test:
// the same 30 seconds of traffic against four versions of the service, on a
// virtual clock. The check servers, caches, index, lock table and breakers
// are the real code; the store's speed and the distances are numbers added
// to each request's meter, so a run gives the same result everywhere.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"context"
	"fmt"
	"math"
	"math/rand/v2"
	"sort"
	"sync"
	"time"

	ps "tutorials/system-design/full-systems/permission-service"
	"tutorials/system-design/full-systems/permission-service/internal/oracle"
)

// The costs of the simulated machines and networks.
const (
	HopTime   = time.Millisecond       // gateway, hop to the check server, cache lookup
	IndexTime = 500 * time.Microsecond // one question to the group index
)

// StoreTime returns the time of one round trip to a replica in the region:
// 1.5 ms plus a random part of 1 ms on average, and one in a hundred takes
// 30 to 60 ms (a compaction, a lost packet, a busy neighbour).
func StoreTime(r *rand.Rand) time.Duration {
	if r.IntN(100) == 0 {
		return 30*time.Millisecond + time.Duration(r.Float64()*30*float64(time.Millisecond))
	}
	return 1500*time.Microsecond + time.Duration(r.ExpFloat64()*float64(time.Millisecond))
}

// HedgedTime is how long a read takes if hedge may send a second request.
func HedgedTime(h *ps.Hedge, r *rand.Rand) time.Duration {
	took, delay := StoreTime(r), h.Delay()
	if took > delay && h.Take() {
		took = min(took, delay+StoreTime(r))
	}
	h.Observe(took)
	return took
}

// Workload describes the traffic and the data.
type Workload struct {
	Seconds       int     `json:"seconds"`
	ChecksPerSec  int     `json:"checks_per_second"`
	WritesPerSec  float64 `json:"writes_per_second"`
	Leavers       int     `json:"leavers"` // people removed just before new content is saved, who then come back
	Joiners       int     `json:"joiners"` // people who are let in just before that, and come as often
	Visits        int     `json:"visits_each"`
	Users         int     `json:"users"`
	Active        int     `json:"active_users"`  // of these, who open documents
	Desk          int     `json:"docs_per_user"` // the documents an active user works with
	Groups        int     `json:"groups"`
	Folders       int     `json:"folders"`
	Docs          int     `json:"docs"`
	Zipf          float64 `json:"zipf"`
	RoundingSecs  float64 `json:"rounding_s"`
	EULagMs       int     `json:"eu_west_lag_ms"`
	APLagMs       int     `json:"ap_south_lag_ms"`
	TimeoutMs     int     `json:"timeout_ms"` // of one request, as at the gateway
	Seed          uint64  `json:"seed"`
	ServersPerReg int     `json:"check_servers_per_region"`
}

// DefaultWorkload is what make load-test runs.
func DefaultWorkload() Workload {
	return Workload{Seconds: 30, ChecksPerSec: 1000, WritesPerSec: 4, Leavers: 60, Joiners: 60, Visits: 3, Users: 2000, Active: 300, Desk: 10, Groups: 200, Folders: 300,
		Docs: 3000, Zipf: 1.1, RoundingSecs: 5, EULagMs: 300, APLagMs: 600, TimeoutMs: 2000, Seed: 11, ServersPerReg: 3}
}

// Variant is one version of the service.
type Variant struct {
	Name  string
	Check ps.CheckConfig
}

// Variants are the four that the load test compares.
func Variants(w Workload) []Variant {
	round := time.Duration(w.RoundingSecs * float64(time.Second))
	return []Variant{
		{"no cache, no index", ps.CheckConfig{NoCache: true, NoIndex: true, Tuples: -1}},
		{"cache", ps.CheckConfig{NoIndex: true, Rounding: round}},
		{"cache + index", ps.CheckConfig{Rounding: round}},
		{"cache + index, tokens ignored", ps.CheckConfig{Rounding: round, BugIgnoreTokens: true}},
	}
}

// Result is what one variant measured.
type Result struct {
	Name          string         `json:"name"`
	Checks        int            `json:"checks"`
	P50Ms         float64        `json:"p50_ms"`
	P95Ms         float64        `json:"p95_ms"`
	P99Ms         float64        `json:"p99_ms"`
	ReadsPerCheck float64        `json:"store_reads_per_check"`
	StoreReads    int64          `json:"store_reads"`
	HitPct        float64        `json:"hit_pct"` // whole checks answered from the cache
	Sources       map[string]int `json:"sources"`
	HandedOver    int            `json:"handed_to_main_region"` // the region did not have the version yet
	Allowed       int            `json:"allowed"`
	Denied        int            `json:"denied"`
	Refused       int            `json:"refused"`
	WrongAllowed  int            `json:"wrong_allowed"`
	WrongDenied   int            `json:"wrong_denied"`
	LeaverVisits  int            `json:"leaver_visits"`
	LeaverLetIn   int            `json:"leaver_let_in"`
	NotAtVersion  int            `json:"differs_from_oracle_at_its_version"`
	Commits       int            `json:"commits"`
}

// event is one thing that happens. Exactly one of the fields is used.
type event struct {
	at      time.Duration
	check   *visit
	changes []ps.Change
	save    int // 1 + the document whose content is saved
}

type visit struct {
	region string
	doc    int
	user   ps.Object
	leaver bool
}

func object(typ string, i int) ps.Object { return ps.Object{Type: typ, ID: fmt.Sprint(i)} }

func tuple(o ps.Object, rel string, sub ps.Object, subRel string) ps.Tuple {
	return ps.Tuple{Object: o, Relation: rel, Subject: ps.Subject{Object: sub, Relation: subRel}}
}

func members(i int) ps.Object { return object("group", i) }

// world is the data before the traffic starts: a tree of groups, a tree of
// folders shared with groups, and documents in them.
func world(w Workload, r *rand.Rand) []ps.Change {
	var out []ps.Change
	add := func(t ps.Tuple) { out = append(out, ps.Change{Add: true, Tuple: t}) }
	for i := 1; i < w.Groups; i++ {
		add(tuple(members((i-1)/3), "member", members(i), "member"))
	}
	for u := 0; u < w.Users; u++ {
		g := r.IntN(w.Groups)
		add(tuple(members(g), "member", object("user", u), ""))
	}
	for f := 0; f < w.Folders; f++ {
		if f > 0 {
			add(tuple(object("folder", f), "parent", object("folder", (f-1)/4), ""))
		}
		add(tuple(object("folder", f), "viewer", members(1+r.IntN(w.Groups-1)), "member"))
		add(tuple(object("folder", f), "owner", object("user", r.IntN(w.Users)), ""))
	}
	for d := 0; d < w.Docs; d++ {
		add(tuple(object("doc", d), "parent", object("folder", r.IntN(w.Folders)), ""))
		add(tuple(object("doc", d), "owner", object("user", r.IntN(w.Users)), ""))
		if d%5 == 0 {
			add(tuple(object("doc", d), "viewer", members(r.IntN(w.Groups)), "member"))
		}
	}
	for i := 0; i < w.Leavers; i++ {
		add(leaverTuple(w, i))
	}
	return out
}

// leaverTuple is the access that leaver i will lose: half of them are named
// on the document, the others are in a group that is.
func leaverTuple(w Workload, i int) ps.Tuple {
	who := leaver(i)
	doc := leaverDoc(w, i)
	if i%2 == 0 {
		return tuple(object("doc", doc), "viewer", who, "")
	}
	return tuple(members(doc%5), "member", who, "")
}

// leaverDoc is a document that leaver i can open. Every fifth document is
// shared with a group in world; the sharing for the leavers' groups is added
// by schedule before the traffic starts.
func leaverDoc(w Workload, i int) int { return (i * 7) % w.Docs }

// Zipf returns a function that picks 0 to n-1 with probability 1/(i+1)^s.
func Zipf(r *rand.Rand, s float64, n int) func() int {
	sums := make([]float64, n)
	total := 0.0
	for i := range sums {
		total += 1 / math.Pow(float64(i+1), s)
		sums[i] = total
	}
	return func() int { return sort.SearchFloat64s(sums, r.Float64()*total) }
}

// schedule writes the whole traffic down in advance, so that every variant
// gets exactly the same.
func schedule(w Workload, regions []string) []event {
	r := rand.New(rand.NewPCG(w.Seed, 1))
	setup := world(w, r)
	for i := 1; i < w.Leavers; i += 2 {
		d := leaverDoc(w, i)
		setup = append(setup, ps.Change{Add: true, Tuple: tuple(object("doc", d), "viewer", members(d%5), "member")})
	}
	pick := Zipf(r, w.Zipf, w.Docs)
	desks := make([][]int, w.Active)
	for u := range desks {
		for len(desks[u]) < w.Desk {
			d := pick()
			desks[u] = append(desks[u], d)
			switch r.IntN(3) { // a third is shared by name, a third by group, and the rest is luck
			case 0:
				setup = append(setup, ps.Change{Add: true, Tuple: tuple(object("doc", d), "viewer", object("user", u), "")})
			case 1:
				g := members(r.IntN(w.Groups))
				setup = append(setup, ps.Change{Add: true, Tuple: tuple(g, "member", object("user", u), "")},
					ps.Change{Add: true, Tuple: tuple(object("doc", d), "viewer", g, "member")})
			}
		}
	}
	setup = unique(setup)
	events := []event{{changes: setup}}
	start := 10 * time.Second // everything has reached every region by then
	span := time.Duration(w.Seconds) * time.Second
	when := func() time.Duration { return start + time.Duration(r.Float64()*float64(span)) }
	for i := 0; i < w.Seconds*w.ChecksPerSec; i++ {
		u := r.IntN(w.Active)
		region := regions[u%len(regions)]
		if r.IntN(10) == 0 { // travelling, or a link sent to a colleague
			region = regions[r.IntN(len(regions))]
		}
		doc := desks[u][r.IntN(w.Desk)]
		if r.IntN(10) == 0 { // something that is not on the desk
			doc = pick()
		}
		events = append(events, event{at: when(), check: &visit{region, doc, object("user", u), false}})
	}
	for i := 0; i < int(w.WritesPerSec*float64(w.Seconds)); i++ {
		at := when()
		switch r.IntN(4) {
		case 0: // somebody changes teams
			events = append(events, event{at: at, changes: []ps.Change{{Add: r.IntN(2) == 0,
				Tuple: tuple(members(r.IntN(w.Groups)), "member", object("user", r.IntN(w.Users)), "")}}})
		case 1: // a document is shared with one person, or that is taken back
			events = append(events, event{at: at, changes: []ps.Change{{Add: r.IntN(3) > 0,
				Tuple: tuple(object("doc", pick()), "viewer", object("user", r.IntN(w.Users)), "")}}})
		case 2: // a person is banned from a document
			events = append(events, event{at: at, changes: []ps.Change{{Add: true,
				Tuple: tuple(object("doc", pick()), "banned", object("user", r.IntN(w.Users)), "")}}})
		default: // new content
			events = append(events, event{at: at, save: 1 + pick()})
		}
	}
	for i := 0; i < w.Leavers; i++ {
		at, doc, t := when(), leaverDoc(w, i), leaverTuple(w, i)
		events = append(events,
			event{at: at - 3*time.Second, check: &visit{regions[i%len(regions)], doc, t.Subject.Object, false}}, // still welcome
			event{at: at, changes: []ps.Change{{Tuple: t}}},
			event{at: at + 50*time.Millisecond, save: 1 + doc})
		events = append(events, visits(w, r, regions, at, doc, t.Subject.Object, true)...)
	}
	for i := 0; i < w.Joiners; i++ {
		at, doc, who := when(), r.IntN(w.Docs), ps.Object{Type: "user", ID: fmt.Sprintf("joiner-%d", i)}
		events = append(events,
			event{at: at, changes: []ps.Change{{Add: true, Tuple: tuple(object("doc", doc), "viewer", who, "")}}},
			event{at: at + 50*time.Millisecond, save: 1 + doc})
		events = append(events, visits(w, r, regions, at, doc, who, false)...)
	}
	sort.SliceStable(events, func(i, j int) bool { return events[i].at < events[j].at })
	return events
}

// visits lets one person come back a few times within six seconds, in any
// region.
func visits(w Workload, r *rand.Rand, regions []string, at time.Duration, doc int, who ps.Object, leaver bool) []event {
	var out []event
	for v := 0; v < w.Visits; v++ {
		later := 100*time.Millisecond + time.Duration(r.Float64()*6*float64(time.Second))
		out = append(out, event{at: at + later, check: &visit{regions[r.IntN(len(regions))], doc, who, leaver}})
	}
	return out
}

func unique(changes []ps.Change) []ps.Change {
	seen := map[ps.Tuple]bool{}
	var out []ps.Change
	for _, c := range changes {
		if !seen[c.Tuple] {
			seen[c.Tuple] = true
			out = append(out, c)
		}
	}
	return out
}

// Run plays the workload against one variant.
func Run(w Workload, v Variant) Result {
	clock := ps.NewManualClock(ps.Epoch)
	v.Check.NoHedge = true // HedgedTime does the same in virtual time
	places := ps.DefaultRegions()
	places[1].Lag, places[2].Lag = time.Duration(w.EULagMs)*time.Millisecond, time.Duration(w.APLagMs)*time.Millisecond
	c := must(ps.NewCluster(ps.ClusterConfig{Clock: clock, Check: v.Check, Servers: w.ServersPerReg, Regions: places}))
	clock.OnMove(c.Pump)
	speed := rand.New(rand.NewPCG(w.Seed, 2))
	var regions []string
	for _, r := range c.Regions {
		regions = append(regions, r.Name)
		hedge := ps.NewHedge(clock, 20*time.Millisecond)
		for _, x := range r.Replicas {
			x.SetDelay(func() time.Duration { return HedgedTime(hedge, speed) })
		}
	}
	c.Main.SetDelay(func() time.Duration { return StoreTime(speed) })

	o := oracle.New(c.Schema)
	res := Result{Name: v.Name, Sources: map[string]int{}}
	content := make([]saved, w.Docs) // what is stored next to each document's content
	ready := map[string]time.Time{}  // when an answer that is being worked out will be there
	var ms []float64
	for _, e := range schedule(w, regions) {
		clock.Advance(ps.Epoch.Add(e.at).Sub(clock.Now()))
		meter := &ps.Meter{}
		ctx := ps.WithMeter(context.Background(), meter)
		switch {
		case e.changes != nil:
			must(c.Main.Write(ctx, e.changes, nil))
			check(o.Sync(c.Main))
		case e.save > 0:
			doc := object("doc", e.save-1)
			owner := ps.CheckRequest{Object: doc, Relation: "editor", User: object("user", 0)}
			d := must(c.Server(regions[0], doc).ContentCheck(ctx, owner))
			// The app saves in any case: whether user 0 may edit is not what
			// this simulation measures. The token is what matters.
			at := ps.Snapshot{Version: d.Needed, AsOf: clock.Now()}
			content[e.save-1] = saved{c.Tokens.Issue(at), at.Version}
		default:
			limited, cancel := clock.WithTimeout(ctx, time.Duration(w.TimeoutMs)*time.Millisecond)
			ms = append(ms, res.visit(limited, c, o, *e.check, content[e.check.doc], meter, ready))
			cancel()
		}
	}
	res.Checks, res.Commits = len(ms), int(o.Head())
	for _, name := range regions {
		for _, s := range c.Servers[name] {
			res.StoreReads += s.Shared.Stats().Reads
		}
	}
	sort.Float64s(ms)
	res.P50Ms, res.P95Ms, res.P99Ms = Percentile(ms, 50), Percentile(ms, 95), Percentile(ms, 99)
	res.ReadsPerCheck = Round(float64(res.StoreReads)/float64(res.Checks), 3)
	res.HitPct = Round(100*float64(res.Sources[ps.SourceCache])/float64(res.Checks), 1)
	return res
}

type saved struct {
	token   string
	version ps.Version
}

// visit lets one user open one document, compares the answer with the
// oracle and returns the time it took in milliseconds.
func (res *Result) visit(ctx context.Context, c *ps.Cluster, o *oracle.Oracle, x visit, content saved, meter *ps.Meter, ready map[string]time.Time) float64 {
	q := ps.CheckRequest{Object: object("doc", x.doc), Relation: "viewer", User: x.user, Token: content.token}
	d, err := c.Check(ctx, x.region, q)
	now := d.At
	took := HopTime + meter.Elapsed() + time.Duration(d.Work.Index)*IndexTime
	if err != nil {
		res.Refused++
		return Millis(took)
	}
	res.Sources[d.Source]++
	if d.Region != x.region {
		res.HandedOver++
	}
	key := fmt.Sprint(d.Server, d.Version, q.Object, q.User)
	if d.Source == ps.SourceCache {
		// In virtual time an answer is in the cache at once. If the request
		// that worked it out would still be busy, this one waits for it.
		took += max(0, ready[key].Sub(now))
	} else {
		ready[key] = now.Add(took)
	}
	ask := ps.Ask{Set: ps.Subject{Object: q.Object, Relation: q.Relation}, User: q.User}
	res.NotAtVersion += One(o.Allowed(d.Version, ask) != d.Allowed)
	mayBe, mayNot := d.Allowed, !d.Allowed
	if d.Version < content.version || o.Allowed(d.Version, ask) != d.Allowed {
		mayBe, mayNot = o.EverIn(content.version, o.Head(), ask)
	}
	if d.Allowed {
		res.Allowed++
		res.WrongAllowed += One(!mayBe)
	} else {
		res.Denied++
		res.WrongDenied += One(!mayNot)
	}
	if x.leaver {
		res.LeaverVisits++
		res.LeaverLetIn += One(d.Allowed && !mayBe)
	}
	return Millis(took)
}

// RunAll plays the workload against every variant. They share nothing, so
// they run side by side.
func RunAll(w Workload) []Result {
	variants := Variants(w)
	out := make([]Result, len(variants))
	var wg sync.WaitGroup
	for i, v := range variants {
		wg.Add(1)
		go func() {
			defer wg.Done()
			out[i] = Run(w, v)
		}()
	}
	wg.Wait()
	return out
}

// Percentile returns the p-th percentile of sorted samples (nearest rank).
func Percentile(sorted []float64, p float64) float64 {
	return Round(sorted[max(0, int(math.Ceil(p/100*float64(len(sorted))))-1)], 2)
}

// One is 1 if yes, and 0 otherwise.
func One(yes bool) int {
	if yes {
		return 1
	}
	return 0
}

// Millis converts to milliseconds.
func Millis(d time.Duration) float64 { return float64(d) / float64(time.Millisecond) }

// Round rounds to the given number of decimals.
func Round(x float64, decimals int) float64 {
	f := math.Pow(10, float64(decimals))
	return math.Round(x*f) / f
}

func must[T any](v T, err error) T {
	check(err)
	return v
}

// check stops a simulation that went off its script; there is nothing to
// recover in a program that only prints numbers.
func check(err error) {
	if err != nil {
		panic(err)
	}
}
