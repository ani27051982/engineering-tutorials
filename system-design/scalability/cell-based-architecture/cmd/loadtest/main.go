// Command loadtest is make load-test. First half: one day of traffic with a
// bad release, a crashing request, a database failure and moves, against 1,
// 4 and 10 cells on a virtual clock, the same numbers on every machine.
// Second half: the real system on loopback ports, with live moves and a cell
// that is killed. It checks that no order is lost; speed is printed and
// never checked.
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

	"tutorials/system-design/scalability/cell-based-architecture/internal/scenarios"
	"tutorials/system-design/scalability/cell-based-architecture/internal/sim"
)

func main() {
	httpOnly := flag.Bool("http-only", false, "run only the real HTTP half")
	simOnly := flag.Bool("sim-only", false, "run only the simulation")
	repeat := flag.Int("repeat", 1, "run the HTTP half this many times")
	flag.Parse()
	start, failed := time.Now(), 0
	if !*httpOnly {
		day := sim.DefaultDay()
		fmt.Printf("24 hours, %d customers of uneven size, %g requests/s on average, seed %d, virtual clock\n\n", day.Customers, day.Rate, day.Seed)
		failed += scenarios.Report(os.Stdout, "day", scenarios.RunDays(day))
	}
	for i := 1; i <= *repeat && !*simOnly; i++ {
		text, bad := real()
		failed += bad
		fmt.Printf("== Real HTTP run %d of %d ==\n\n%s\n", i, *repeat, text)
	}
	fmt.Printf("load test took %.1f s\n", time.Since(start).Seconds())
	if failed > 0 {
		os.Exit(1)
	}
}

// real runs the system once on real ports, with a folder of its own for the
// routers' copies of the map.
func real() (string, int) {
	dir, err := os.MkdirTemp("", "cells-*")
	if err != nil {
		return err.Error(), 1
	}
	defer os.RemoveAll(dir)
	return report(sim.RunHTTP(sim.DefaultHTTPConfig(dir)))
}

func report(r sim.HTTPResult) (string, int) {
	if !r.OK() {
		return r.String(), 1
	}
	return r.String(), 0
}
