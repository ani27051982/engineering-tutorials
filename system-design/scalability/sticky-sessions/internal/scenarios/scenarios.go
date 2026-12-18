// Package scenarios holds the deterministic scripts behind the worked
// examples and the regression golden files. cmd/golden writes their output
// to tests/regression/golden, cmd/demo prints it, and the regression tests
// run them again and compare, so the three can never drift apart.
//
// Every scenario runs the real code of the lesson (the affinity methods,
// Pool, StickTable, ConnTable, CookieCodec, Store, Resolve, LRU) on a
// ManualClock with seeded random sources.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"fmt"
	"math"
	"sort"
	"time"

	sticky "tutorials/system-design/scalability/sticky-sessions"
	"tutorials/system-design/scalability/sticky-sessions/internal/sim"
)

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// Examples are the worked examples, in README order.
var Examples = []string{"load_and_cache", "cookie_hmac", "bounded_loads", "failover_and_replication", "drain_and_connections", "rebalancing"}

// All runs every scenario, the simulations included.
func All() Golden {
	g := Golden{
		"load_and_cache":           LoadAndCache(),
		"cookie_hmac":              CookieHMAC(),
		"bounded_loads":            BoundedLoads(),
		"failover_and_replication": FailoverAndReplication(),
		"drain_and_connections":    DrainAndConnections(),
		"rebalancing":              Rebalancing(),
	}
	for k, v := range Simulations() {
		g[k] = v
	}
	return g
}

// Simulations runs the two load-test simulations.
func Simulations() Golden {
	return Golden{
		"load_test_simulation": map[string]any{"workload": sim.DefaultWorkload(), "results": sim.RunAll(sim.MethodComparison())},
		"state_simulation":     map[string]any{"workload": "same as load_test_simulation", "results": sim.RunAll(sim.StateComparison())},
	}
}

// ---------------------------------------------------------------------------
// Shared helpers.

func nodes(n int) []string {
	out := make([]string, n)
	for i := range out {
		out[i] = fmt.Sprintf("b%d", i+1)
	}
	return out
}

func newPool(clock *sticky.ManualClock, ids []string, idle time.Duration) *sticky.Pool {
	p := sticky.NewPool(clock, sticky.NewStickTable(idle, 0))
	for _, id := range ids {
		p.Add(id, "sim://"+id)
	}
	return p
}

type user struct {
	id, sid, ip, cookie string
}

// population builds users, 30% of them behind one NAT address and 10%
// behind another, the rest with their own address.
func population(n int) []*user {
	out := make([]*user, n)
	for i := range out {
		id := fmt.Sprintf("u%05d", i)
		u := &user{id: id, sid: "s-" + id, ip: fmt.Sprintf("10.%d.%d.%d", 1+i/62500, (i/250)%250, 1+i%250)}
		switch b := sticky.Hash64("nat/"+id) % 100; {
		case b < 30:
			u.ip = NATBig
		case b < 40:
			u.ip = NATSmall
		}
		out[i] = u
	}
	return out
}

// The two shared addresses (documentation range, RFC 5737).
const (
	NATBig   = "198.51.100.7"
	NATSmall = "198.51.100.8"
)

func methodByName(name string) sticky.Method {
	switch name {
	case "round-robin":
		return &sticky.RoundRobin{}
	case "source-ip":
		return &sticky.SourceIPHash{}
	case "source-ip-/24":
		return &sticky.SourceIPHash{Prefix24: true}
	case "cookie":
		return &sticky.CookieInsert{Codec: sticky.NewCookieCodec("k1", []byte("example secret"))}
	case "session-hash":
		return sticky.SessionHash{}
	case "consistent-hash":
		return &sticky.ConsistentHash{}
	}
	panic("unknown method " + name)
}

func perNode(ids []string, m map[string]int) []float64 {
	out := make([]float64, len(ids))
	for i, id := range ids {
		out[i] = float64(m[id])
	}
	return out
}

func pct(a, b int) float64 {
	if b == 0 {
		return 0
	}
	return sticky.Round(100*float64(a)/float64(b), 1)
}

// ---------------------------------------------------------------------------
// 1. Load spread, the NAT hot spot and cache warmth, per method.

// MethodLoad is one method's row.
type MethodLoad struct {
	Method      string           `json:"method"`
	Requests    map[string]int   `json:"requests_per_node"`
	Users       map[string]int   `json:"users_per_node"`
	Spread      sticky.LoadStats `json:"spread"`
	CacheHitPct float64          `json:"cache_hit_pct"`
	NATNode     string           `json:"nat_big_node,omitempty"`
}

// CacheRow is one cache size of the warmth sweep.
type CacheRow struct {
	CacheUsers      int     `json:"cache_users_per_node"`
	RoundRobinPct   float64 `json:"round_robin_hit_pct"`
	AffinityPct     float64 `json:"consistent_hash_hit_pct"`
	BackendReadsCut float64 `json:"database_reads_saved_pct"`
}

// LoadAndCache routes one minute of traffic (120,000 requests from 12,000
// users with a Zipf mix, 30% of them behind one NAT address) through each
// method on 4 backends, each with an LRU cache of 800 users.
func LoadAndCache() map[string]any {
	const users, requests, cacheSize = 12000, 120000, 800
	ids := nodes(4)
	pop := population(users)
	natUsers, natSmall := 0, 0
	for _, u := range pop {
		switch u.ip {
		case NATBig:
			natUsers++
		case NATSmall:
			natSmall++
		}
	}
	stream := func(seed uint64) []int {
		rng, z := sticky.NewRand(seed), sticky.NewZipf(users, 1.0)
		perm := sticky.NewRand(seed + 1)
		order := make([]int, users)
		for i := range order {
			order[i] = i
		}
		for i := users - 1; i > 0; i-- {
			j := perm.Intn(i + 1)
			order[i], order[j] = order[j], order[i]
		}
		out := make([]int, requests)
		for i := range out {
			out[i] = order[z.Draw(rng)]
		}
		return out
	}(7)
	run := func(name string, cache int) MethodLoad {
		clock := sticky.NewManualClock(sticky.Epoch)
		pool := newPool(clock, ids, time.Hour)
		m := methodByName(name)
		caches := map[string]*sticky.LRU{}
		for _, id := range ids {
			caches[id] = sticky.NewLRU(cache)
		}
		row := MethodLoad{Method: name, Requests: map[string]int{}, Users: map[string]int{}}
		jar := map[int]string{}
		seen := map[int]bool{}
		hits := 0
		for _, ui := range stream {
			u := pop[ui]
			d := m.Route(sticky.Request{ClientIP: u.ip, SessionID: u.sid, Cookie: jar[ui]}, pool, clock.Now())
			if d.SetCookie != "" {
				jar[ui] = d.SetCookie
			}
			pool.Sticks.Touch(u.sid, d.Node, d.Secondary, clock.Now())
			row.Requests[d.Node]++
			if !seen[ui] {
				seen[ui] = true
				row.Users[d.Node]++
			}
			if caches[d.Node].Touch(u.id) {
				hits++
			}
			if u.ip == NATBig && row.NATNode == "" && (name == "source-ip" || name == "source-ip-/24") {
				row.NATNode = d.Node
			}
		}
		row.Spread = sticky.Spread(perNode(ids, row.Requests))
		row.CacheHitPct = pct(hits, len(stream))
		return row
	}
	var rows []MethodLoad
	for _, name := range []string{"round-robin", "source-ip", "source-ip-/24", "cookie", "session-hash", "consistent-hash"} {
		rows = append(rows, run(name, cacheSize))
	}
	var sweep []CacheRow
	for _, size := range []int{200, 400, 800, 1600, 3200} {
		rr, ch := run("round-robin", size).CacheHitPct, run("consistent-hash", size).CacheHitPct
		sweep = append(sweep, CacheRow{CacheUsers: size, RoundRobinPct: rr, AffinityPct: ch,
			BackendReadsCut: sticky.Round(100*(ch-rr)/(100-rr), 1)})
	}
	return map[string]any{
		"setup": fmt.Sprintf("%d users (Zipf s=1.0), %d requests, 4 backends with an LRU of %d users each; %d users (%.0f%%) behind %s, %.0f%% behind %s",
			users, requests, cacheSize, natUsers, 100*float64(natUsers)/users, NATBig, 100*float64(natSmall)/users, NATSmall),
		"methods":     rows,
		"cache_sweep": sweep,
	}
}

// ---------------------------------------------------------------------------
// 2. The HMAC cookie: issue, keep, tamper, expire, rotate, fail over.

// CookieStep is one step of the cookie script.
type CookieStep struct {
	AtS     float64 `json:"at_s"`
	Action  string  `json:"action"`
	Sent    string  `json:"cookie_sent,omitempty"`
	Node    string  `json:"node"`
	Reason  string  `json:"reason"`
	Issued  string  `json:"cookie_issued,omitempty"`
	Comment string  `json:"comment,omitempty"`
}

// CookieHMAC walks one client through every cookie case.
func CookieHMAC() map[string]any {
	clock := sticky.NewManualClock(sticky.Epoch)
	pool := newPool(clock, nodes(4), time.Hour)
	k1 := sticky.CookieKey{ID: "k1", Secret: []byte("key one, from the secret store")}
	k2 := sticky.CookieKey{ID: "k2", Secret: []byte("key two, rotated in on day 30")}
	codec := &sticky.CookieCodec{Keys: []sticky.CookieKey{k1}, TTL: 8 * time.Hour}
	m := &sticky.CookieInsert{Codec: codec}
	var steps []CookieStep
	jar := ""
	send := func(action, cookie, comment string) sticky.Decision {
		d := m.Route(sticky.Request{ClientIP: "203.0.113.5", SessionID: "s-alice", Cookie: cookie}, pool, clock.Now())
		if d.Node != "" {
			pool.Sticks.Touch("s-alice", d.Node, d.Secondary, clock.Now())
		}
		steps = append(steps, CookieStep{AtS: sticky.Round(clock.Now().Sub(sticky.Epoch).Seconds(), 1), Action: action, Sent: cookie,
			Node: d.Node, Reason: d.Reason, Issued: d.SetCookie, Comment: comment})
		if d.SetCookie != "" {
			jar = d.SetCookie
		}
		return d
	}
	// Two other users arrive first, so alice is placed on b3.
	m.Route(sticky.Request{SessionID: "s-x"}, pool, clock.Now())
	m.Route(sticky.Request{SessionID: "s-y"}, pool, clock.Now())
	send("first request, no cookie", "", "placed round robin; the cookie names b3 and its replica holder b4")
	clock.Advance(5 * time.Second)
	send("next request with the cookie", jar, "valid MAC: same backend, nothing reissued")
	good := jar
	edited := replacePart(good, 2, "b1")
	send("client edits the backend to b1", edited, "MAC fails: the edit is ignored and the client is placed again")
	jar = good
	longer := replacePart(good, 4, "4102444800")
	send("client pushes the expiry to 2100", longer, "the expiry is inside the MAC, so this is tampering too")
	send("cookie with a missing field", "v1.k1.b3.1767268800.abc", "malformed: placed as new")
	jar = good
	clock.Advance(8 * time.Hour)
	send("the same cookie 8 hours later", good, "expired: placed as new, a new cookie is issued")
	fresh := jar
	clock.Advance(time.Minute)
	codec.Keys = []sticky.CookieKey{k2, k1}
	send("key rotation starts: k2 signs, k1 still verifies", fresh, "accepted under k1, nothing reissued yet")
	clock.Advance(5 * time.Hour)
	send("a request past half the TTL", fresh, "sliding expiry: reissued, now signed with k2")
	rotated := jar
	codec.Keys = []sticky.CookieKey{k2}
	send("k1 retired; a client still holding a k1 cookie", fresh, "unknown key: placed again (counted as tampered)")
	jar = rotated
	primary := pool.Nodes()[0]
	if pin, err := codec.Decode(rotated, clock.Now()); err == nil {
		primary = pin.Primary
	}
	pool.MarkDown(primary)
	d := send("the cookie's backend crashed", rotated, "failover to the replica holder named in the cookie; cookie rewritten")
	pool.MarkUp(primary)
	moved := jar
	if err := pool.Drain(d.Node, 2*time.Minute); err == nil {
		send("its new backend starts draining", moved, "an existing session keeps its draining backend")
		send("a brand new client during the drain", "", "new sessions skip the draining backend")
	}
	return map[string]any{
		"format": "v1.<key id>.<primary>.<secondary>.<expiry unix>.<mac: HMAC-SHA256, base64url, 22 chars>",
		"ttl_h":  8,
		"steps":  steps,
	}
}

func replacePart(cookie string, idx int, value string) string {
	parts := splitDots(cookie)
	if idx < len(parts) {
		parts[idx] = value
	}
	out := parts[0]
	for _, p := range parts[1:] {
		out += "." + p
	}
	return out
}

func splitDots(s string) []string {
	var out []string
	start := 0
	for i := 0; i < len(s); i++ {
		if s[i] == '.' {
			out = append(out, s[start:i])
			start = i + 1
		}
	}
	return append(out, s[start:])
}

// ---------------------------------------------------------------------------
// 3. Consistent hashing with bounded loads against a skewed user mix.

// BoundRow is one bound.
type BoundRow struct {
	Bound          float64        `json:"bound"` // 0: plain consistent hashing
	Cap            int            `json:"cap"`
	Requests       map[string]int `json:"requests_per_node"`
	MaxOverAvg     float64        `json:"max_over_avg"`
	CV             float64        `json:"cv"`
	HomePct        float64        `json:"on_home_node_pct"`
	UsersSplit     int            `json:"users_on_more_than_one_node"`
	HotUserNodes   map[string]int `json:"hot_user_requests_per_node"`
	HotUserHomePct float64        `json:"hot_user_on_home_pct"`
}

// BoundedLoads places one window of 10,000 requests from 2,000 users with a
// steep Zipf mix (s=1.1; the top user alone sends about 17%) on 5 nodes.
// Load is the number of requests a node got in the window so far.
func BoundedLoads() map[string]any {
	const users, requests = 2000, 10000
	ids := nodes(5)
	ring := sticky.NewRing(ids, 0)
	rng, z := sticky.NewRand(11), sticky.NewZipf(users, 1.1)
	stream := make([]int, requests)
	for i := range stream {
		stream[i] = z.Draw(rng)
	}
	hot := "s-u00000"
	run := func(c float64) BoundRow {
		load := map[string]int{}
		userNodes := map[int]map[string]bool{}
		row := BoundRow{Bound: c, HotUserNodes: map[string]int{}}
		home, hotHome, hotTotal := 0, 0, 0
		for _, ui := range stream {
			key := fmt.Sprintf("s-u%05d", ui)
			walk := ring.Walk(key)
			node := walk[0]
			if c > 1 {
				node, _ = sticky.BoundedPick(walk, func(string) bool { return true }, func(n string) int { return load[n] }, c)
			}
			load[node]++
			if node == walk[0] {
				home++
			}
			if userNodes[ui] == nil {
				userNodes[ui] = map[string]bool{}
			}
			userNodes[ui][node] = true
			if key == hot {
				hotTotal++
				row.HotUserNodes[node]++
				if node == walk[0] {
					hotHome++
				}
			}
		}
		for _, ns := range userNodes {
			if len(ns) > 1 {
				row.UsersSplit++
			}
		}
		st := sticky.Spread(perNode(ids, load))
		row.Requests, row.MaxOverAvg, row.CV = load, st.MaxOverAvg, st.CV
		row.HomePct = pct(home, requests)
		row.HotUserHomePct = pct(hotHome, hotTotal)
		if c > 1 {
			row.Cap = sticky.BoundedCap(c, requests-1, len(ids))
		}
		return row
	}
	rows := []BoundRow{run(0)}
	for _, c := range []float64{1.1, 1.25, 1.5, 2.0} {
		rows = append(rows, run(c))
	}
	shares := ring.Shares()
	ringShare := map[string]float64{}
	for _, id := range ids {
		ringShare[id] = sticky.Round(100*shares[id], 1)
	}
	return map[string]any{
		"setup":            fmt.Sprintf("%d requests from %d users (Zipf s=1.1), 5 nodes, ring of %d points per node", requests, users, sticky.DefaultVNodes),
		"hot_user":         hot,
		"hot_user_share":   pct(countOf(stream, 0), requests),
		"hot_user_home":    ring.Owner(hot),
		"ring_share_pct":   ringShare,
		"average_per_node": requests / len(ids),
		"rows":             rows,
	}
}

func countOf(s []int, v int) int {
	n := 0
	for _, x := range s {
		if x == v {
			n++
		}
	}
	return n
}

// ---------------------------------------------------------------------------
// 4. A crash: what each replication mode leaves the user with, and the
// switch back when the node returns.

// ReplicationRow is one mode.
type ReplicationRow struct {
	Mode             string   `json:"mode"`
	OnCrashedNode    int      `json:"users_on_crashed_node"`
	IntactAfter      int      `json:"intact_after_failover"`
	StaleAfter       int      `json:"stale_after_failover"` // lost the last writes
	LostAfter        int      `json:"lost_after_failover"`  // empty cart
	IntactSwitchBack int      `json:"intact_after_switch_back"`
	LostSwitchBack   int      `json:"lost_after_switch_back"`
	StaleSwitchBack  int      `json:"stale_after_switch_back"`
	ExampleUser      []string `json:"example_user"`
}

// FailoverAndReplication: 1,000 users on a 4-node ring each add 3 items
// to their cart over 10 s; b2 crashes at 10 s, with async replication 200 ms
// behind; every user then reads once (failover); b2 restarts empty at 20 s
// and every user reads again (the keys hash back to b2: the switch back).
func FailoverAndReplication() map[string]any {
	type mode struct {
		name    string
		repl    sticky.Replication
		migrate bool
	}
	modes := []mode{
		{"no replica, no migration", sticky.ReplicateNone, false},
		{"async replica (200 ms), migration", sticky.ReplicateAsync, true},
		{"sync replica, migration", sticky.ReplicateSync, true},
		{"sync replica, no migration", sticky.ReplicateSync, false},
	}
	const users = 1000
	var rows []ReplicationRow
	for _, md := range modes {
		clock := sticky.NewManualClock(sticky.Epoch)
		ids := nodes(4)
		pool := newPool(clock, ids, time.Hour)
		m := &sticky.ConsistentHash{}
		stores := map[string]*sticky.Store{}
		for _, id := range ids {
			stores[id] = sticky.NewStore()
		}
		alive := map[string]bool{"b1": true, "b2": true, "b3": true, "b4": true}
		pull := func(node, id string) (sticky.Session, bool, error) {
			if !alive[node] {
				return sticky.Session{}, false, fmt.Errorf("%s down", node)
			}
			s, ok := stores[node].Take(id)
			return s, ok, nil
		}
		type pending struct {
			at time.Time
			to string
			s  sticky.Session
		}
		var queue []pending
		flush := func(now time.Time) {
			var keep []pending
			for _, p := range queue {
				if !p.at.After(now) {
					if alive[p.to] {
						stores[p.to].ApplyReplica(p.s)
					}
				} else {
					keep = append(keep, p)
				}
			}
			queue = keep
		}
		truth := map[string]uint64{}
		access := func(sid string, write bool, item string) (sticky.Session, sticky.Source, string) {
			now := clock.Now()
			flush(now)
			d := m.Route(sticky.Request{SessionID: sid}, pool, now)
			prev := pool.Sticks.Touch(sid, d.Owner, d.Secondary, now)
			l := sticky.Lookup{ID: sid, Existing: prev.Node != "", Migrate: md.migrate}
			if prev.Node != "" && prev.Node != d.Owner {
				l.From = prev.Node
				if prev.Secondary != d.Owner {
					l.FromReplica = prev.Secondary
				}
			}
			s, src := sticky.Resolve(stores[d.Owner], l, pull)
			if write {
				s.Add(item, now)
				stores[d.Owner].Put(s)
			}
			if sticky.NeedsReplica(write, src) && d.Secondary != "" {
				switch md.repl {
				case sticky.ReplicateSync:
					stores[d.Secondary].ApplyReplica(s)
				case sticky.ReplicateAsync:
					queue = append(queue, pending{at: now.Add(200 * time.Millisecond), to: d.Secondary, s: s})
				}
			}
			return s, src, d.Owner
		}
		// Writes: user i adds item k at 3.3 ms * i + 3.3 s * k. The last
		// round ends at 9.9 s, so the newest writes are still in the async
		// replication queue when b2 crashes at 10 s.
		type w struct {
			at   time.Duration
			user int
			k    int
		}
		var writes []w
		for i := 0; i < users; i++ {
			for k := 0; k < 3; k++ {
				writes = append(writes, w{time.Duration(i)*3300*time.Microsecond + time.Duration(k)*3300*time.Millisecond, i, k})
			}
		}
		sort.Slice(writes, func(a, b int) bool {
			if writes[a].at != writes[b].at {
				return writes[a].at < writes[b].at
			}
			return writes[a].user < writes[b].user
		})
		home := map[string]string{}
		for _, x := range writes {
			clock.Set(sticky.Epoch.Add(x.at))
			sid := fmt.Sprintf("s-u%04d", x.user)
			s, _, owner := access(sid, true, fmt.Sprintf("item-%d", x.k+1))
			truth[sid] = s.Version
			home[sid] = owner
		}
		// Crash at 10 s: b2 loses its memory and its unsent replicas.
		clock.Set(sticky.Epoch.Add(10 * time.Second))
		flush(clock.Now())
		alive["b2"] = false
		stores["b2"] = sticky.NewStore()
		// Replicas b2 had queued to others die with it.
		var survivors []pending
		for _, p := range queue {
			if home[p.s.ID] != "b2" {
				survivors = append(survivors, p)
			}
		}
		queue = survivors
		pool.MarkDown("b2")
		row := ReplicationRow{Mode: md.name}
		example := ""
		sids := sortedKeys(truth)
		classify := func(s sticky.Session, src sticky.Source, sid string) string {
			switch {
			case src == sticky.SourceLost || (s.Version == 0 && truth[sid] > 0):
				return "lost"
			case s.Version < truth[sid]:
				return "stale"
			}
			return "intact"
		}
		var trace []string
		for _, sid := range sids {
			if home[sid] != "b2" {
				continue
			}
			row.OnCrashedNode++
			example = sid // the last one: its newest write was closest to the crash
		}
		clock.Set(sticky.Epoch.Add(11 * time.Second))
		for _, sid := range sids {
			if home[sid] != "b2" {
				continue
			}
			s, src, owner := access(sid, false, "")
			switch classify(s, src, sid) {
			case "lost":
				row.LostAfter++
			case "stale":
				row.StaleAfter++
			default:
				row.IntactAfter++
			}
			if sid == example {
				trace = append(trace, fmt.Sprintf("before the crash on b2: %d items %v", truth[sid], lastItems(truth[sid])))
				trace = append(trace, fmt.Sprintf("after failover to %s (%s): %d items %v", owner, src, s.Version, s.Items))
			}
		}
		// b2 restarts empty at 20 s; its keys hash back to it.
		clock.Set(sticky.Epoch.Add(20 * time.Second))
		alive["b2"] = true
		pool.MarkUp("b2")
		for _, sid := range sids {
			if home[sid] != "b2" {
				continue
			}
			before, _, _ := sessionAt(stores, sid)
			s, src, owner := access(sid, false, "")
			// Compare with what the user saw last (after failover).
			want := before
			switch {
			case src == sticky.SourceLost || (s.Version == 0 && want > 0):
				row.LostSwitchBack++
			case s.Version < want:
				row.StaleSwitchBack++
			default:
				row.IntactSwitchBack++
			}
			if sid == example {
				trace = append(trace, fmt.Sprintf("b2 back, switch back to %s (%s): %d items %v", owner, src, s.Version, s.Items))
			}
		}
		row.ExampleUser = trace
		rows = append(rows, row)
	}
	// Replication messages can arrive twice or out of order; the version
	// check makes applying them idempotent.
	st := sticky.NewStore()
	v3 := sticky.Session{ID: "s-bob", Items: []string{"a", "b", "c"}, Version: 3}
	v2 := sticky.Session{ID: "s-bob", Items: []string{"a", "b"}, Version: 2}
	dup := []map[string]any{
		{"apply": "v3", "applied": st.ApplyReplica(v3)},
		{"apply": "v2 (late, reordered)", "applied": st.ApplyReplica(v2)},
		{"apply": "v3 (duplicate)", "applied": st.ApplyReplica(v3)},
	}
	got, _ := st.Get("s-bob")
	return map[string]any{
		"setup":                 "1,000 users on a 4-node ring add 3 items each over 10 s; b2 crashes at 10 s; everyone reads at 11 s (failover) and again at 20 s after b2 restarts empty (switch back)",
		"rows":                  rows,
		"reordered_copies":      dup,
		"replica_version_after": got.Version,
	}
}

func lastItems(v uint64) []string {
	var out []string
	for i := uint64(1); i <= v; i++ {
		out = append(out, fmt.Sprintf("item-%d", i))
	}
	return out
}

// sessionAt returns the newest version of a session held anywhere (the
// version the user last saw) and where.
func sessionAt(stores map[string]*sticky.Store, sid string) (uint64, string, bool) {
	best, where, found := uint64(0), "", false
	for _, id := range sortedKeys(stores) {
		if s, ok := stores[id].Get(sid); ok && !s.Replica && (s.Version >= best) {
			best, where, found = s.Version, id, true
		}
	}
	return best, where, found
}

func sortedKeys[V any](m map[string]V) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}

// ---------------------------------------------------------------------------
// 5. Draining a node for a deploy, with long-lived connections.

// DrainPoint is one sample of the drain timeline.
type DrainPoint struct {
	AtS            float64 `json:"at_s"`
	ActiveSessions int     `json:"active_sessions_on_b3"`
	NewOnB3        int     `json:"new_sessions_placed_on_b3"`
	RequestsOnB3   int     `json:"requests_on_b3"`
	Connections    int     `json:"connections_on_b3"`
}

// DrainRun is one max drain time.
type DrainRun struct {
	MaxDrainS   float64           `json:"max_drain_s"`
	Ended       sticky.DrainEvent `json:"ended"`
	Migrated    int               `json:"sessions_migrated_after"`
	Lost        int               `json:"sessions_lost"`
	Reconnected map[string]int    `json:"connections_reconnected_to"`
	Timeline    []DrainPoint      `json:"timeline"`
}

// DrainAndConnections drains b3 of a 4-node cookie pool at 30 s while 800
// users browse (a request every 5 s for an exponential session length,
// mean 120 s) and 80 of them hold a long-lived connection. A session counts
// as active until it has been idle for 30 s.
func DrainAndConnections() map[string]any {
	var runs []DrainRun
	for _, maxDrain := range []time.Duration{90 * time.Second, 10 * time.Minute} {
		runs = append(runs, drainRun(maxDrain))
	}
	return map[string]any{
		"setup": "4 backends, cookie affinity; 800 users arrive over the first 60 s, send a request every 5 s for an exponential session length (mean 120 s); 80 hold a long-lived connection; b3 drains at 30 s; idle timeout 30 s",
		"runs":  runs,
	}
}

func drainRun(maxDrain time.Duration) DrainRun {
	clock := sticky.NewManualClock(sticky.Epoch)
	ids := nodes(4)
	pool := newPool(clock, ids, 30*time.Second)
	conns := sticky.NewConnTable()
	m := &sticky.CookieInsert{Codec: sticky.NewCookieCodec("k1", []byte("drain secret"))}
	stores := map[string]*sticky.Store{}
	for _, id := range ids {
		stores[id] = sticky.NewStore()
	}
	alive := map[string]bool{"b1": true, "b2": true, "b3": true, "b4": true}
	rng := sticky.NewRand(5)
	type u struct {
		sid, cookie string
		start, end  float64
		next        float64
		conn        bool
		connOn      string
		reconnect   bool
		version     uint64
	}
	var us []*u
	for i := 0; i < 800; i++ {
		start := 60 * float64(i) / 800
		sid := fmt.Sprintf("s-d%03d", i)
		x := &u{sid: sid, start: start, end: start + 120*rng.ExpFloat64(), next: start, conn: sticky.Hash64("conn/"+sid)%10 == 0}
		if x.conn {
			x.end = start + 900 // a chat or editor tab left open
		}
		us = append(us, x)
	}
	run := DrainRun{MaxDrainS: maxDrain.Seconds(), Reconnected: map[string]int{}}
	drainAt := 30.0
	drained := false
	connID := 0
	point := DrainPoint{}
	pull := func(node, id string) (sticky.Session, bool, error) {
		if !alive[node] {
			return sticky.Session{}, false, fmt.Errorf("%s down", node)
		}
		s, ok := stores[node].Take(id)
		return s, ok, nil
	}
	for step := 0; step <= 7200; step++ { // 0.1 s steps, 720 s
		t := float64(step) / 10
		clock.Set(sticky.Epoch.Add(time.Duration(step) * 100 * time.Millisecond))
		if !drained && math.Abs(t-drainAt) < 1e-9 {
			_ = pool.Drain("b3", maxDrain)
		}
		for _, x := range us {
			if t+1e-9 < x.next || t > x.end {
				continue
			}
			x.next += 5
			d := m.Route(sticky.Request{SessionID: x.sid, Cookie: x.cookie}, pool, clock.Now())
			if d.SetCookie != "" {
				x.cookie = d.SetCookie
			}
			prev := pool.Sticks.Touch(x.sid, d.Owner, d.Secondary, clock.Now())
			l := sticky.Lookup{ID: x.sid, Existing: prev.Node != "", Migrate: true}
			if prev.Node != "" && prev.Node != d.Owner {
				l.From, l.FromReplica = prev.Node, prev.Secondary
			}
			s, src := sticky.Resolve(stores[d.Owner], l, pull)
			if src == sticky.SourcePulled && l.From == "b3" {
				run.Migrated++
			}
			if src == sticky.SourceLost || s.Version < x.version {
				run.Lost++
			}
			s.Add("page", clock.Now())
			stores[d.Owner].Put(s)
			x.version = s.Version
			if d.Node == "b3" {
				point.RequestsOnB3++
				if prev.Node == "" {
					point.NewOnB3++
				}
			}
			if x.conn && x.connOn == "" {
				connID++
				x.connOn = d.Node
				conns.Add(sticky.Conn{ID: fmt.Sprintf("c%03d", connID), User: x.sid, Node: d.Node, Since: clock.Now()})
				if x.reconnect {
					x.reconnect = false
					run.Reconnected[d.Node]++
				}
			}
		}
		for _, ev := range pool.Tick() {
			if ev.Node == "b3" {
				drained = true
				run.Ended = ev
				// The backend closes its long-lived connections; clients
				// reconnect on their next tick and are placed again.
				for _, c := range conns.OnNode("b3") {
					conns.Remove(c.ID)
					for _, x := range us {
						if x.sid == c.User {
							x.connOn, x.reconnect = "", true
							x.next = t + 0.1
						}
					}
				}
			}
		}
		if step%100 == 0 {
			point.AtS = t
			point.ActiveSessions = pool.Sticks.Active(clock.Now())["b3"]
			point.Connections = conns.PerNode()["b3"]
			if t <= 240 || step%600 == 0 {
				run.Timeline = append(run.Timeline, point)
			}
			point = DrainPoint{}
		}
		if drained && t > drainAt+maxDrain.Seconds()+60 {
			break
		}
	}
	return run
}

// ---------------------------------------------------------------------------
// 6. Adding a node: who moves, and the hot user it does not help.

// RebalanceRow is one method.
type RebalanceRow struct {
	Method           string  `json:"method"`
	MovedPct         float64 `json:"existing_users_moved_pct"`
	TheoryPct        float64 `json:"theory_pct"`
	NewNodeExisting  float64 `json:"new_node_share_of_existing_pct"`
	NewNodeNewUsers  float64 `json:"new_node_share_of_new_users_pct"`
	LostNoMigration  int     `json:"lost_without_migration"`
	TransfersMigrate int     `json:"transfers_with_migration"`
	NATBefore        string  `json:"nat_big_before,omitempty"`
	NATAfter         string  `json:"nat_big_after,omitempty"`
}

// Rebalancing routes 10,000 users (each with a cart) on 4 nodes, adds b5,
// and routes them again, then places 2,000 new users.
func Rebalancing() map[string]any {
	pop := population(12000)
	existing, fresh := pop[:10000], pop[10000:]
	var rows []RebalanceRow
	for _, name := range []string{"source-ip", "session-hash", "consistent-hash", "cookie"} {
		clock := sticky.NewManualClock(sticky.Epoch)
		pool := newPool(clock, nodes(4), time.Hour)
		m := methodByName(name)
		jar := map[string]string{}
		before := map[string]string{}
		route := func(u *user) string {
			d := m.Route(sticky.Request{ClientIP: u.ip, SessionID: u.sid, Cookie: jar[u.id]}, pool, clock.Now())
			if d.SetCookie != "" {
				jar[u.id] = d.SetCookie
			}
			return d.Node
		}
		for _, u := range existing {
			before[u.id] = route(u)
		}
		pool.Add("b5", "sim://b5")
		row := RebalanceRow{Method: name}
		moved, onNew := 0, 0
		for _, u := range existing {
			n := route(u)
			if n != before[u.id] {
				moved++
			}
			if n == "b5" {
				onNew++
			}
			if u.ip == NATBig && row.NATBefore == "" && name == "source-ip" {
				row.NATBefore, row.NATAfter = before[u.id], n
			}
		}
		newOn := 0
		for _, u := range fresh {
			if route(u) == "b5" {
				newOn++
			}
		}
		row.MovedPct = pct(moved, len(existing))
		row.NewNodeExisting = pct(onNew, len(existing))
		row.NewNodeNewUsers = pct(newOn, len(fresh))
		row.LostNoMigration = moved // every existing user has a cart
		row.TransfersMigrate = moved
		switch name {
		case "session-hash":
			row.TheoryPct = 80 // 1 - 1/(N+1): a key stays only if h mod 4 == h mod 5
		case "consistent-hash":
			row.TheoryPct = 20 // 1/(N+1)
		case "cookie":
			row.TheoryPct = 0
		case "source-ip":
			row.TheoryPct = 80
		}
		rows = append(rows, row)
	}
	// Removing a node instead (b2 fails for good): only its keys move on a
	// ring, but mod N reshuffles everyone.
	ring4, ring3 := sticky.NewRing(nodes(4), 0), sticky.NewRing([]string{"b1", "b3", "b4"}, 0)
	movedRing, movedMod, onB2 := 0, 0, 0
	for _, u := range existing {
		a := ring4.Owner(u.sid)
		if a == "b2" {
			onB2++
		}
		if a != ring3.Owner(u.sid) {
			movedRing++
		}
		h := sticky.Hash64(u.sid)
		if nodes(4)[h%4] != []string{"b1", "b3", "b4"}[h%3] {
			movedMod++
		}
	}
	return map[string]any{
		"setup": "10,000 existing users with a cart on b1-b4, then b5 joins; 2,000 new users arrive after it",
		"rows":  rows,
		"remove_b2": map[string]any{
			"ring_moved_pct":       pct(movedRing, len(existing)),
			"ring_users_on_b2_pct": pct(onB2, len(existing)),
			"mod_n_moved_pct":      pct(movedMod, len(existing)),
		},
	}
}
