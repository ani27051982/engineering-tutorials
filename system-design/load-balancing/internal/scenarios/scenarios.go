// Package scenarios holds the deterministic scripts behind the regression
// golden files. The generator (cmd/golden) writes their output to
// tests/regression/golden, and the regression tests run them again and
// compare. Keeping the scripts in one place guarantees that the generator
// and the tests can never drift apart.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"fmt"
	"hash/fnv"
	"math/rand/v2"
	"time"

	lb "tutorials/system-design/load-balancing"
)

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// All runs every scenario.
func All() Golden {
	return Golden{
		"round_robin":          RoundRobin(),
		"smooth_weighted":      SmoothWeighted(),
		"least_connections":    LeastConnections(),
		"consistent_hash":      ConsistentHash(),
		"power_of_two_choices": PowerOfTwoChoices(),
		"passive_health":       PassiveHealth(),
		// Advanced scenarios (advanced.go).
		"outlier_detection":      OutlierDetection(),
		"active_health":          ActiveHealth(),
		"slow_start":             SlowStart(),
		"zone_aware":             ZoneAware(),
		"retry_budget":           RetryBudget(),
		"bounded_load_hash":      BoundedLoadHash(),
		"load_test_simulation":   LoadTestSimulation(),
		"retry_storm_simulation": RetryStormSimulation(),
	}
}

func names(n int) []*lb.Backend {
	out := make([]*lb.Backend, n)
	for i := range out {
		out[i] = lb.NewBackend(string(rune('a'+i)), 1)
	}
	return out
}

func run(s lb.Strategy, n int, key string, alive func(*lb.Backend) bool) []string {
	out := make([]string, 0, n)
	for i := 0; i < n; i++ {
		b, err := s.Pick(key, alive)
		if err != nil {
			out = append(out, "error")
			continue
		}
		out = append(out, b.Name)
	}
	return out
}

// RoundRobin: 7 picks over a,b,c, then 4 picks with b dead, then all dead.
func RoundRobin() map[string][]string {
	s := lb.NewRoundRobin(names(3)...)
	return map[string][]string{
		"all_alive": run(s, 7, "", nil),
		"b_dead":    run(s, 4, "", func(b *lb.Backend) bool { return b.Name != "b" }),
		"all_dead":  run(s, 1, "", func(*lb.Backend) bool { return false }),
	}
}

// SmoothWeighted: nginx's 5,1,1 example and a 3,2,1 pool.
func SmoothWeighted() map[string][]string {
	five := lb.NewSmoothWeightedRoundRobin(lb.NewBackend("a", 5), lb.NewBackend("b", 1), lb.NewBackend("c", 1))
	three := lb.NewSmoothWeightedRoundRobin(lb.NewBackend("a", 3), lb.NewBackend("b", 2), lb.NewBackend("c", 1))
	return map[string][]string{
		"weights_5_1_1": run(five, 14, "", nil),
		"weights_3_2_1": run(three, 12, "", nil),
	}
}

// LeastConnections runs a script: "pick" chooses a backend and keeps the
// request open (Acquire); "release:x" finishes one request on x.
func LeastConnections() map[string]any {
	bs := names(3)
	byName := map[string]*lb.Backend{}
	for _, b := range bs {
		byName[b.Name] = b
	}
	s := lb.NewLeastConnections(bs...)
	script := []string{"pick", "pick", "pick", "pick", "release:b", "pick", "release:a", "release:a", "pick", "pick"}
	results := make([]string, 0, len(script))
	for _, step := range script {
		if step == "pick" {
			b, _ := s.Pick("", nil)
			b.Acquire()
			results = append(results, b.Name)
			continue
		}
		byName[step[len("release:"):]].Release()
		results = append(results, "")
	}
	active := map[string]int64{}
	for _, b := range bs {
		active[b.Name] = b.Active()
	}
	return map[string]any{"script": script, "results": results, "final_active": active}
}

// ConsistentHash records owners of 20 keys before and after adding a fifth
// backend, and compares key movement with hash mod N over 10,000 keys.
func ConsistentHash() map[string]any {
	bs := names(5)
	ring := lb.NewConsistentHash(160, bs[:4]...)
	const sample, total = 20, 10000
	owners := func() []string {
		out := make([]string, total)
		for i := range out {
			b, _ := ring.Pick(fmt.Sprintf("user-%d", i), nil)
			out[i] = b.Name
		}
		return out
	}
	before := owners()
	ring.Add(bs[4])
	after := owners()
	ringMoved, modMoved := 0, 0
	for i := 0; i < total; i++ {
		if before[i] != after[i] {
			ringMoved++
		}
		// hash mod N baseline, over a real hash of the same keys.
		h := fnv.New32a()
		_, _ = fmt.Fprintf(h, "user-%d", i)
		if sum := h.Sum32(); sum%4 != sum%5 {
			modMoved++
		}
	}
	return map[string]any{
		"replicas":              160,
		"owners_before":         before[:sample],
		"owners_after_adding_e": after[:sample],
		"keys":                  total,
		"moved_consistent_hash": ringMoved,
		"moved_hash_mod_n":      modMoved,
	}
}

// PowerOfTwoChoices: fixed seed, fixed active counts, 20 picks.
func PowerOfTwoChoices() map[string]any {
	bs := names(5)
	load := []int{3, 0, 5, 1, 2}
	for i, b := range bs {
		for j := 0; j < load[i]; j++ {
			b.Acquire()
		}
	}
	s := lb.NewPowerOfTwoChoices(rand.New(rand.NewPCG(42, 1024)), bs...)
	return map[string]any{"seed": []int{42, 1024}, "active": load, "picks": run(s, 20, "", nil)}
}

// PassiveHealth drives the health tracker through a timeline (seconds
// since start) of failures, successes and alive checks.
func PassiveHealth() map[string]any {
	start := time.Unix(1_700_000_000, 0)
	now := start
	h := lb.NewPassiveHealth(3, 10*time.Second, func() time.Time { return now })
	b := lb.NewBackend("a", 1)
	type step struct {
		At  int    `json:"at_s"`
		Op  string `json:"op"`
		Out bool   `json:"result"`
	}
	script := []struct {
		at int
		op string
	}{
		{0, "fail"}, {1, "fail"}, {2, "alive"}, {3, "fail"}, {4, "alive"}, {12, "alive"},
		{13, "alive"}, {14, "fail"}, {15, "alive"}, {25, "alive"}, {26, "success"}, {27, "fail"}, {28, "alive"},
	}
	out := make([]step, 0, len(script))
	for _, s := range script {
		now = start.Add(time.Duration(s.at) * time.Second)
		var r bool
		switch s.op {
		case "fail":
			r = h.Failure(b) // true means "this call ejected the backend"
		case "success":
			h.Success(b)
			r = true
		case "alive":
			r = h.Alive(b)
		}
		out = append(out, step{s.at, s.op, r})
	}
	return map[string]any{"max_fails": 3, "cooldown_s": 10, "steps": out}
}
