// The thundering herd: every client fails at the same instant (the server
// restarted and reset all connections) and retries against a server that
// can serve a fixed number of requests per 10 ms slot. Without jitter the
// clients stay in lock-step: each wave arrives in the same slot, the slot
// serves its capacity and turns the rest away, and the rest come back
// together again. Jitter breaks the lock-step.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"math"
	"sort"
	"time"

	retry "tutorials/system-design/patterns/retry-backoff"
)

// HerdConfig describes one herd run.
type HerdConfig struct {
	Name        string
	Clients     int           // all fail at t = 0
	PerSlot     int           // requests the server serves per slot
	Slot        time.Duration // 10 ms
	MaxAttempts int           // retries after the failure at t = 0, plus that first failed try
	Backoff     retry.Backoff
	Seed        uint64
	Bucket      time.Duration // timeline resolution (100 ms)
	Buckets     int           // timeline length
}

// HerdResult is what one run measured.
type HerdResult struct {
	Name            string  `json:"name"`
	Clients         int     `json:"clients"`
	Succeeded       int     `json:"succeeded"`
	GaveUp          int     `json:"gave_up"`
	Attempts        int     `json:"attempts"` // retries sent (the failures at t = 0 not counted)
	PeakSlot        int     `json:"peak_slot"`
	PeakSlotX       float64 `json:"peak_slot_x"` // busiest slot / slot capacity
	AllDoneS        float64 `json:"all_done_s"`  // when the last client finished (success or give-up)
	P50DoneS        float64 `json:"p50_done_s"`  // when half the clients had succeeded (-1: never)
	P99DoneS        float64 `json:"p99_done_s"`  // when 99% had succeeded (-1: never)
	Timeline        []int   `json:"timeline"`    // retries per bucket
	TimelineBucketM int     `json:"timeline_bucket_ms"`
}

// RunHerd runs one configuration on a virtual clock.
func RunHerd(cfg HerdConfig) HerdResult {
	rng := retry.NewRand(cfg.Seed)
	p := &retry.Policy{MaxAttempts: cfg.MaxAttempts, Backoff: cfg.Backoff, Rand: rng}
	type client struct {
		next    time.Duration
		attempt int // attempts made so far (the failed one at t = 0 is 1)
		prev    time.Duration
	}
	res := HerdResult{Name: cfg.Name, Clients: cfg.Clients, Timeline: make([]int, cfg.Buckets), TimelineBucketM: int(cfg.Bucket / time.Millisecond)}
	failed := retry.Verdict{Retry: true, Reason: "status_503"}
	var pending []*client
	schedule := func(c *client, now time.Duration) bool {
		d := p.Next(c.attempt, failed, c.prev, epoch.Add(now), time.Time{})
		if !d.Retry {
			return false
		}
		c.prev, c.next = d.Delay, now+d.Delay
		c.attempt++
		return true
	}
	for i := 0; i < cfg.Clients; i++ {
		c := &client{attempt: 1}
		if schedule(c, 0) {
			pending = append(pending, c)
		} else {
			res.GaveUp++
		}
	}
	var doneAt []float64
	last := time.Duration(0)
	// A retry with a tiny delay can land in a slot that was already
	// processed; the slot's capacity and count are shared, not reset.
	served, arrived := map[time.Duration]int{}, map[time.Duration]int{}
	for len(pending) > 0 {
		// Group the pending retries by slot, earliest slot first; within a
		// slot the server serves them in arrival order.
		sort.SliceStable(pending, func(i, j int) bool { return pending[i].next < pending[j].next })
		slot := pending[0].next / cfg.Slot
		end := 0
		for end < len(pending) && pending[end].next/cfg.Slot == slot {
			end++
		}
		batch := pending[:end]
		rest := append([]*client(nil), pending[end:]...)
		res.Attempts += len(batch)
		arrived[slot] += len(batch)
		if arrived[slot] > res.PeakSlot {
			res.PeakSlot = arrived[slot]
		}
		for _, c := range batch {
			if b := int(c.next / cfg.Bucket); b < cfg.Buckets {
				res.Timeline[b]++
			}
			if c.next > last {
				last = c.next
			}
			if served[slot] < cfg.PerSlot {
				served[slot]++
				res.Succeeded++
				doneAt = append(doneAt, c.next.Seconds())
				continue
			}
			if schedule(c, c.next+time.Millisecond) {
				rest = append(rest, c)
			} else {
				res.GaveUp++
			}
		}
		pending = rest
	}
	res.PeakSlotX = round2(float64(res.PeakSlot) / float64(cfg.PerSlot))
	res.AllDoneS = round3(last.Seconds())
	sort.Float64s(doneAt)
	res.P50DoneS, res.P99DoneS = quantileOf(doneAt, cfg.Clients, 0.5), quantileOf(doneAt, cfg.Clients, 0.99)
	return res
}

// quantileOf is the time by which a share q of all clients (not only the
// successful ones) had succeeded, or -1 if that never happened.
func quantileOf(sorted []float64, clients int, q float64) float64 {
	need := int(math.Ceil(q * float64(clients)))
	if need > len(sorted) || need < 1 {
		return -1
	}
	return round3(sorted[need-1])
}

// HerdConfigs compares four policies: 1,000 clients, a server serving 20
// per 10 ms (2,000/s, so all of them fit in half a second if spread
// evenly), 10 attempts, 100 ms base, 5 s cap.
func HerdConfigs() []HerdConfig {
	base, cap := 100*time.Millisecond, 5*time.Second
	mk := func(name string, b retry.Backoff) HerdConfig {
		return HerdConfig{Name: name, Clients: 1000, PerSlot: 20, Slot: 10 * time.Millisecond, MaxAttempts: 10,
			Backoff: b, Seed: 11, Bucket: 10 * time.Millisecond, Buckets: 200}
	}
	return []HerdConfig{
		mk("exponential, no jitter", retry.Capped{Base: base, Cap: cap}),
		mk("equal jitter", retry.EqualJitter{Base: base, Cap: cap}),
		mk("full jitter", retry.FullJitter{Base: base, Cap: cap}),
		mk("decorrelated jitter", retry.DecorrelatedJitter{Base: base, Cap: cap}),
	}
}

// RunHerds runs every configuration.
func RunHerds(cfgs []HerdConfig) []HerdResult {
	out := make([]HerdResult, len(cfgs))
	for i, c := range cfgs {
		out[i] = RunHerd(c)
	}
	return out
}
