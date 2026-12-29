// Command loadtest runs both halves of make load-test:
//
//  1. a deterministic simulation on a virtual clock (internal/sim) that
//     drives the real cluster code (host partitioning, Mercator frontiers,
//     Bloom-backed seen tests, adaptive politeness, the trap guard, the DNS
//     cache, fencing, rebalancing, recrawl scheduling) over a synthetic web
//     of 1,000 hosts with skewed sizes for 10 minutes. It prints pages per
//     second, how fast the crawl covers 20,000 new pages, errors, double
//     commits, lost URLs, politeness as the hosts saw it, latency
//     percentiles and the bandwidth conditional GET saved, for 1, 4 and 16
//     nodes partitioned by host and 16 nodes partitioned by URL, and what
//     one node gains from more fetch slots or more back queues. The same
//     numbers are in tests/regression/golden/load_test_simulation.json and
//     checked by a test.
//
//  2. a short real HTTP run: sites on loopback ports chosen by the OS,
//     crawled by Crawl with the real HTTPFetcher. It prints req/s and
//     latency percentiles (machine dependent) and fails only if a page was
//     missed or fetched twice, a host had two requests in flight, a fetch
//     failed or the crawler's metrics do not add up.
//
//     go run ./cmd/loadtest                    # or: make load-test
//     go run ./cmd/loadtest -hosts 32 -pages 500
//     go run ./cmd/loadtest -timeline          # also print pages/s every 10 s
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"os"
	"time"

	"tutorials/system-design/web-crawler/internal/sim"
)

func main() {
	hosts := flag.Int("hosts", 16, "sites in the real HTTP run")
	pages := flag.Int("pages", 250, "pages per site in the real HTTP run")
	workers := flag.Int("workers", 16, "concurrent fetches in the real HTTP run")
	timeline := flag.Bool("timeline", false, "print committed pages per second, every 10 s, for every config")
	flag.Parse()

	w := sim.DefaultWorkload()
	ws := sim.WorkloadSummary(w)
	fmt.Println("== 1. deterministic simulation (virtual clock, same numbers every run)")
	fmt.Printf("web: %d hosts, %d pages (busiest host %d, median host %d), %d links per page (%d%% to the same host);\n",
		ws["hosts"], ws["pages"], ws["busiest_host_pages"], ws["median_host_pages"], w.LinksPerPage, ws["same_host_links_pct"])
	fmt.Printf("politeness: Crawl-delay 1 s by default, 2 s on %d%% and 5 s on %d%% of hosts; %d%% of hosts answer 429 "+
		"(Retry-After %v) to requests closer than %v;\n", ws["delay_2s_pct"], ws["delay_5s_pct"], ws["rate_limited_hosts_pct"],
		w.RateLimitRetry, w.RateLimitGap)
	fmt.Printf("latency: %v median per host (10%% of hosts 6x slower), %v per DNS miss, 2 MB/s; %.1f%% timeouts, %.0f%% 503s;\n",
		w.MedianLatency, w.DNSLatency, 100*w.TimeoutRate, 100*w.Error503Rate)
	fmt.Printf("content: pages change every %v (news), %v (blogs) or %v; recrawl from the estimated change rate, conditional GET;\n",
		w.NewsEvery, w.BlogEvery, w.StaticEvery)
	fmt.Printf("%d fetch slots per node, %v run; churn: a node joins at %v, n02 crashes at %v, declared dead %v later\n",
		w.SlotsPerNode, w.Duration, w.JoinAt, w.CrashAt, w.DetectAfter)
	rs := sim.RunAll()
	fmt.Print(sim.Table(rs))
	fmt.Println("(pages/s: fetches recorded per second, avg and busiest 10 s; 20k new: when 20,000 new pages were fetched;")
	fmt.Println(" err %: 429, 503 and timeouts per request; dup: a page committed twice; lost: accepted but held by no node;")
	fmt.Println(" too soon: requests closer than the host's crawl delay; hostQPS: the busiest host in its busiest 10 s;")
	fmt.Println(" saved %: bytes conditional GET did not download; remote: links sent to another node)")
	for _, r := range rs {
		fmt.Printf("%-23s new %d, revisits %d (%d not modified), retries %d, gave up %d, re-queued after the crash %d, "+
			"hosts moved %d + %d, DNS queries %d for %d fetches, trapped %d\n",
			r.Name, r.NewPages, r.Revisits, r.NotModified, r.Retries, r.GaveUp, r.Requeued, r.HostsMoved, r.HostsRecovered,
			r.DNSResolved, r.DNSLookups, r.Trapped)
	}
	for _, o := range sim.OneNodeLimits() {
		fmt.Printf("1 node, %2d slots, %3d back queues: %.1f pages/s, %.1f slots busy on average\n",
			o.Slots, o.BackQueues, o.PagesPerSec, o.BusySlots)
	}
	if *timeline {
		for _, r := range rs {
			fmt.Printf("%-23s pages/s every 10 s: %v\n", r.Name, r.PagesPerSecBy10s)
		}
	}
	fmt.Println()

	fmt.Printf("== 2. real HTTP run: %d sites x %d pages on 127.0.0.1, %d workers, 1 ms crawl delay (numbers depend on this machine)\n",
		*hosts, *pages, *workers)
	start := time.Now()
	res, err := sim.RunHTTP(*hosts, *pages, *workers)
	if err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Printf("%d requests in %.2fs: %.0f req/s, p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, errors %d\n",
		res.Requests, res.Elapsed.Seconds(), res.RPS, res.P50Ms, res.P95Ms, res.P99Ms, res.Errors)
	fmt.Printf("robots.txt %d, max in flight per host %d, /metrics: %.0f fetches, %.0f seen URLs (%v in all)\n",
		res.RobotsRequests, res.MaxInFlightPerHost, res.MetricFetches, res.MetricSeen, time.Since(start).Round(time.Millisecond))
	if err := res.Check(); err != nil {
		fmt.Fprintln(os.Stderr, "load test failed:", err)
		os.Exit(1)
	}
	fmt.Println("OK: every page fetched exactly once, one request in flight per host, no errors, and /metrics add up")
}
