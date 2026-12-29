// Package sim is the deterministic half of make load-test: a discrete-event
// simulation on a virtual clock that drives the real affinity methods, the
// real Pool, StickTable, CookieCodec, session Store with Resolve and
// replication, and the real LRU caches, with a modelled workload:
//
//   - 20,000 users with a Zipf mix of activity (a few heavy users), 2,000
//     requests/s Poisson for 90 s, 20% of them writes to the user's cart;
//   - 30% of users behind one corporate NAT address and 10% behind another;
//   - 4 backends (b1 to b4) with 4 worker slots each and an LRU cache of
//     1,000 users: a cache hit costs 1 ms, a miss 8 ms (a database read);
//   - b2 crashes at 30 s (its queued requests fail, its sessions and cache
//     are gone); the proxy notices on the next request it sends there (a
//     refused connection), marks it down and retries once on the failover
//     node; b5 joins with an empty cache at 60 s.
//
// The same seed gives the same numbers on every machine, so the results are
// in tests/regression/golden and checked by a test.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"container/heap"
	"context"
	"fmt"
	"math"
	"sort"
	"strings"
	"time"

	sticky "tutorials/system-design/scalability/sticky-sessions"
)

// Workload is the modelled traffic and cluster.
type Workload struct {
	Users      int       `json:"users"`
	RatePerS   float64   `json:"rate_per_s"`
	DurationS  float64   `json:"duration_s"`
	ZipfS      float64   `json:"zipf_s"`
	WriteRatio float64   `json:"write_ratio"`
	NATShares  []float64 `json:"nat_shares"` // share of users behind each shared address
	Nodes      int       `json:"initial_nodes"`
	Slots      int       `json:"slots_per_node"`
	CacheSize  int       `json:"cache_users_per_node"`
	HitMs      float64   `json:"cache_hit_ms"`
	MissMs     float64   `json:"cache_miss_ms"`
	TransferMs float64   `json:"transfer_ms"`     // pulling a session from another node
	SyncReplMs float64   `json:"sync_repl_ms"`    // a synchronous replica write
	StoreMs    float64   `json:"shared_store_ms"` // a shared session store read or write
	RefusedMs  float64   `json:"refused_ms"`      // a refused connection before the retry
	AsyncLagMs float64   `json:"async_lag_ms"`
	KillAtS    float64   `json:"kill_at_s"`
	KillNode   string    `json:"kill_node"`
	AddAtS     float64   `json:"add_at_s"`
	AddNode    string    `json:"add_node"`
	Seed       uint64    `json:"seed"`
}

// DefaultWorkload is the workload of make load-test.
func DefaultWorkload() Workload {
	return Workload{
		Users: 20000, RatePerS: 2000, DurationS: 90, ZipfS: 1.0, WriteRatio: 0.2,
		NATShares: []float64{0.30, 0.10},
		Nodes:     4, Slots: 4, CacheSize: 1000, HitMs: 1.0, MissMs: 8, TransferMs: 2, SyncReplMs: 0.5,
		StoreMs: 1.0, RefusedMs: 0.5, AsyncLagMs: 200,
		KillAtS: 30, KillNode: "b2", AddAtS: 60, AddNode: "b5", Seed: 42,
	}
}

// Config is one row of a table.
type Config struct {
	Name        string             `json:"name"`
	Method      string             `json:"method"` // round-robin, source-ip, cookie, session-hash, consistent-hash
	Bound       float64            `json:"bound,omitempty"`
	SharedStore bool               `json:"shared_store,omitempty"`
	Replication sticky.Replication `json:"replication"`
	Migrate     bool               `json:"migrate"`
}

// MethodComparison is the main table: every method with synchronous
// replication to a secondary and migration of moved sessions.
func MethodComparison() []Config {
	return []Config{
		{Name: "round robin + shared store", Method: "round-robin", SharedStore: true, Replication: sticky.ReplicateNone},
		{Name: "source IP hash", Method: "source-ip", Replication: sticky.ReplicateSync, Migrate: true},
		{Name: "cookie (HMAC)", Method: "cookie", Replication: sticky.ReplicateSync, Migrate: true},
		{Name: "session id hash (mod N)", Method: "session-hash", Replication: sticky.ReplicateSync, Migrate: true},
		{Name: "consistent hash", Method: "consistent-hash", Replication: sticky.ReplicateSync, Migrate: true},
		{Name: "consistent hash, bounded 1.25", Method: "consistent-hash", Bound: 1.25, Replication: sticky.ReplicateSync, Migrate: true},
	}
}

// StateComparison is the second table: what the crash and the new node do
// to session state, by replication and migration.
func StateComparison() []Config {
	return []Config{
		{Name: "ring, no replica, no migration", Method: "consistent-hash", Replication: sticky.ReplicateNone},
		{Name: "ring, no replica, migration", Method: "consistent-hash", Replication: sticky.ReplicateNone, Migrate: true},
		{Name: "ring, async replica, migration", Method: "consistent-hash", Replication: sticky.ReplicateAsync, Migrate: true},
		{Name: "ring, sync replica, migration", Method: "consistent-hash", Replication: sticky.ReplicateSync, Migrate: true},
		{Name: "mod N, sync replica, no migration", Method: "session-hash", Replication: sticky.ReplicateSync},
	}
}

// Phase is one of the three periods of the run.
type Phase struct {
	Name     string           `json:"name"`
	Requests map[string]int   `json:"requests_per_node"`
	Spread   sticky.LoadStats `json:"spread"`
}

// NodeLatency is one backend's latency percentiles over the whole run.
type NodeLatency struct {
	Node     string  `json:"node"`
	Requests int     `json:"requests"`
	P50Ms    float64 `json:"p50_ms"`
	P95Ms    float64 `json:"p95_ms"`
	P99Ms    float64 `json:"p99_ms"`
}

// Result is what one configuration measured.
type Result struct {
	Name         string         `json:"name"`
	Requests     int            `json:"requests"`
	OK           int            `json:"ok"`
	Errors       int            `json:"errors"`
	ErrorPct     float64        `json:"error_pct"`
	ThroughputPS float64        `json:"throughput_per_s"`
	P50Ms        float64        `json:"p50_ms"`
	P95Ms        float64        `json:"p95_ms"`
	P99Ms        float64        `json:"p99_ms"`
	CacheHitPct  float64        `json:"cache_hit_pct"`
	Phases       []Phase        `json:"phases"`
	PerNode      []NodeLatency  `json:"per_node"`
	Reasons      map[string]int `json:"routing_reasons"`
	SessionsLost int            `json:"sessions_lost"`    // a user with a cart saw an empty one
	StaleReads   int            `json:"stale_reads"`      // a user saw an older cart than the last one acknowledged
	Transfers    int            `json:"transfers"`        // sessions pulled from another node
	RemoteOps    int            `json:"remote_ops"`       // spilled requests that used the state at its owner
	MovedAtAdd   float64        `json:"moved_at_add_pct"` // of users active before the add, share whose node changed
	NewNodeShare float64        `json:"new_node_share_pct"`
}

type evKind int

const (
	evDone evKind = iota
	evKill
	evAdd
	evReplica
)

type event struct {
	at   float64 // seconds
	seq  uint64
	kind evKind
	req  *req
	rep  *replicaMsg
}

type evHeap []event

func (h evHeap) Len() int { return len(h) }
func (h evHeap) Less(i, j int) bool {
	if h[i].at != h[j].at {
		return h[i].at < h[j].at
	}
	return h[i].seq < h[j].seq
}
func (h evHeap) Swap(i, j int) { h[i], h[j] = h[j], h[i] }
func (h *evHeap) Push(x any)   { *h = append(*h, x.(event)) }
func (h *evHeap) Pop() any {
	old := *h
	e := old[len(old)-1]
	*h = old[:len(old)-1]
	return e
}

type req struct {
	user    *user
	node    string
	arrival float64
	service float64
	write   bool
	version uint64 // the version this request saw or wrote
	failed  bool
}

type replicaMsg struct {
	from, to string
	s        sticky.Session
	mark     string // the secondary and its run, noted once the copy is there
}

type user struct {
	id, sid, ip string
	cookie      string
	truth       uint64 // last version acknowledged to the user
	seen        bool
	lastBefore  string // last node before the add
	firstAfter  string // first node after the add
}

type backend struct {
	id    string
	alive bool
	busy  int
	queue []*req
	store *sticky.Store
	cache *sticky.LRU
	lat   []float64
}

// Run simulates one configuration.
func Run(w Workload, cfg Config) Result {
	clock := sticky.NewManualClock(sticky.Epoch)
	sticks := sticky.NewStickTable(10*time.Minute, 0)
	pool := sticky.NewPool(clock, sticks)
	backends := map[string]*backend{}
	addNode := func(id string) {
		backends[id] = &backend{id: id, alive: true, store: sticky.NewStore(), cache: sticky.NewLRU(w.CacheSize)}
		pool.Add(id, "sim://"+id)
	}
	for i := 1; i <= w.Nodes; i++ {
		addNode(fmt.Sprintf("b%d", i))
	}
	method := newMethod(cfg)

	rng := sticky.NewRand(w.Seed)
	zipf := sticky.NewZipf(w.Users, w.ZipfS)
	users := make([]*user, w.Users)
	natCut := []float64{}
	acc := 0.0
	for _, s := range w.NATShares {
		acc += s
		natCut = append(natCut, acc)
	}
	for i := range users {
		id := fmt.Sprintf("u%05d", i)
		u := &user{id: id, sid: "s-" + id}
		bucket := float64(sticky.Hash64("nat/"+id)%10000) / 10000
		u.ip = fmt.Sprintf("10.%d.%d.%d", 1+i/62500, (i/250)%250, 1+i%250)
		for k, cut := range natCut {
			if bucket < cut {
				u.ip = fmt.Sprintf("198.51.100.%d", 7+k)
				break
			}
		}
		users[i] = u
	}
	// Rank r of the Zipf mix is user perm[r], so activity is not tied to ids.
	perm := make([]int, w.Users)
	for i := range perm {
		perm[i] = i
	}
	prng := sticky.NewRand(w.Seed ^ 0x5eed)
	for i := len(perm) - 1; i > 0; i-- {
		j := prng.Intn(i + 1)
		perm[i], perm[j] = perm[j], perm[i]
	}

	res := Result{Name: cfg.Name, Reasons: map[string]int{}}
	var events evHeap
	var seq uint64
	push := func(e event) {
		seq++
		e.seq = seq
		heap.Push(&events, e)
	}
	push(event{at: w.KillAtS, kind: evKill})
	push(event{at: w.AddAtS, kind: evAdd})

	var lat []float64
	phaseOf := func(t float64) int {
		switch {
		case t < w.KillAtS:
			return 0
		case t < w.AddAtS:
			return 1
		}
		return 2
	}
	phaseCounts := []map[string]int{{}, {}, {}}
	hits, misses := 0, 0

	start := func(b *backend, r *req, now float64) {
		b.busy++
		push(event{at: now + r.service, kind: evDone, req: r})
	}
	finish := func(r *req, now float64, ok bool) {
		pool.Release(r.node)
		if !ok {
			res.Errors++
			return
		}
		res.OK++
		ms := (now - r.arrival) * 1000
		lat = append(lat, ms)
		backends[r.node].lat = append(backends[r.node].lat, ms)
		if r.version > r.user.truth {
			r.user.truth = r.version
		}
	}

	arrival := rng.ExpFloat64() / w.RatePerS
	for {
		next := math.Inf(1)
		if len(events) > 0 {
			next = events[0].at
		}
		if arrival >= w.DurationS && len(events) == 0 {
			break
		}
		if arrival < w.DurationS && arrival <= next {
			now := arrival
			clock.Set(sticky.Epoch.Add(time.Duration(now * float64(time.Second))))
			arrival += rng.ExpFloat64() / w.RatePerS
			u := users[perm[zipf.Draw(rng)]]
			write := rng.Float64() < w.WriteRatio
			res.Requests++
			r := &req{user: u, arrival: now, write: write}
			extra := 0.0
			var d sticky.Decision
			for attempt := 0; attempt < 2; attempt++ {
				d = method.Route(sticky.Request{ClientIP: u.ip, SessionID: u.sid, Cookie: u.cookie}, pool, clock.Now())
				if d.Node == "" || backends[d.Node].alive {
					break
				}
				// A refused connection: passive health check, then one retry.
				pool.MarkDown(d.Node)
				extra += w.RefusedMs / 1000
				res.Reasons["refused_retry"]++
			}
			res.Reasons[d.Reason]++
			if d.Node == "" || !backends[d.Node].alive {
				res.Errors++
				continue
			}
			if d.SetCookie != "" {
				u.cookie = d.SetCookie
			}
			b := backends[d.Node]
			r.node = d.Node
			phaseCounts[phaseOf(now)][d.Node]++
			if now < w.AddAtS {
				u.lastBefore = d.Owner
			} else if u.firstAfter == "" {
				u.firstAfter = d.Owner
			}

			svc := w.HitMs
			if b.cache.Touch(u.id) {
				hits++
			} else {
				misses++
				svc = w.MissMs
			}
			// The stick table records where the state lives (the owner). One
			// request is handled at a time here, so Enter never waits.
			visit, err := sticks.Enter(context.Background(), u.sid, d.Owner, pool.Run(d.Owner), clock.Now())
			if err != nil {
				panic(err)
			}
			owner := backends[d.Owner]
			if d.Owner != d.Node {
				// Bounded-load spill: one internal round trip to the owner,
				// which carries a write too. The owner's own work for it is
				// not modelled: it takes none of the owner's slots.
				res.RemoteOps++
				svc += w.TransferMs
			}
			if cfg.SharedStore {
				svc += w.StoreMs
				if write {
					svc += w.StoreMs
					u.truth++ // the store is the single copy; it is never lost
				}
				r.version = u.truth
				visit.Leave(sticky.Held, visit.Want, "", d.Owner, clock.Now())
			} else {
				s, src := sticky.Resolve(owner.store, visit.Lookup(cfg.Migrate),
					func(node, id string) (sticky.Session, bool, error) {
						ob := backends[node]
						if ob == nil || !ob.alive {
							return sticky.Session{}, false, fmt.Errorf("%s is down", node)
						}
						svc += w.TransferMs // one round trip, also when it has nothing
						s, ok := ob.store.Take(id)
						return s, ok, nil
					})
				switch {
				case src == sticky.SourcePulled:
					res.Transfers++
				case src == sticky.SourceLost && u.truth > 0:
					// Only a session with something in it counts as lost.
					res.SessionsLost++
					u.truth = 0
				}
				if src != sticky.SourceLost && s.Version < u.truth {
					res.StaleReads++
					u.truth = s.Version
				}
				if write {
					s.Add(fmt.Sprintf("i%d", s.Version+1), clock.Now())
					owner.store.Put(s)
				}
				copyAt := d.Owner // no copy wanted
				if s.Version > 0 && cfg.Replication != sticky.ReplicateNone {
					to := fmt.Sprintf("%s.%d", d.Secondary, pool.Run(d.Secondary))
					if d.Secondary != "" && sticky.NeedsCopy(s, write, src, to, clock.Now(), 0) {
						msg := &replicaMsg{from: d.Owner, to: d.Secondary, s: s}
						if cfg.Replication == sticky.ReplicateSync {
							svc += w.SyncReplMs
							if !deliver(backends, msg) {
								to = ""
							}
							owner.store.Copied(s.ID, s.Stamp(), to, clock.Now())
						} else {
							msg.mark = to
							push(event{at: now + w.AsyncLagMs/1000, kind: evReplica, rep: msg})
							owner.store.Copying(s.ID, s.Stamp(), to, clock.Now())
						}
						s, _ = owner.store.Get(s.ID)
					}
					copyAt = s.CopyHolder()
				}
				visit.Leave(sticky.Held, s.Stamp(), d.Secondary, copyAt, clock.Now())
				r.version = s.Version
			}
			u.seen = true
			r.service = svc/1000 + extra
			pool.Acquire(d.Node)
			if b.busy < w.Slots {
				start(b, r, now)
			} else {
				b.queue = append(b.queue, r)
			}
			continue
		}

		e := heap.Pop(&events).(event)
		now := e.at
		clock.Set(sticky.Epoch.Add(time.Duration(now * float64(time.Second))))
		switch e.kind {
		case evDone:
			if e.req.failed {
				continue
			}
			b := backends[e.req.node]
			b.busy--
			finish(e.req, now, true)
			if len(b.queue) > 0 {
				r := b.queue[0]
				b.queue = b.queue[1:]
				start(b, r, now)
			}
		case evKill:
			b := backends[w.KillNode]
			b.alive = false
			// Everything queued or running on it fails; its state is gone.
			for _, r := range b.queue {
				r.failed = true
				finish(r, now, false)
			}
			b.queue = nil
			for i := range events {
				if events[i].kind == evDone && events[i].req.node == b.id && !events[i].req.failed {
					events[i].req.failed = true
					finish(events[i].req, now, false)
				}
			}
			b.busy = 0
			b.store = sticky.NewStore()
			b.cache = sticky.NewLRU(w.CacheSize)
		case evAdd:
			addNode(w.AddNode)
		case evReplica:
			if backends[e.rep.from].alive {
				if !deliver(backends, e.rep) {
					e.rep.mark = ""
				}
				backends[e.rep.from].store.Copied(e.rep.s.ID, e.rep.s.Stamp(), e.rep.mark, clock.Now())
			}
		}
	}

	res.ErrorPct = sticky.Round(100*float64(res.Errors)/float64(max(1, res.Requests)), 3)
	res.ThroughputPS = sticky.Round(float64(res.OK)/w.DurationS, 1)
	res.P50Ms = sticky.Round(sticky.Percentile(lat, 50), 2)
	res.P95Ms = sticky.Round(sticky.Percentile(lat, 95), 2)
	res.P99Ms = sticky.Round(sticky.Percentile(lat, 99), 2)
	res.CacheHitPct = sticky.Round(100*float64(hits)/float64(max(1, hits+misses)), 1)
	names := []string{fmt.Sprintf("0-%.0f s", w.KillAtS), fmt.Sprintf("%.0f-%.0f s", w.KillAtS, w.AddAtS), fmt.Sprintf("%.0f-%.0f s", w.AddAtS, w.DurationS)}
	for i, pc := range phaseCounts {
		var loads []float64
		for _, n := range nodesIn(backends) {
			// A phase counts the nodes that were alive and members in it.
			if (n == w.KillNode && i > 0) || (n == w.AddNode && i < 2) {
				continue
			}
			loads = append(loads, float64(pc[n]))
		}
		res.Phases = append(res.Phases, Phase{Name: names[i], Requests: pc, Spread: sticky.Spread(loads)})
	}
	for _, n := range nodesIn(backends) {
		b := backends[n]
		res.PerNode = append(res.PerNode, NodeLatency{Node: n, Requests: len(b.lat),
			P50Ms: sticky.Round(sticky.Percentile(b.lat, 50), 2), P95Ms: sticky.Round(sticky.Percentile(b.lat, 95), 2),
			P99Ms: sticky.Round(sticky.Percentile(b.lat, 99), 2)})
	}
	moved, active := 0, 0
	for _, u := range users {
		if u.lastBefore != "" && u.firstAfter != "" && u.lastBefore != w.KillNode {
			active++
			if u.firstAfter != u.lastBefore {
				moved++
			}
		}
	}
	res.MovedAtAdd = sticky.Round(100*float64(moved)/float64(max(1, active)), 1)
	total3 := 0
	for _, c := range phaseCounts[2] {
		total3 += c
	}
	res.NewNodeShare = sticky.Round(100*float64(phaseCounts[2][w.AddNode])/float64(max(1, total3)), 1)
	return res
}

// deliver hands a copy to the secondary and reports whether it is there.
func deliver(backends map[string]*backend, m *replicaMsg) bool {
	b := backends[m.to]
	return b != nil && b.alive && (b.store.ApplyReplica(m.s) || b.store.Holds(m.s.ID, m.s.Stamp()))
}

func nodesIn(m map[string]*backend) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}

func newMethod(cfg Config) sticky.Method {
	switch cfg.Method {
	case "round-robin":
		return &sticky.RoundRobin{}
	case "source-ip":
		return &sticky.SourceIPHash{}
	case "cookie":
		return &sticky.CookieInsert{Codec: sticky.NewCookieCodec("k1", []byte("simulation secret"))}
	case "session-hash":
		return sticky.SessionHash{}
	case "consistent-hash":
		return &sticky.ConsistentHash{Bound: cfg.Bound}
	}
	panic("sim: unknown method " + cfg.Method)
}

// RunAll runs every configuration with the default workload.
func RunAll(cfgs []Config) []Result {
	w := DefaultWorkload()
	out := make([]Result, 0, len(cfgs))
	for _, c := range cfgs {
		out = append(out, Run(w, c))
	}
	return out
}

// MethodTable formats the method comparison.
func MethodTable(rs []Result) string {
	var sb strings.Builder
	fmt.Fprintf(&sb, "%-31s %9s %7s %7s %7s %8s %6s %8s %8s %6s %7s %7s\n",
		"configuration", "req/s", "errors", "p50 ms", "p95 ms", "p99 ms", "CV", "max/avg", "hit %", "lost", "moved", "b5 %")
	for _, r := range rs {
		sp := r.Phases[0].Spread
		fmt.Fprintf(&sb, "%-31s %9.1f %6.3f%% %7.2f %7.2f %8.2f %6.3f %8.3f %7.1f%% %6d %6.1f%% %6.1f%%\n",
			r.Name, r.ThroughputPS, r.ErrorPct, r.P50Ms, r.P95Ms, r.P99Ms, sp.CV, sp.MaxOverAvg, r.CacheHitPct,
			r.SessionsLost, r.MovedAtAdd, r.NewNodeShare)
	}
	return sb.String()
}

// StateTable formats the state comparison.
func StateTable(rs []Result) string {
	var sb strings.Builder
	fmt.Fprintf(&sb, "%-34s %7s %6s %7s %10s %7s %8s\n", "configuration", "errors", "lost", "stale", "transfers", "moved", "p99 ms")
	for _, r := range rs {
		fmt.Fprintf(&sb, "%-34s %6.3f%% %6d %7d %10d %6.1f%% %8.2f\n",
			r.Name, r.ErrorPct, r.SessionsLost, r.StaleReads, r.Transfers, r.MovedAtAdd, r.P99Ms)
	}
	return sb.String()
}

// PerNodeTable formats per-backend latency for some results.
func PerNodeTable(rs []Result) string {
	var sb strings.Builder
	fmt.Fprintf(&sb, "%-31s %-4s %9s %8s %8s %9s\n", "configuration", "node", "requests", "p50 ms", "p95 ms", "p99 ms")
	for _, r := range rs {
		for _, n := range r.PerNode {
			fmt.Fprintf(&sb, "%-31s %-4s %9d %8.2f %8.2f %9.2f\n", r.Name, n.Node, n.Requests, n.P50Ms, n.P95Ms, n.P99Ms)
		}
	}
	return sb.String()
}
