// Command loadtest is make load-test. First half: the same traffic against
// four versions of the service on a virtual clock, the same numbers on every
// machine. Second half: the real service on loopback ports, with concurrent
// clients and a check server that dies. It checks that every answer is
// right; speed is printed and never checked.
//
//	go run ./cmd/loadtest                 # both halves
//	go run ./cmd/loadtest -http-only -repeat 10
//	go run ./cmd/loadtest -sim-only
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"os"
	"time"

	"tutorials/system-design/full-systems/permission-service/internal/scenarios"
	"tutorials/system-design/full-systems/permission-service/internal/sim"
)

func main() {
	httpOnly := flag.Bool("http-only", false, "run only the real HTTP half")
	simOnly := flag.Bool("sim-only", false, "run only the simulation")
	repeat := flag.Int("repeat", 1, "run the HTTP half this many times")
	flag.Parse()
	start, failed := time.Now(), 0
	if !*httpOnly {
		failed += simulate(sim.DefaultWorkload())
	}
	for i := 1; i <= *repeat && !*simOnly; i++ {
		cfg := sim.DefaultHTTPConfig()
		cfg.Seed = uint64(i)
		fmt.Printf("== Real HTTP run %d of %d ==\n\n%s\n", i, *repeat, report(sim.RunHTTP(cfg), &failed))
	}
	fmt.Printf("load test took %.1f s\n", time.Since(start).Seconds())
	if failed > 0 {
		os.Exit(1)
	}
}

func simulate(w sim.Workload) (failed int) {
	fmt.Printf("%d s of traffic, %d checks/s in three regions, seed %d, virtual clock\n\n", w.Seconds, w.ChecksPerSec, w.Seed)
	return scenarios.Report(os.Stdout, "load", scenarios.RunLoad(w))
}

func report(r sim.HTTPResult, failed *int) string {
	if !r.OK() {
		*failed++
	}
	return r.String()
}
