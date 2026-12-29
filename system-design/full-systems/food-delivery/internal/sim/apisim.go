// API latency at the dinner peak: one city's API fleet (8 nodes) serving
// 4,000 requests a second for 60 virtual seconds, driving the real cache
// code (L1 hot keys, L2 shards, stale-while-revalidate, coalescing) and the
// real search code, with a modelled database for menu loads (20
// connections, 30 ms per load, FIFO queue).
//
// Mix: 50% menu, 20% search, 20% tracking, 6% quote, 4% place order.
// Menu popularity is skewed; 8% of the menu reads are sent to one viral
// restaurant, which is also the most popular of the rest, so it gets about
// 11.5% of all menu reads. Service times (ms): L1 0.2, L2 1.5, database 30 (x5 for 1% of
// loads), search 3 + 0.01 per cell scanned + 0.02 per candidate, tracking
// 1.5, quote 4, place order 12 (the payment is asynchronous, so the
// gateway's 300 ms is not in this number). Every time has +-25% jitter.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"container/heap"
	"fmt"
	"math"
	"math/rand/v2"
	"time"

	fd "tutorials/system-design/full-systems/food-delivery"
)

// APIConfig is one cache configuration.
type APIConfig struct {
	Name  string
	Cache fd.CacheConfig
}

// APIConfigs are the three configurations of make load-test.
func APIConfigs() []APIConfig {
	noCache := fd.CacheConfig{Shards: 8}
	naive := fd.CacheConfig{TTL: 10 * time.Second, Shards: 8}
	full := fd.DefaultCacheConfig()
	full.TTL = 10 * time.Second
	return []APIConfig{
		{Name: "no cache", Cache: noCache},
		{Name: "cache, TTL 10 s only", Cache: naive},
		{Name: "cache + stale-while-revalidate + coalescing + L1 hot keys", Cache: full},
	}
}

// APILatency is p50/p95/p99 of one API in milliseconds.
type APILatency struct {
	API      string  `json:"api"`
	Requests int     `json:"requests"`
	P50      float64 `json:"p50_ms"`
	P95      float64 `json:"p95_ms"`
	P99      float64 `json:"p99_ms"`
}

// APIResult is one configuration's outcome.
type APIResult struct {
	Name             string         `json:"name"`
	APIs             []APILatency   `json:"apis"`
	MenuOutcomes     map[string]int `json:"menu_outcomes"`
	DBLoads          int            `json:"db_menu_loads"`
	DBLoadsPerSecMax int            `json:"db_menu_loads_max_per_second"` // asked for in one second; the pool does about 640/s
	ViralLoads       int            `json:"db_loads_of_viral_menu"`
	HottestShardPct  float64        `json:"hottest_l2_shard_pct"`
	EvenShardPct     float64        `json:"even_l2_shard_pct"`
}

type fill struct {
	at  time.Time
	seq int
	key string
	fl  *fd.Flight
}

type fillq []fill

func (q fillq) Len() int { return len(q) }
func (q fillq) Less(i, j int) bool {
	if !q[i].at.Equal(q[j].at) {
		return q[i].at.Before(q[j].at)
	}
	return q[i].seq < q[j].seq
}
func (q fillq) Swap(i, j int) { q[i], q[j] = q[j], q[i] }
func (q *fillq) Push(x any)   { *q = append(*q, x.(fill)) }
func (q *fillq) Pop() any {
	old := *q
	x := old[len(old)-1]
	*q = old[:len(old)-1]
	return x
}

// RunAPI runs one configuration.
func RunAPI(c APIConfig) APIResult {
	const (
		rate     = 4000.0
		seconds  = 60
		nodes    = 8
		dbConns  = 20
		viralPct = 0.08
	)
	cat := fd.NewCatalogue(8)
	e := fd.NewEngine("Bengaluru", "blr", fd.DefaultEngineConfig(), fd.EngineDeps{Catalogue: cat, Gateway: fd.NewFakeGateway(),
		Clock: fd.NewManualClock(fd.Epoch)})
	fd.SeedCity(cat, e, fd.CitySpec{Name: "Bengaluru", Code: "blr", Center: fd.Point{Lat: 12.9716, Lng: 77.5946}, Restaurants: 400, Riders: 0, Seed: 11})
	ids := cat.IDs("Bengaluru")
	rng := rand.New(rand.NewPCG(7, 7))
	// search cost per customer location (a pool of 200 places)
	searchCost := make([]float64, 200)
	for i := range searchCost {
		ang, d := rng.Float64()*2*math.Pi, 6*math.Sqrt(rng.Float64())
		p := fd.Offset(fd.Point{Lat: 12.9716, Lng: 77.5946}, d*math.Cos(ang), d*math.Sin(ang))
		_, st := cat.Search("Bengaluru", p, "", fd.Epoch, 20, nil)
		searchCost[i] = 3 + 0.01*float64(st.CellsScanned) + 0.02*float64(st.Candidates)
	}
	weights := make([]float64, len(ids))
	total := 0.0
	for i := range ids {
		weights[i] = 1 / math.Pow(float64(i+1), 0.6)
		total += weights[i]
	}
	viral := ids[0]
	pickMenu := func() string {
		if rng.Float64() < viralPct {
			return viral
		}
		x := rng.Float64() * total
		for i, w := range weights {
			if x < w {
				return ids[i]
			}
			x -= w
		}
		return ids[len(ids)-1]
	}

	cache := fd.NewMenuCache(c.Cache)
	ns := make([]*fd.Node, nodes)
	for i := range ns {
		ns[i] = cache.NewNode()
	}
	db := make([]time.Time, dbConns) // when each connection is free
	fills := &fillq{}
	fseq := 0
	lat := map[string][]float64{}
	dbPerSec := map[int]int{}
	viralLoads := 0
	jit := func(ms float64) float64 { return ms * (0.75 + 0.5*rng.Float64()) }
	dbLoad := func(now time.Time) time.Time {
		k := 0
		for i := range db {
			if db[i].Before(db[k]) {
				k = i
			}
		}
		start := now
		if db[k].After(start) {
			start = db[k]
		}
		d := jit(30)
		if rng.Float64() < 0.01 {
			d *= 5
		}
		db[k] = start.Add(time.Duration(d * float64(time.Millisecond)))
		dbPerSec[int(now.Sub(fd.Epoch).Seconds())]++
		return db[k]
	}
	pending := map[string]time.Time{} // key -> when the in-flight load completes
	val := []byte("menu")
	now := fd.Epoch
	end := fd.Epoch.Add(seconds * time.Second)
	for n := 0; now.Before(end); n++ {
		now = now.Add(time.Duration(-math.Log(1-rng.Float64()) / rate * float64(time.Second)))
		for fills.Len() > 0 && !(*fills)[0].at.After(now) {
			f := heap.Pop(fills).(fill)
			cache.Complete(f.key, val, nil, f.at, f.fl)
			if pending[f.key].Equal(f.at) {
				delete(pending, f.key)
			}
		}
		node := ns[n%nodes]
		ms := 0.0
		api := ""
		switch x := rng.Float64(); {
		case x < 0.50:
			api = "menu"
			key := pickMenu()
			if _, ok := node.ReadNear(key, now); ok {
				ms = jit(0.2)
				break
			}
			_, out, fl, leader := cache.Lookup(key, now)
			switch out {
			case fd.Hit:
				node.Keep(key, val, now)
				ms = jit(1.5)
			case fd.StaleHit:
				ms = jit(1.5)
				if leader {
					done := dbLoad(now)
					fseq++
					heap.Push(fills, fill{at: done, seq: fseq, key: key, fl: fl})
					pending[key] = done
					if key == viral {
						viralLoads++
					}
				}
			case fd.Coalesced:
				ms = pending[key].Sub(now).Seconds()*1000 + jit(1.5)
			case fd.Miss:
				done := dbLoad(now)
				ms = done.Sub(now).Seconds()*1000 + jit(1.5)
				fseq++
				heap.Push(fills, fill{at: done, seq: fseq, key: key, fl: fl})
				if c.Cache.Coalesce {
					pending[key] = done
				}
				node.Keep(key, val, done)
				if key == viral {
					viralLoads++
				}
			}
		case x < 0.70:
			api = "search"
			ms = jit(searchCost[rng.IntN(len(searchCost))])
		case x < 0.90:
			api = "track"
			ms = jit(1.5)
		case x < 0.96:
			api = "quote"
			ms = jit(4)
		default:
			api = "place_order"
			ms = jit(12)
		}
		lat[api] = append(lat[api], ms)
	}
	res := APIResult{Name: c.Name, MenuOutcomes: map[string]int{}, DBLoads: cache.Loads}
	for _, a := range []string{"menu", "search", "track", "quote", "place_order"} {
		xs := lat[a]
		res.APIs = append(res.APIs, APILatency{API: a, Requests: len(xs), P50: round2(fd.Percentile(xs, 50)),
			P95: round2(fd.Percentile(xs, 95)), P99: round2(fd.Percentile(xs, 99))})
	}
	for k, v := range cache.Stats {
		res.MenuOutcomes[string(k)] = v
	}
	for _, v := range dbPerSec {
		res.DBLoadsPerSecMax = max(res.DBLoadsPerSecMax, v)
	}
	res.ViralLoads = viralLoads
	sum, hi := 0, 0
	for _, h := range cache.ShardHits {
		sum += h
		hi = max(hi, h)
	}
	if sum > 0 {
		res.HottestShardPct = round1(100 * float64(hi) / float64(sum))
	}
	res.EvenShardPct = round1(100 / float64(len(cache.ShardHits)))
	return res
}

// APITable formats the per-API latency table.
func APITable(rs []APIResult) string {
	out := fmt.Sprintf("%-58s %-12s %8s %9s %9s %9s\n", "configuration", "api", "requests", "p50 ms", "p95 ms", "p99 ms")
	for _, r := range rs {
		for _, a := range r.APIs {
			out += fmt.Sprintf("%-58s %-12s %8d %9.2f %9.2f %9.2f\n", r.Name, a.API, a.Requests, a.P50, a.P95, a.P99)
		}
		out += fmt.Sprintf("  -> database menu loads %d (max %d asked for in one second), of the viral menu %d; hottest L2 shard %.1f%% of L2 reads (even %.1f%%); menu outcomes %v\n",
			r.DBLoads, r.DBLoadsPerSecMax, r.ViralLoads, r.HottestShardPct, r.EvenShardPct, r.MenuOutcomes)
	}
	return out
}
