// Command loadtest runs both halves of make load-test:
//
//  1. a deterministic simulation on a virtual clock (internal/sim) that
//     drives the real affinity methods, Pool, StickTable, CookieCodec,
//     session Store with Resolve and replication, and LRU caches with a
//     modelled workload: 20,000 users (Zipf mix, 30% behind one NAT
//     address), 2,000 req/s for 90 s on 4 backends, b2 crashing at 30 s and
//     b5 joining at 60 s. First every method, then what replication and
//     migration do to session state. The numbers are the same on every run
//     and are in tests/regression/golden/*_simulation.json, checked by a test.
//
//  2. a short real HTTP run: 4 backends and the sticky proxy on random
//     loopback ports, -clients concurrent clients playing -users users with
//     their own cookies, -requests requests. It prints req/s and latency
//     percentiles per backend (machine dependent) and fails only if a request
//     did not get a 200, a user's state changed backend or a user did not read their own
//     writes, or the metrics do not add up.
//
//     go run ./cmd/loadtest                       # or: make load-test
//     go run ./cmd/loadtest -method consistent-hash -requests 20000
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"os"

	"tutorials/system-design/scalability/sticky-sessions/internal/sim"
)

func main() {
	method := flag.String("method", "cookie", "affinity method of the real HTTP run (cookie, source-ip, session-hash, consistent-hash)")
	clients := flag.Int("clients", 16, "concurrent clients in the real HTTP run")
	users := flag.Int("users", 400, "users (sessions) in the real HTTP run")
	requests := flag.Int("requests", 4000, "requests in the real HTTP run")
	skipSim := flag.Bool("http-only", false, "skip the simulation")
	flag.Parse()

	if !*skipSim {
		w := sim.DefaultWorkload()
		fmt.Println("== 1. deterministic simulation (virtual clock, same numbers every run)")
		fmt.Printf("workload: %d users (Zipf s=%.1f), %.0f req/s Poisson for %.0f s, %.0f%% writes; %.0f%% of users behind one NAT address, %.0f%% behind another\n",
			w.Users, w.ZipfS, w.RatePerS, w.DurationS, 100*w.WriteRatio, 100*w.NATShares[0], 100*w.NATShares[1])
		fmt.Printf("cluster: %d backends x %d slots, LRU of %d users each (hit %.1f ms, miss %.1f ms); %s crashes at %.0f s, %s joins at %.0f s\n",
			w.Nodes, w.Slots, w.CacheSize, w.HitMs, w.MissMs, w.KillNode, w.KillAtS, w.AddNode, w.AddAtS)
		methods := sim.RunAll(sim.MethodComparison())
		fmt.Print(sim.MethodTable(methods))
		fmt.Println()
		fmt.Println("p50/p95/p99 per backend over the whole run (the NAT address makes one source IP hash backend hot):")
		fmt.Print(sim.PerNodeTable([]sim.Result{methods[1], methods[2], methods[5]}))
		fmt.Println()
		fmt.Println("session state across the crash and the new node (stale = a user saw an older cart than was acknowledged):")
		fmt.Print(sim.StateTable(sim.RunAll(sim.StateComparison())))
		fmt.Println()
	}

	fmt.Printf("== 2. real HTTP run: method %s, %d clients, %d users, %d requests (30%% writes) on 127.0.0.1 (numbers depend on this machine)\n",
		*method, *clients, *users, *requests)
	res, err := sim.RunHTTP(*method, *clients, *users, *requests)
	if err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Printf("%d requests in %.2fs: %.0f req/s, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, non-200 %d, transport errors %d\n",
		res.Requests, res.Elapsed.Seconds(), res.RPS, res.P50Ms, res.P95Ms, res.P99Ms, res.Non200, res.Errors)
	for _, n := range res.PerNode {
		fmt.Printf("  %s: %5d requests, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms\n", n.Node, n.Requests, n.P50Ms, n.P95Ms, n.P99Ms)
	}
	fmt.Printf("load spread: CV %.3f, max/avg %.3f; sessions created %.0f, lost %.0f\n", res.Spread.CV, res.Spread.MaxOverAvg, res.NewSessions, res.LostSessions)
	if err := res.Check(); err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Println("OK: every request got a 200, every user kept one state owner and read its own writes, and the metrics add up")
}
