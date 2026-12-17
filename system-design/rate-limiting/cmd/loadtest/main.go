// Command loadtest is `make load-test`.
//
//  1. A deterministic simulation on a virtual clock that drives the real
//     limiter code in distributed/ with bursty multi-tenant traffic and
//     prints accuracy, store load and latency for each approach, plus the
//     outage, clock-skew, retry-storm, fairness, partitioning and
//     consistency scenarios. These numbers are identical on every run and
//     are pinned by tests/regression/golden.
//
//  2. A short real HTTP run: an in-process gateway on 127.0.0.1 (a free
//     port), concurrent clients, a few thousand requests. Its req/s and
//     latency depend on the machine; only its correctness is checked.
//
//     go run ./cmd/loadtest                 # or: make load-test
//     go run ./cmd/loadtest -clients 32 -per-client 500
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"os"
	"time"

	"tutorials/system-design/rate-limiting/sim"
)

func main() {
	clients := flag.Int("clients", 16, "concurrent HTTP clients in the real run")
	perClient := flag.Int("per-client", 250, "requests per client in the real run")
	flag.Parse()

	began := time.Now()
	sim.RunAll().Print(os.Stdout)
	fmt.Printf("\n(simulation took %s of real time)\n", time.Since(began).Round(time.Millisecond))

	fmt.Printf("\n== Real HTTP run (machine dependent): %d clients x %d requests\n", *clients, *perClient)
	r, err := sim.HTTPRun(*clients, *perClient)
	if err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Printf("server %s: %d requests in %s = %.0f req/s; 200: %d, 429: %d, errors: %d; p50 %s p95 %s p99 %s\n",
		r.Addr, r.Requests, r.Elapsed.Round(time.Millisecond), r.ReqPerSec(), r.OK, r.Limited, r.Errors,
		r.P50.Round(time.Microsecond), r.P95.Round(time.Microsecond), r.P99.Round(time.Microsecond))
	fmt.Printf("OK: no errors, 200 + 429 = %d sent, /metrics counted %d decisions\n", r.Requests, r.MetricsTotal)
}
