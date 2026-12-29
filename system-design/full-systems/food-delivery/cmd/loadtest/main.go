// Command loadtest runs both halves of make load-test:
//
//  1. deterministic simulations on a virtual clock (internal/sim) that
//     drive the real engine, dispatcher, cache, shedder and rider index: a
//     dinner rush in one city under four dispatch setups, per-API latency
//     with and without the menu cache, overload with and without priority
//     shedding, and rider-location partitioning (plus a city launch). The
//     same numbers are in tests/regression/golden/*.json and checked by a
//     test.
//
//  2. a short real HTTP run: the whole platform on a random loopback port,
//     -clients concurrent clients playing customers, tablets and riders for
//     -orders orders on a virtual clock that the driver advances between
//     phases. It prints req/s and per-API latency (machine dependent) and
//     fails only if an answer was wrong: an order left non-terminal, a
//     double charge, money that does not balance, a coupon over its limit,
//     an oversold dish, or counts that differ from /metrics.
//
//     go run ./cmd/loadtest                 # or: make load-test
//     go run ./cmd/loadtest -orders 10000   # a longer real run
//     go run ./cmd/loadtest -http-only -repeat 10
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"os"

	"tutorials/system-design/full-systems/food-delivery/internal/sim"
)

func main() {
	clients := flag.Int("clients", 32, "concurrent clients in the real HTTP run")
	orders := flag.Int("orders", 2000, "orders in the real HTTP run")
	repeat := flag.Int("repeat", 1, "how many times to repeat the real HTTP run")
	simOnly := flag.Bool("sim-only", false, "skip the real HTTP run")
	httpOnly := flag.Bool("http-only", false, "skip the simulations")
	flag.Parse()

	if !*httpOnly {
		fmt.Println("== 1. deterministic simulations (virtual clock, same numbers every run)")
		fmt.Println()
		fmt.Println("dinner rush, one city, 19:00 to 21:30 IST: orders ramp 15 -> 60 a minute by 19:20, hold, fall back by 20:30; 400 restaurants;")
		fmt.Println("kitchens slow down with load; 2% offline tablets, 2% rejections, 1% declines, 3% gateway timeouts; a rider goes silent after 0.25% of assignments and of pickups")
		fmt.Println("columns: assign = worth assigning (greedy: accepted; batched: 12 min before ready) -> rider assigned; accept = accepted -> rider assigned; deliver = placed -> delivered; rider wait = minutes a rider")
		fmt.Println("waits at the restaurant; food wait = minutes ready food waits for its rider; util = mean share of riders busy 19:20 to 20:00; ETA bias = actual")
		fmt.Println("minus promised (positive = late); <=5m = deliveries within 5 minutes of the promise")
		var rush []sim.RushResult
		for _, c := range sim.RushConfigs() {
			rush = append(rush, sim.RunRush(c))
		}
		fmt.Print(sim.RushTable(rush))
		fmt.Println()
		fmt.Println("per-API latency: 4,000 req/s for 60 s, 8 API nodes, database pool 20 x 30 ms, one viral restaurant takes about 11.5% of menu reads")
		var api []sim.APIResult
		for _, c := range sim.APIConfigs() {
			api = append(api, sim.RunAPI(c))
		}
		fmt.Print(sim.APITable(api))
		fmt.Println()
		fmt.Println("overload: one node, 32 workers, limit 128 in flight, 30 s; a request older than 2 s is useless to its client")
		var shed []sim.ShedResult
		for _, c := range sim.ShedConfigs() {
			shed = append(shed, sim.RunShed(c))
		}
		fmt.Print(sim.ShedTable(shed))
		fmt.Println()
		fmt.Println("rider location ingestion: 20,000 riders (35% in 3 hotspots), a ping every 5 s, 16 shards")
		var part []sim.PartResult
		for _, c := range sim.PartConfigs() {
			part = append(part, sim.RunPartition(c))
		}
		fmt.Print(sim.PartTable(part))
		l := sim.RunLaunch()
		fmt.Printf("city launch: %d cities on %d hash partitions; adding a partition moves %d cities (%.1f%%) with hash(city) mod N, %d with a routing table\n",
			l.CitiesBefore, l.PartitionsBefore, l.ModNMovedCities, l.ModNMovedPct, l.TableMovedCities)
		fmt.Printf("  launched %s (%s, standby %s) with %d restaurants and %d riders; existing partitions untouched: %v\n",
			l.NewPartition.City, l.NewPartition.Home, l.NewPartition.Standby, l.NewCityRestaurants, l.NewCityRiders, l.ExistingUntouched)
		fmt.Println()
	}
	if *simOnly {
		return
	}
	for i := 1; i <= *repeat; i++ {
		fmt.Printf("== 2. real HTTP run %d/%d: %d clients, %d orders in 3 cities on 127.0.0.1 (numbers depend on this machine)\n", i, *repeat, *clients, *orders)
		res, err := sim.RunHTTP(*clients, *orders)
		if err != nil {
			fmt.Fprintln(os.Stderr, "load test failed:", err)
			os.Exit(1)
		}
		fmt.Printf("%d requests in %.2fs: %.0f req/s; HTTP status counts %v\n", res.Requests, res.Elapsed.Seconds(), res.RPS, res.ByStatus)
		fmt.Print(res.LatencyLines())
		fmt.Printf("orders created %d (duplicate POSTs replayed %d, retried without the sold-out dish %d, without the coupon %d, gave up %v); dispatch rounds %d; tracking polls rate limited %d\n",
			res.Created, res.Replays, res.SoldOutRetries, res.CouponRetries, res.GaveUp, res.Rounds, res.RateLimited)
		fmt.Printf("final states %v; non-terminal %d; charged twice %d; captured %d - refunded %d paise balances with delivered: %v\n",
			res.Final, res.NonTerminal, res.DoubleCharged, res.Captured, res.Refunded, res.MoneyBalanced)
		fmt.Printf("coupon FLASH100 (limit %d per city) in use %v; oversold portions %d; /metrics: orders_placed_total %.0f, http_requests_total %.0f\n",
			res.CouponLimit, res.CouponUsed, res.Oversold, res.MetricPlaced, res.MetricRequests)
		if err := res.Check(); err != nil {
			fmt.Fprintln(os.Stderr, "load test failed:", err)
			os.Exit(1)
		}
		fmt.Println("OK: no order stuck, no double charge, money balances, no coupon overuse, nothing oversold, client counts equal /metrics")
	}
}
