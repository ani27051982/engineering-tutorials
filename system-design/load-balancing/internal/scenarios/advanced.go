// Deterministic scripts for the advanced parts of the lesson: outlier
// detection, active health checks, slow start, zone-aware routing, the
// retry budget, bounded-load hashing and the load-test simulations.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"context"
	"errors"
	"math"
	"math/rand/v2"
	"strconv"
	"time"

	lb "tutorials/system-design/load-balancing"
	"tutorials/system-design/load-balancing/internal/sim"
)

var epoch = time.Unix(1_700_000_000, 0)

func secs(t time.Time) float64 { return math.Round(t.Sub(epoch).Seconds()*1000) / 1000 }

// OutlierDetection runs 100 s of traffic (20 requests per second to every
// backend that is in rotation) over six backends: a fails completely in
// [0 s, 5 s) and [30 s, 40 s), b fails 3 requests in every 10 all the
// time, the rest are healthy. Envoy's defaults except a 50% ejection cap.
// It also shows two small-pool cases: success rate cannot eject anything
// with 4 backends, failure percentage can; and the ejection cap.
func OutlierDetection() map[string]any {
	now := epoch
	cfg := lb.DefaultOutlierConfig()
	cfg.MaxEjectionPercent = 50
	bs := names(6)
	o := lb.NewOutlierDetector(cfg, func() time.Time { return now }, bs...)
	type ej struct {
		At       float64 `json:"at_s"`
		Backend  string  `json:"backend"`
		Reason   string  `json:"reason"`
		Multiple int     `json:"times_ejected"`
		Until    float64 `json:"until_s"`
	}
	var timeline []ej
	o.OnEject(func(e lb.Ejection) {
		timeline = append(timeline, ej{secs(now), e.Backend.Name, e.Reason, e.Multiple, secs(e.Until)})
	})
	sent := map[string]int{}
	for sec := 0; sec < 100; sec++ {
		for i := 0; i < 20; i++ {
			now = epoch.Add(time.Duration(sec)*time.Second + time.Duration(i)*10*time.Millisecond)
			for _, b := range bs {
				if !o.Alive(b) {
					continue
				}
				sent[b.Name]++
				ok := true
				switch b.Name {
				case "a":
					ok = !(sec < 5 || (sec >= 30 && sec < 40))
				case "b":
					ok = i%10 >= 3
				}
				o.Record(b, ok)
			}
		}
	}

	// Small pool: 4 backends, d fails 60%. Success rate needs 5 hosts and
	// even then a single outlier is at most sqrt(n-1) stdevs away.
	small := func(fp int) map[string]int {
		t := epoch
		c := lb.DefaultOutlierConfig()
		c.SuccessRateMinimumHosts = 4
		c.FailurePercentageThreshold = fp
		c.FailurePercentageMinimumHosts = 3
		c.FailurePercentageRequestVolume = 50
		pool := names(4)
		d := lb.NewOutlierDetector(c, func() time.Time { return t }, pool...)
		reasons := map[string]int{}
		d.OnEject(func(e lb.Ejection) { reasons[e.Reason]++ })
		for i := 0; i < 200; i++ {
			t = epoch.Add(time.Duration(i) * 55 * time.Millisecond) // 11 s: one interval evaluated
			for _, b := range pool {
				d.Record(b, !(b.Name == "d" && i%5 < 3))
			}
		}
		return reasons
	}

	// Ejection cap: 3 backends all failing, at most 34% (1 of 3) ejected.
	t := epoch
	capCfg := lb.DefaultOutlierConfig()
	capCfg.MaxEjectionPercent = 34
	three := names(3)
	capped := lb.NewOutlierDetector(capCfg, func() time.Time { return t }, three...)
	for i := 0; i < 5; i++ {
		for _, b := range three {
			capped.Record(b, false)
		}
	}
	var ejected []string
	for _, b := range capped.Ejected() {
		ejected = append(ejected, b.Name)
	}

	return map[string]any{
		"config": map[string]any{
			"consecutive_5xx": cfg.Consecutive5xx, "interval_s": cfg.Interval.Seconds(),
			"base_ejection_s": cfg.BaseEjectionTime.Seconds(), "max_ejection_percent": cfg.MaxEjectionPercent,
			"success_rate_minimum_hosts": cfg.SuccessRateMinimumHosts, "success_rate_request_volume": cfg.SuccessRateRequestVolume,
			"success_rate_stdev_factor": cfg.SuccessRateStdevFactor,
		},
		"timeline":      timeline,
		"requests_sent": sent,
		"small_pool_4_hosts_d_fails_60pct": map[string]any{
			"success_rate_only":          small(0),
			"with_failure_percentage_50": small(50),
		},
		"max_ejection_percent_34_all_3_failing": map[string]any{"ejected": ejected, "skipped": capped.Skipped()},
	}
}

// ActiveHealth probes three backends every 5 s for 30 s, without and with
// 20% jitter, and shows b turning unhealthy after 3 failed probes and
// healthy again after 2 good ones.
func ActiveHealth() map[string]any {
	run := func(jitter float64) (map[string][]float64, int, []string) {
		now := epoch
		bs := names(3)
		down := false
		probe := func(_ context.Context, b *lb.Backend) error {
			if b.Name == "b" && down {
				return errors.New("connection refused")
			}
			return nil
		}
		a := lb.NewActiveHealth(lb.ActiveHealthConfig{Interval: 5 * time.Second, Jitter: jitter},
			probe, func() time.Time { return now }, rand.New(rand.NewPCG(11, 12)), bs...)
		var changes []string
		for ms := 0; ms <= 60_000; ms += 100 {
			now = epoch.Add(time.Duration(ms) * time.Millisecond)
			down = ms >= 10_000 && ms < 40_000
			for _, tr := range a.Tick(context.Background()) {
				state := "unhealthy"
				if tr.Healthy {
					state = "healthy"
				}
				changes = append(changes, tr.Backend.Name+" "+state+" at "+formatSecs(secs(tr.At)))
			}
		}
		probes := map[string][]float64{}
		var all []time.Time
		for _, b := range bs {
			for _, pt := range a.ProbeTimes(b) {
				if pt.Sub(epoch) <= 30*time.Second {
					probes[b.Name] = append(probes[b.Name], secs(pt))
					all = append(all, pt)
				}
			}
		}
		return probes, lb.DistinctProbeMillis(all, 5*time.Second), changes
	}
	p0, d0, c0 := run(0)
	p1, d1, c1 := run(0.2)
	return map[string]any{
		"interval_s": 5, "unhealthy_threshold": 3, "healthy_threshold": 2, "b_down_between_s": []int{10, 40},
		"no_jitter":    map[string]any{"probe_times_s": p0, "distinct_offsets": d0, "transitions": c0},
		"jitter_20pct": map[string]any{"probe_times_s": p1, "distinct_offsets": d1, "transitions": c1},
	}
}

func formatSecs(v float64) string { return strconv.FormatFloat(v, 'f', -1, 64) + "s" }

func itoa(i int) string { return strconv.Itoa(i) }

// SlowStart shows the ramp of a backend added to a warm pool: its weight
// factor over a 30 s window (aggression 1 and 2) and the share of 100
// concurrent requests it wins each second under least request.
func SlowStart() map[string]any {
	now := epoch
	clock := func() time.Time { return now }
	factors := map[string][]float64{}
	for _, aggr := range []float64{1, 2} {
		p := lb.NewPool(lb.PoolConfig{SlowStart: 30 * time.Second, SlowStartMinPercent: 10, SlowStartAggression: aggr}, clock, names(3)...)
		d := lb.NewBackend("d", 1)
		now = epoch
		p.Add(d)
		var row []float64
		for _, s := range []int{0, 3, 6, 15, 24, 30} {
			now = epoch.Add(time.Duration(s) * time.Second)
			row = append(row, math.Round(p.SlowStartFactor(d)*1000)/1000)
		}
		key := "aggression_1"
		if aggr == 2 {
			key = "aggression_2"
		}
		factors[key] = row
	}

	now = epoch
	warm := names(3)
	p := lb.NewPool(lb.PoolConfig{SlowStart: 30 * time.Second, SlowStartMinPercent: 10, SlowStartAggression: 1}, clock, warm...)
	d := lb.NewBackend("d", 1)
	p.Add(d)
	s := lb.NewLeastRequest(p, 2, rand.New(rand.NewPCG(13, 14)))
	var share []float64
	for _, sec := range []int{0, 3, 6, 15, 24, 30} {
		now = epoch.Add(time.Duration(sec) * time.Second)
		var held []*lb.Backend
		won := 0
		for i := 0; i < 100; i++ {
			b, _ := s.Pick("", nil)
			b.Acquire()
			held = append(held, b)
			if b == d {
				won++
			}
		}
		for _, b := range held {
			b.Release()
		}
		share = append(share, float64(won)/100)
	}
	return map[string]any{
		"window_s": 30, "min_percent": 10, "at_s": []int{0, 3, 6, 15, 24, 30},
		"weight_factor":            factors,
		"new_backend_share_of_100": share,
		"fair_share":               0.25,
	}
}

// ZoneAware routes 3,000 requests from a proxy in zone A over three
// backends in A and three in B, as zone A loses backends.
func ZoneAware() map[string]any {
	mk := func() []*lb.Backend {
		var bs []*lb.Backend
		for i, z := range []string{"A", "A", "A", "B", "B", "B"} {
			b := lb.NewBackend(string(rune('a'+i)), 1)
			b.Zone = z
			bs = append(bs, b)
		}
		return bs
	}
	type row struct {
		HealthyInA int            `json:"healthy_backends_in_A"`
		LocalShare float64        `json:"local_share"`
		Counts     map[string]int `json:"requests_by_zone"`
	}
	var rows []row
	for _, healthy := range []int{3, 2, 1, 0} {
		bs := mk()
		z := lb.NewZoneAware("A", 1.4, rand.New(rand.NewPCG(15, 16)), bs...)
		dead := map[string]bool{}
		for i := healthy; i < 3; i++ {
			dead[bs[i].Name] = true
		}
		alive := func(b *lb.Backend) bool { return !dead[b.Name] }
		rows = append(rows, row{healthy, math.Round(z.LocalShare(alive)*1000) / 1000, lb.ZoneCounts(z, 3000, alive)})
	}
	return map[string]any{"local_zone": "A", "overprovisioning_factor": 1.4, "rows": rows}
}

// RetryBudget: 20% budget, minimum 2 retries per second, burst 10.
func RetryBudget() map[string]any {
	now := epoch
	r := lb.NewRetryBudget(0.2, 2, 10, func() time.Time { return now })
	var log []string
	try := func(label string) {
		if r.TryWithdraw() {
			log = append(log, label+": allowed")
		} else {
			log = append(log, label+": denied")
		}
	}
	for i := 0; i < 10; i++ {
		r.Deposit() // 10 requests: 2 tokens
	}
	for i := 1; i <= 6; i++ {
		try("t=0s retry " + itoa(i))
	}
	now = epoch.Add(1500 * time.Millisecond)
	for i := 0; i < 100; i++ {
		r.Deposit() // 100 requests would be 20 tokens, but the balance caps at 10
	}
	for i := 1; i <= 14; i++ {
		try("t=1.5s retry " + itoa(i))
	}
	allowed, denied := r.Stats()
	return map[string]any{"ratio": 0.2, "min_per_second": 2, "burst": 10, "log": log, "allowed": allowed, "denied": denied}
}

// BoundedLoadHash sends 2,000 requests with a hot key (40% of traffic to
// user-0, the rest spread over 500 users) with 64 requests in flight, over
// a plain ring and over the ring with a 1.25 load bound.
func BoundedLoadHash() map[string]any {
	run := func(bounded bool) (map[string]int, map[string]int64, int) {
		bs := names(4)
		ring := lb.NewConsistentHash(160, bs...)
		var s lb.Strategy = ring
		if bounded {
			s = lb.NewBoundedLoadHash(ring, 1.25)
		}
		rng := rand.New(rand.NewPCG(17, 18))
		counts := map[string]int{}
		peak := map[string]int64{}
		var inflight []*lb.Backend
		hotHome, hotMoved := "", 0
		home, _ := ring.Pick("user-0", nil)
		hotHome = home.Name
		for i := 0; i < 2000; i++ {
			key := "user-0"
			if rng.Float64() >= 0.4 {
				key = "user-" + itoa(1+rng.IntN(500))
			}
			b, _ := s.Pick(key, nil)
			b.Acquire()
			inflight = append(inflight, b)
			counts[b.Name]++
			if key == "user-0" && b.Name != hotHome {
				hotMoved++
			}
			if b.Active() > peak[b.Name] {
				peak[b.Name] = b.Active()
			}
			if len(inflight) == 64 {
				inflight[0].Release()
				inflight = inflight[1:]
			}
		}
		return counts, peak, hotMoved
	}
	c0, p0, m0 := run(false)
	c1, p1, m1 := run(true)
	return map[string]any{
		"in_flight": 64, "hot_key_share": 0.4, "factor": 1.25,
		"plain_ring":   map[string]any{"requests": c0, "peak_in_flight": p0, "hot_key_requests_off_home": m0},
		"bounded_load": map[string]any{"requests": c1, "peak_in_flight": p1, "hot_key_requests_off_home": m1},
	}
}

// LoadTestSimulation is the main table printed by make load-test.
func LoadTestSimulation() map[string]any {
	return map[string]any{
		"workload": "700 req/s Poisson for 30 s; n1..n4: 4 workers, 20 ms mean; slow: 200 ms mean; " +
			"flaky: 6 s up then 4 s answering 503 to 90% of requests in 2 ms; 1 s timeout; no retries",
		"results": sim.RunAll(sim.StrategyComparison()),
	}
}

// RetryStormSimulation is the retry table printed by make load-test.
func RetryStormSimulation() map[string]any {
	return map[string]any{
		"workload": "round robin, 20 s; outage: 500 req/s over 4 normal backends and 1 dead one; " +
			"overload: 1100 req/s over 4 backends (capacity about 800 req/s) that shed load past 16 queued requests",
		"results": sim.RunAll(sim.RetryComparison()),
	}
}
