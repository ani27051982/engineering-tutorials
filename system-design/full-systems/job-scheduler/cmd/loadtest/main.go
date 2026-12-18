// Command loadtest is make load-test. Two halves:
//
//  1. Deterministic (virtual clock): one simulated day with 100,000 job
//     definitions, the midnight spike, a bulk tenant, a zombie scheduler
//     and an hour-long scheduler outage, through four configurations; and
//     the due-index comparison (100,000 jobs, naive scan vs heap vs
//     buckets). Same numbers on every machine (the index table's
//     microseconds column excepted).
//
//  2. Real HTTP (wall clock): the service on a random loopback port,
//     thousands of jobs from concurrent clients, a scheduler node crashed
//     mid-run; checks every due run executed exactly once and lateness
//     stayed within the bound. Speed numbers vary by machine and are
//     printed, never asserted.
//
//     go run ./cmd/loadtest                 # both halves
//     go run ./cmd/loadtest -http-only -repeat 10
//     go run ./cmd/loadtest -sim-only
//
// Exit status is non-zero if any correctness check fails.
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"os"
	"time"

	"tutorials/system-design/full-systems/job-scheduler/internal/sim"
)

func main() {
	httpOnly := flag.Bool("http-only", false, "run only the real HTTP half")
	simOnly := flag.Bool("sim-only", false, "run only the deterministic half")
	repeat := flag.Int("repeat", 1, "run the HTTP half this many times in a row")
	oneOff := flag.Int("jobs", sim.DefaultHTTPConfig().OneOff, "one-off jobs in the HTTP half")
	flag.Parse()
	failed := false
	start := time.Now()
	if !*httpOnly {
		fmt.Println("== 1. one simulated day (virtual clock, deterministic) ==")
		rs := sim.RunAllDays(sim.DayConfigs())
		fmt.Print(sim.DayTable(rs))
		for _, r := range rs {
			fmt.Printf("%s: peak %d starts/min, workers %.1f%% busy, failover %.0f s, retries %d, effects deduplicated %d, fenced commits %d\n",
				r.Config.Name, r.PeakStartsPerMin, r.WorkerUtilPct, r.FailoverSeconds, r.Retries, r.EffectDedup, r.Fenced)
			if r.Missing > 0 {
				fmt.Printf("FAIL: %s lost %d due fire times\n", r.Config.Name, r.Missing)
				failed = true
			}
			if r.Config.Fencing && (r.DoubleFired > 0 || r.ExecutedTwice > 0) {
				fmt.Printf("FAIL: %s fired twice %d, effect twice %d\n", r.Config.Name, r.DoubleFired, r.ExecutedTwice)
				failed = true
			}
		}
		fmt.Println()
		fmt.Println("== 2. due index: 100,000 jobs, 10 minutes of 1 s ticks ==")
		fmt.Print(sim.IndexTable(sim.MeasureIndexes(sim.DefaultIndexConfig(), true)))
		fmt.Println("(entries examined are deterministic; microseconds per tick are this machine's)")
		fmt.Println()
	}
	if !*simOnly {
		cfg := sim.DefaultHTTPConfig()
		cfg.OneOff = *oneOff
		for i := 1; i <= *repeat; i++ {
			fmt.Printf("== 3. real HTTP run %d of %d (loopback, random port) ==\n", i, *repeat)
			cfg.Seed = uint64(7 + i)
			r, err := sim.RunHTTP(cfg)
			if err != nil {
				fmt.Println("FAIL:", err)
				failed = true
				continue
			}
			fmt.Print(sim.HTTPReport(r))
			if !r.OK() {
				failed = true
			}
		}
	}
	fmt.Printf("load test took %.1f s\n", time.Since(start).Seconds())
	if failed {
		os.Exit(1)
	}
}
