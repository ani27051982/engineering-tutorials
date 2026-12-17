// Package scenarios holds the deterministic experiments behind the
// regression golden files. The generator (cmd/golden) writes their output to
// tests/regression/golden, and the regression tests run them again and
// compare. Keeping the scripts in one place guarantees that the generator
// and the tests can never drift apart.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"fmt"
	"net/http/httptest"
	"strings"

	chash "tutorials/system-design/consistent-hashing"
)

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// All runs every scenario, the basic ones below and the advanced ones in
// advanced.go.
func All() Golden {
	g := Golden{
		"vnode_spread":  VNodeSpread(),
		"key_movement":  KeyMovement(),
		"replication":   Replication(),
		"bounded_load":  BoundedLoad(),
		"alternatives":  Alternatives(),
		"router_script": RouterScript(),
	}
	for k, v := range Advanced() {
		g[k] = v
	}
	return g
}

// Keys returns n keys "key-0" ... "key-(n-1)", the workload of every
// experiment.
func Keys(n int) []string {
	out := make([]string, n)
	for i := range out {
		out[i] = fmt.Sprintf("key-%d", i)
	}
	return out
}

// FourNodes are the nodes of most experiments; E joins later.
var FourNodes = []string{"a", "b", "c", "d"}

// VNodeCounts are the virtual-node counts compared in VNodeSpread.
var VNodeCounts = []int{1, 10, 50, 100, 200, 500}

// VNodeSpread places 10,000 keys on 4 nodes with a growing number of
// virtual nodes and records how uneven the result is.
func VNodeSpread() map[string]any {
	keys := Keys(10000)
	rows := make([]map[string]any, 0, len(VNodeCounts))
	for _, v := range VNodeCounts {
		ring := chash.NewRing(v, FourNodes...)
		s, _ := chash.MeasureSpread(ring, FourNodes, keys)
		rows = append(rows, map[string]any{
			"vnodes":                 v,
			"counts":                 s.Counts,
			"max_over_mean_permille": s.MaxOverMeanPermille,
			"min_over_mean_permille": s.MinOverMeanPermille,
			"ring_share_ppm":         ring.SharesPPM(),
		})
	}
	return map[string]any{"nodes": FourNodes, "keys": len(keys), "rows": rows}
}

// KeyMovement adds a fifth node and removes one, comparing how many of
// 10,000 keys move under each scheme.
func KeyMovement() map[string]any {
	keys := Keys(10000)
	five := append(append([]string(nil), FourNodes...), "e")
	measure := func(before, after chash.Locator, survivors []string) chash.Movement {
		m, _ := chash.MeasureMovement(before, after, survivors, keys)
		return m
	}
	withoutB := []string{"a", "c", "d"}
	return map[string]any{
		"keys": len(keys),
		"add_e_to_abcd": map[string]chash.Movement{
			"hash_mod_n": measure(chash.NewModN(FourNodes...), chash.NewModN(five...), FourNodes),
			"ring_160":   measure(chash.NewRing(160, FourNodes...), chash.NewRing(160, five...), FourNodes),
			"rendezvous": measure(chash.NewRendezvous(FourNodes...), chash.NewRendezvous(five...), FourNodes),
			"jump":       measure(chash.NewJump(FourNodes...), chash.NewJump(five...), FourNodes),
		},
		"remove_b_from_abcd": map[string]chash.Movement{
			"hash_mod_n": measure(chash.NewModN(FourNodes...), chash.NewModN(withoutB...), withoutB),
			"ring_160":   measure(chash.NewRing(160, FourNodes...), chash.NewRing(160, withoutB...), withoutB),
			"rendezvous": measure(chash.NewRendezvous(FourNodes...), chash.NewRendezvous(withoutB...), withoutB),
			// Jump hash cannot drop bucket 1; the operator must renumber
			// the remaining nodes into buckets 0..2, which is what this is.
			"jump_renumbered": measure(chash.NewJump(FourNodes...), chash.NewJump(withoutB...), withoutB),
		},
	}
}

// Replication records the preference lists (replication factor 3) of the
// first ten keys on a five-node ring, and checks they are distinct nodes.
func Replication() map[string]any {
	ring := chash.NewRing(160, "a", "b", "c", "d", "e")
	lists := map[string][]string{}
	keys := Keys(10)
	for _, k := range keys {
		lists[k], _ = ring.Replicas(k, 3)
	}
	// How often would a naive "next three virtual nodes" walk put two
	// copies on the same machine? Count it over 10,000 keys with 160
	// virtual nodes: the reason Replicas skips repeats.
	naiveDup, distinctDup := 0, 0
	for _, k := range Keys(10000) {
		if hasRepeat(ring.NextPoints(k, 3)) {
			naiveDup++
		}
		if reps, _ := ring.Replicas(k, 3); hasRepeat(reps) {
			distinctDup++
		}
	}
	// After e fails, each key's list shifts: the old replicas stay and
	// one new node joins the end. Record the same ten keys.
	ring.Remove("e")
	afterFail := map[string][]string{}
	for _, k := range keys {
		afterFail[k], _ = ring.Replicas(k, 3)
	}
	return map[string]any{
		"replication_factor":           3,
		"vnodes":                       160,
		"preference_lists":             lists,
		"after_e_fails":                afterFail,
		"keys_checked":                 10000,
		"naive_walk_duplicate_keys":    naiveDup,
		"distinct_walk_duplicate_keys": distinctDup,
	}
}

// hasRepeat reports whether a list names the same node twice.
func hasRepeat(nodes []string) bool {
	seen := map[string]bool{}
	for _, n := range nodes {
		if seen[n] {
			return true
		}
		seen[n] = true
	}
	return false
}

// BoundedLoad sends 1,000 concurrent requests to 4 nodes: first 1,000
// distinct keys, then a hot-key workload where 400 of the requests are for
// one key. It compares plain consistent hashing with bounded load (factor
// 1.25) on a ring with few virtual nodes, where arcs are uneven.
func BoundedLoad() map[string]any {
	const vnodes = 10
	distinct := Keys(1000)
	hot := make([]string, 0, 1000)
	for i := 0; i < 1000; i++ {
		if i%5 < 2 { // 400 of 1,000 requests hit the same key
			hot = append(hot, "celebrity")
		} else {
			hot = append(hot, fmt.Sprintf("key-%d", i))
		}
	}
	run := func(keys []string) map[string]any {
		ring := chash.NewRing(vnodes, FourNodes...)
		plain := map[string]int{}
		for _, n := range FourNodes {
			plain[n] = 0
		}
		for _, k := range keys {
			n, _ := ring.Get(k)
			plain[n]++
		}
		b, _ := chash.NewBoundedLoad(chash.NewRing(vnodes, FourNodes...), 1.25)
		displaced := 0
		for _, k := range keys {
			_, moved, _ := b.Acquire(k)
			if moved {
				displaced++
			}
		}
		return map[string]any{
			"plain_loads":    plain,
			"plain_max":      maxOf(plain),
			"bounded_loads":  b.Loads(),
			"bounded_max":    maxOf(b.Loads()),
			"final_capacity": b.Capacity(),
			"displaced":      displaced,
			"requests":       len(keys),
		}
	}
	return map[string]any{
		"nodes":           FourNodes,
		"vnodes":          vnodes,
		"factor_permille": 1250,
		"distinct_keys":   run(distinct),
		"hot_key":         run(hot),
	}
}

func maxOf(m map[string]int) int {
	best := 0
	for _, v := range m {
		best = max(best, v)
	}
	return best
}

// Alternatives records, for eight keys, the owner under each scheme over
// the same four nodes, the rendezvous scores that decide one key, the jump
// buckets as the bucket count grows, and the spread of 10,000 keys.
func Alternatives() map[string]any {
	keys := Keys(8)
	ring := chash.NewRing(160, FourNodes...)
	hrw := chash.NewRendezvous(FourNodes...)
	jump := chash.NewJump(FourNodes...)
	mod := chash.NewModN(FourNodes...)
	owners := map[string]map[string]string{}
	for _, k := range keys {
		r, _ := ring.Get(k)
		h, _ := hrw.Get(k)
		j, _ := jump.Get(k)
		m, _ := mod.Get(k)
		owners[k] = map[string]string{"ring_160": r, "rendezvous": h, "jump": j, "hash_mod_n": m}
	}
	scores := map[string]string{}
	for _, n := range FourNodes {
		// As hex strings: JSON numbers above 2^53 lose precision.
		scores[n] = fmt.Sprintf("%016x", chash.Score(n, "key-0"))
	}
	jumpGrowth := map[string][]int{}
	for _, k := range keys {
		var bs []int
		for n := 1; n <= 8; n++ {
			bs = append(bs, chash.JumpHash(chash.Hash64(k), n))
		}
		jumpGrowth[k] = bs
	}
	spread := map[string]int{}
	big := Keys(10000)
	for name, loc := range map[string]chash.Locator{"ring_160": ring, "rendezvous": hrw, "jump": jump, "hash_mod_n": mod} {
		s, _ := chash.MeasureSpread(loc, FourNodes, big)
		spread[name] = s.MaxOverMeanPermille
	}
	return map[string]any{
		"nodes":                        FourNodes,
		"owners":                       owners,
		"rendezvous_scores_key_0":      scores,
		"jump_buckets_for_1_to_8":      jumpGrowth,
		"max_over_mean_permille_10000": spread,
	}
}

// RouterScript drives the HTTP router in memory (httptest.NewRecorder, no
// sockets) through a fixed script and records status codes and bodies.
func RouterScript() []map[string]any {
	rt := chash.NewRouter(chash.NewRing(160, "a", "b", "c"), 2)
	script := []struct{ method, path, body string }{
		{"GET", "/route/user-42", ""},
		{"GET", "/route/user-42?replicas=3", ""},
		{"GET", "/route/user-42?replicas=4", ""},
		{"GET", "/route/user-42?replicas=zero", ""},
		{"POST", "/nodes", `{"name":"d"}`},
		{"POST", "/nodes", `{"name":"d"}`},
		{"POST", "/nodes", `{}`},
		{"GET", "/route/user-42?replicas=4", ""},
		{"DELETE", "/nodes/b", ""},
		{"DELETE", "/nodes/b", ""},
		{"GET", "/route/user-42", ""},
		{"GET", "/nodes", ""},
	}
	out := make([]map[string]any, 0, len(script))
	for _, s := range script {
		req := httptest.NewRequest(s.method, s.path, strings.NewReader(s.body))
		rec := httptest.NewRecorder()
		rt.ServeHTTP(rec, req)
		out = append(out, map[string]any{
			"request":  s.method + " " + s.path,
			"body":     s.body,
			"status":   rec.Code,
			"response": strings.TrimSpace(rec.Body.String()),
		})
	}
	return out
}
