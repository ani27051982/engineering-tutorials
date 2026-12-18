// Shedding per shard. One API node serves four data shards; each shard's
// database takes 4 queries at a time (8 ms each, so 500 queries/s). When
// one shard is hot, a single global concurrency limit fills up with
// requests waiting for the hot shard's database, and requests for the cold
// shards are shed or wait behind them although their databases are idle.
// A limiter per shard sheds only the hot shard's excess.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"container/heap"
	"fmt"
	"time"

	ls "tutorials/system-design/scalability/load-shedding"
)

// PartitionConfig is one run of the per-shard comparison.
type PartitionConfig struct {
	Name     string
	PerShard bool
	Shards   int
	Conns    int           // database connections per shard
	DBTime   time.Duration // mean query time
	Rate     float64       // requests per second
	HotShare float64       // share of the traffic for shard 0
	Timeout  time.Duration
	Seed     uint64
	Duration time.Duration
}

// ShardResult is one shard's outcome.
type ShardResult struct {
	Shard      int     `json:"shard"`
	OfferedRPS float64 `json:"offered_rps"`
	SuccessPct float64 `json:"success_pct"`
	ShedPct    float64 `json:"shed_pct"`
}

// PartitionResult is what one run measured.
type PartitionResult struct {
	Name       string        `json:"name"`
	PerShard   bool          `json:"per_shard"`
	SuccessPct float64       `json:"success_pct"`
	Shards     []ShardResult `json:"shards"`
}

type pReq struct {
	shard   int
	created time.Duration
	req     ls.Request
	ok      bool
	shed    bool
}

// RunPartition runs the per-shard simulation (no retries, to isolate the effect).
func RunPartition(cfg PartitionConfig) PartitionResult {
	rngArr, rngMix, rngSvc := newRNG(cfg.Seed, 1), newRNG(cfg.Seed, 2), newRNG(cfg.Seed, 3)
	var events eventHeap
	var seq uint64
	push := func(at time.Duration, kind evKind, p *pReq, shard int) {
		seq++
		heap.Push(&events, &event{at: at, seq: seq, kind: kind, lr: &logical{}, gen: shard, att: &attempt{req: ls.Request{Meta: p}}})
	}
	// global admission (one Core with every connection) or one Core per shard
	var global *ls.Core
	cores := make([]*ls.Core, cfg.Shards)
	if cfg.PerShard {
		for i := range cores {
			cores[i] = ls.MustCore(ls.Config{Workers: cfg.Conns, MaxQueue: cfg.Conns, Deadlines: true, CostUnit: cfg.DBTime})
		}
	} else {
		global = ls.MustCore(ls.Config{Workers: cfg.Shards * cfg.Conns, MaxQueue: cfg.Shards * cfg.Conns, Deadlines: true, CostUnit: cfg.DBTime})
	}
	// per-shard database: busy connections and a FIFO (used in global mode)
	busy := make([]int, cfg.Shards)
	fifo := make([][]*pReq, cfg.Shards)
	var all []*pReq
	at := func(d time.Duration) time.Time { return ls.Epoch.Add(d) }
	var now time.Duration

	startDB := func(p *pReq) {
		busy[p.shard]++
		d := time.Duration(float64(cfg.DBTime) * (0.5 + rngSvc.Float64()))
		push(now+d, evDone, p, p.shard)
	}
	admitted := func(p *pReq) { // holds an admission slot: go to the database
		if cfg.PerShard {
			startDB(p) // the shard Core's workers are the connections
			return
		}
		if busy[p.shard] < cfg.Conns {
			startDB(p)
		} else {
			fifo[p.shard] = append(fifo[p.shard], p)
		}
	}
	shedAll := func(ds []ls.Drop) {
		for _, d := range ds {
			d.Req.Meta.(*pReq).shed = true
		}
	}
	push(0, evArrival, nil, 0)
	for events.Len() > 0 {
		ev := heap.Pop(&events).(*event)
		if ev.at > cfg.Duration+cfg.Timeout {
			break
		}
		now = ev.at
		switch ev.kind {
		case evArrival:
			if now < cfg.Duration {
				shard := 0
				if rngMix.Float64() >= cfg.HotShare {
					shard = 1 + rngMix.IntN(cfg.Shards-1)
				}
				p := &pReq{shard: shard, created: now}
				p.req = ls.Request{Class: ls.Normal, Cost: 1, Shard: shard, Deadline: at(now + cfg.Timeout), Meta: p}
				all = append(all, p)
				core := global
				if cfg.PerShard {
					core = cores[shard]
				}
				a := core.Arrive(&p.req, at(now))
				shedAll(a.Dropped)
				switch a.Decision {
				case ls.Admitted:
					admitted(p)
				case ls.Rejected:
					p.shed = true
				}
				gap := time.Duration(rngArr.ExpFloat64() / cfg.Rate * float64(time.Second))
				push(now+max(gap, time.Microsecond), evArrival, nil, 0)
			}
		case evDone:
			p := ev.att.req.Meta.(*pReq)
			busy[p.shard]--
			if now-p.created <= cfg.Timeout {
				p.ok = true
			}
			if cfg.PerShard {
				next, ds := cores[p.shard].Release(&p.req, at(now))
				shedAll(ds)
				if next != nil {
					admitted(next.Meta.(*pReq))
				}
				continue
			}
			if q := fifo[p.shard]; len(q) > 0 {
				fifo[p.shard] = q[1:]
				startDB(q[0])
			}
			next, ds := global.Release(&p.req, at(now))
			shedAll(ds)
			if next != nil {
				admitted(next.Meta.(*pReq))
			}
		}
	}
	res := PartitionResult{Name: cfg.Name, PerShard: cfg.PerShard}
	okAll := 0
	for s := 0; s < cfg.Shards; s++ {
		n, ok, shed := 0, 0, 0
		for _, p := range all {
			if p.shard != s {
				continue
			}
			n++
			if p.shed {
				shed++
			}
			if p.ok {
				ok++
			}
		}
		okAll += ok
		res.Shards = append(res.Shards, ShardResult{Shard: s, OfferedRPS: round(float64(n) / cfg.Duration.Seconds()),
			SuccessPct: pct(ok, n), ShedPct: pct(shed, n)})
	}
	res.SuccessPct = pct(okAll, len(all))
	return res
}

// PartitionComparison: 1,200 req/s, half of it for shard 0 (600/s against a
// 500/s database), global limit against a limiter per shard.
func PartitionComparison() []PartitionConfig {
	var out []PartitionConfig
	for _, per := range []bool{false, true} {
		name := "one global limit (16 + 16)"
		if per {
			name = "a limit per shard (4 + 4 each)"
		}
		out = append(out, PartitionConfig{Name: name, PerShard: per, Shards: 4, Conns: 4, DBTime: 8 * time.Millisecond,
			Rate: 1200, HotShare: 0.5, Timeout: time.Second, Seed: 31, Duration: 20 * time.Second})
	}
	return out
}

// RunPartitions runs configs in order.
func RunPartitions(cfgs []PartitionConfig) []PartitionResult {
	var out []PartitionResult
	for _, c := range cfgs {
		out = append(out, RunPartition(c))
	}
	return out
}

// PartitionTable formats the per-shard comparison.
func PartitionTable(rs []PartitionResult) string {
	s := "| admission | all shards | shard 0 (hot) | shard 1 | shard 2 | shard 3 |\n|---|---|---|---|---|---|\n"
	for _, r := range rs {
		s += fmt.Sprintf("| %s | %.1f%% |", r.Name, r.SuccessPct)
		for _, sh := range r.Shards {
			s += fmt.Sprintf(" %.1f%% ok, %.1f%% shed |", sh.SuccessPct, sh.ShedPct)
		}
		s += "\n"
	}
	return s
}
