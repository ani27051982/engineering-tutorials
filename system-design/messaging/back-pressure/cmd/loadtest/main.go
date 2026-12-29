// Command loadtest runs both halves of make load-test:
//
//  1. a deterministic simulation on a virtual clock (internal/sim) that
//     drives the real Queue, SpillQueue, AIMD, TokenBucket, FairQueue
//     and concurrency limits through the same 3x overload burst
//     (500 msg/s, 3,000 msg/s from 10 s to 15 s, against a sink that does
//     1,000 msg/s) with every strategy; then the writer's concurrency
//     limit (static or adaptive) while the sink loses half its slots; then
//     four tenants sharing one pipeline. The same numbers are in
//     tests/regression/golden/*_simulation.json and checked by a test.
//
//  2. a short real HTTP run: the ingestion API on a random loopback port,
//     -clients concurrent clients posting -events events in batches of 10,
//     a noisy tenant over its edge rate, and the sink dropping to 4 slots
//     for the second quarter of the run. It prints events/s and latency
//     percentiles (machine dependent) and fails only if an event was lost
//     or written twice, or the metrics do not add up.
//
//     go run ./cmd/loadtest                 # or: make load-test
//     go run ./cmd/loadtest -events 20000   # a longer real run
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"os"

	"tutorials/system-design/messaging/back-pressure/internal/sim"
)

func main() {
	clients := flag.Int("clients", 16, "concurrent clients in the real HTTP run")
	events := flag.Int("events", 4000, "events in the real HTTP run")
	flag.Parse()

	w := sim.Workload()
	fmt.Println("== 1. deterministic simulation (virtual clock, same numbers every run)")
	for _, k := range sim.SortedKeys(w) {
		fmt.Printf("%-13s %v\n", k+":", w[k])
	}
	fmt.Println("columns: lost = offered but never written (dropped, evicted, or in memory when the process crashed);")
	fmt.Println("goodput = distinct messages written per second from 10 s to 30 s; latency is arrival at the source to write,")
	fmt.Println("waiting at the source included; backlog cleared = first time after the burst with fewer than 100 messages in the system")
	results := sim.RunAll(sim.StrategyComparison())
	fmt.Print(sim.Table(results))
	fmt.Println()
	fmt.Println("consistency, derived from the same runs (per-partition order checked at the sink):")
	fmt.Print(sim.ConsistencyMarkdown(sim.ConsistencyTable(results)))
	fmt.Println()
	fmt.Println("writer concurrency limit (block entry), sink down from 20 to 10 slots from 25 s to 35 s:")
	fmt.Print(sim.LimitTable(sim.RunAll(sim.ConcurrencyComparison())))
	fmt.Println()
	fmt.Println("four tenants share the pipeline: a sends 200 msg/s and 2,600 msg/s from 10 s to 20 s; b, c, d send 100 msg/s:")
	fmt.Print(sim.FairnessTable(sim.RunAll(sim.FairnessComparison())))
	fmt.Println()

	fmt.Printf("== 2. real HTTP run: %d clients, %d events to POST /events on 127.0.0.1 (numbers depend on this machine)\n", *clients, *events)
	fmt.Println("block entry of 500, 64 between stages, Vegas limit; sink 20 slots x 5 ms, 4 slots from 25% to 50% of the run;")
	fmt.Println("edge limit 1,000 events/s per tenant (the noisy tenant sends 40% of the batches); clients resend after 10 ms")
	res, err := sim.RunHTTP(*clients, *events)
	if err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Print(res.String())
	fmt.Printf("%d events in %.2fs; accepted %d, delivered %d, sink wrote %d\n", res.Events, res.Elapsed.Seconds(),
		res.Accepted, res.Delivered, res.SinkWrites)
	if err := res.Check(); err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Println("OK: every event was written exactly once and the metrics add up")
}
