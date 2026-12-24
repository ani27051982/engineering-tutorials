// Command loadtest runs both halves of make load-test:
//
//  1. the deterministic simulations on a virtual clock (internal/sim), which
//     drive the real Region, Main and Link code: every protection at four
//     replication lags, the loss of the marker node during a replication
//     stall, and a region that is cut off from the main one. The same
//     numbers are in tests/regression/golden/*_simulation.json.
//
//  2. a short real HTTP run per mode with users who change region all the
//     time. It prints speed (which depends on the machine) and fails only if
//     an answer was wrong.
//
//     go run ./cmd/loadtest                  # or: make load-test
//     go run ./cmd/loadtest -requests 20000  # a longer real run
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"os"
	"sort"

	cr "tutorials/system-design/caching-layers/cross-region-cache"
	"tutorials/system-design/caching-layers/cross-region-cache/internal/sim"
)

// exit is os.Exit, replaced by a test that checks the failure path.
var exit = os.Exit

func main() {
	clients := flag.Int("clients", 16, "concurrent clients in the real HTTP run")
	requests := flag.Int("requests", 4000, "requests per mode in the real HTTP run")
	flag.Parse()
	simulations()
	fmt.Printf("== 2. real HTTP run: %d clients, %d requests per mode on 127.0.0.1 (numbers depend on this machine)\n", *clients, *requests)
	fmt.Println("three regions in one process, 2 and 4 ms from the main one, lag 20 ms; one request in five writes, then reads it back elsewhere")
	if err := realRun(cr.Modes, *clients, *requests); err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		exit(1)
		return
	}
	fmt.Println("OK: every request was answered, the metrics add up, no user of token, both or main saw a value older than their own write, and every region ended equal")
}

func simulations() {
	w := sim.Describe(sim.LagSweep()[0])
	fmt.Println("== 1. deterministic simulation (virtual clock, same numbers every run)")
	fmt.Printf("%v: %v reads/s each, %v writes/s in all, %v keys (%v), cache TTL %v s, %v s; cache %v ms, database %v ms, round trips %v ms\n",
		w["remote_regions"], w["reads_per_s_per_region"], w["writes_per_s"], w["keys"], w["key_popularity"], w["ttl_s"], w["duration_s"],
		w["cache_ms"], w["db_ms"], w["rtt_ms"])
	fmt.Println("far reads = answered by the main region; needless = the local copy had the same version")
	fmt.Print(sim.LagTable(sim.RunAll(sim.LagSweep())))
	fmt.Printf("\nreplication to eu-west stalls from %v to %v; its marker node dies at %v (lag 200ms, TTL %v)\n", sim.SpikeFrom, sim.SpikeTo, sim.MarkersLost, sim.LossTTL)
	fmt.Print(sim.FaultTable(sim.RunAll(sim.MarkerLoss())))
	fmt.Printf("\neu-west is cut off from the main region from %v to %v (mode both)\n", sim.CutFrom, sim.CutTo)
	fmt.Print(sim.FaultTable(sim.RunAll(sim.RegionCut())))
	fmt.Println()
}

func realRun(modes []string, clients, requests int) error {
	for _, mode := range modes {
		r, err := sim.RunHTTP(mode, clients, requests)
		if err == nil {
			err = r.Check()
		}
		if err != nil {
			return err
		}
		fmt.Printf("%-7s %5d requests in %.2fs: %6.0f req/s, p50 %.2f ms, p99 %.2f ms; stale %d, older than own write %d; answers:",
			mode, r.Requests, r.Elapsed.Seconds(), r.RPS, r.P50Ms, r.P99Ms, r.Stale, r.OwnStale)
		sources := make([]string, 0, len(r.BySource))
		for k := range r.BySource {
			sources = append(sources, k)
		}
		sort.Strings(sources)
		for _, k := range sources {
			fmt.Printf(" %s=%d", k, r.BySource[k])
		}
		fmt.Println()
	}
	return nil
}
