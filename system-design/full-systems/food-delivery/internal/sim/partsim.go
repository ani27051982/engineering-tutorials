// Partitioning: rider location ingestion split by cell, with a hot business
// district, and city launch as a new partition.
//
// 20,000 riders in one big city ping every 5 s for 60 s (240,000 updates,
// 1% of them delivered late and out of order). 35% of riders are in three
// business districts at dinner time. The real RiderIndex is run with 1 and
// 16 shards, and with 16 shards rebalanced after the first 30 s (the
// hottest cells moved off the busiest shards); load is measured over the
// last 30 s. This is the load offered to a shard, not what a shard could take.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"fmt"
	"math"
	"math/rand/v2"
	"time"

	fd "tutorials/system-design/full-systems/food-delivery"
)

// PartConfig is one shard layout.
type PartConfig struct {
	Name      string
	Shards    int
	Block     int // geohash precision hashed to a shard
	Rebalance bool
}

// PartConfigs are the four layouts of make load-test.
func PartConfigs() []PartConfig {
	return []PartConfig{
		{Name: "1 shard", Shards: 1, Block: 5},
		{Name: "16 shards, hash(cell)", Shards: 16, Block: 6},
		{Name: "16 shards, hash(5 km block)", Shards: 16, Block: 5},
		{Name: "16 shards, block + hot cells moved", Shards: 16, Block: 5, Rebalance: true},
	}
}

// PartResult is one layout's outcome.
type PartResult struct {
	Name            string  `json:"name"`
	Shards          int     `json:"shards"`
	UpdatesPerSec   float64 `json:"updates_per_s"`
	BusiestPerSec   float64 `json:"busiest_shard_updates_per_s"`
	MaxOverMean     float64 `json:"busiest_over_mean"`
	BusiestSharePct float64 `json:"busiest_shard_pct"`
	CellsMoved      int     `json:"cells_moved"`
	StaleDropped    int     `json:"late_updates_dropped"`
	ShardsPerQuery  float64 `json:"shards_read_per_nearby_query"`
	RidersPerQuery  float64 `json:"riders_found_per_query"`
}

var hotspots = []fd.Point{{Lat: 12.9352, Lng: 77.6245}, {Lat: 12.9716, Lng: 77.6412}, {Lat: 12.9784, Lng: 77.5996}}

// RunPartition runs one layout.
func RunPartition(c PartConfig) PartResult {
	const riders = 20000
	center := fd.Point{Lat: 12.9716, Lng: 77.5946}
	rng := rand.New(rand.NewPCG(31, 31))
	idx := fd.NewRiderIndex(c.Shards)
	idx.BlockPrecision = c.Block
	ids := make([]string, riders)
	for i := range ids {
		ids[i] = fmt.Sprintf("r%05d", i)
	}
	clock := fd.NewManualClock(fd.Epoch)
	pos := make([]fd.Point, riders)
	for i := range pos {
		base, radius := center, 12.0
		if rng.Float64() < 0.35 {
			base, radius = hotspots[rng.IntN(len(hotspots))], 1.5
		}
		a, d := rng.Float64()*2*math.Pi, radius*math.Sqrt(rng.Float64())
		pos[i] = fd.Offset(base, d*math.Cos(a), d*math.Sin(a))
	}
	seqs := make([]int64, riders)
	var late []int
	res := PartResult{Name: c.Name, Shards: c.Shards}
	for tick := 0; tick < 12; tick++ { // 12 pings x 5 s
		now := fd.Epoch.Add(time.Duration(tick*5) * time.Second)
		clock.Set(now)
		if tick == 6 {
			if c.Rebalance {
				res.CellsMoved = len(idx.Rebalance(24))
			}
			idx.ResetLoad()
		}
		for _, i := range late { // last tick's late updates arrive now, older than the newest
			idx.Update(ids[i], pos[i], seqs[i]-1, now)
		}
		late = late[:0]
		for i := range pos {
			pos[i] = fd.Offset(pos[i], (rng.Float64()-0.5)*0.08, (rng.Float64()-0.5)*0.08)
			seqs[i] += 2
			idx.Update(ids[i], pos[i], seqs[i], now)
			if rng.Float64() < 0.01 {
				late = append(late, i)
			}
		}
	}
	load := idx.ShardLoad()
	sum, hi := 0, 0
	for _, n := range load {
		sum += n
		hi = max(hi, n)
	}
	res.UpdatesPerSec = round1(float64(sum) / 30)
	res.BusiestPerSec = round1(float64(hi) / 30)
	res.MaxOverMean = round2(float64(hi) / (float64(sum) / float64(len(load))))
	res.BusiestSharePct = round1(100 * float64(hi) / float64(sum))
	res.StaleDropped = idx.Stale
	// dispatch-style queries: riders within 3 km of 500 restaurants
	shards, found := 0, 0
	for q := 0; q < 500; q++ {
		base := center
		if q%2 == 0 {
			base = hotspots[q%3]
		}
		a, d := rng.Float64()*2*math.Pi, 3*math.Sqrt(rng.Float64())
		near, n := idx.Nearby(fd.Offset(base, d*math.Cos(a), d*math.Sin(a)), 3)
		shards += n
		found += len(near)
	}
	res.ShardsPerQuery = round1(float64(shards) / 500)
	res.RidersPerQuery = round1(float64(found) / 500)
	return res
}

// LaunchResult compares adding a city to an explicit routing table with
// hash(city) mod N.
type LaunchResult struct {
	CitiesBefore       int          `json:"cities_before"`
	PartitionsBefore   int          `json:"hash_partitions_before"`
	TableMovedCities   int          `json:"cities_moved_with_routing_table"`
	ModNMovedCities    int          `json:"cities_moved_with_hash_mod_n"`
	ModNMovedPct       float64      `json:"cities_moved_with_hash_mod_n_pct"`
	PlatformBefore     []string     `json:"platform_cities_before"`
	PlatformAfter      []string     `json:"platform_cities_after"`
	ExistingUntouched  bool         `json:"existing_partitions_untouched"`
	NewPartition       fd.Partition `json:"new_partition"`
	NewCityRestaurants int          `json:"new_city_restaurants"`
	NewCityRiders      int          `json:"new_city_riders"`
}

// RunLaunch launches Pune on a platform of three cities and compares the
// routing table with hash(city) mod N for a 40-city country.
func RunLaunch() LaunchResult {
	var r LaunchResult
	r.CitiesBefore, r.PartitionsBefore = 40, 8
	for i := 0; i < r.CitiesBefore; i++ {
		h := hash32(fmt.Sprintf("city-%02d", i))
		if h%8 != h%9 {
			r.ModNMovedCities++
		}
	}
	r.ModNMovedPct = round1(100 * float64(r.ModNMovedCities) / float64(r.CitiesBefore))
	p := fd.NewPlatform(fd.PlatformConfig{Engine: fd.DefaultEngineConfig(), Cache: fd.DefaultCacheConfig(),
		Clock: fd.NewManualClock(fd.Epoch)})
	for _, c := range fd.DefaultCities() {
		c.Restaurants, c.Riders = 50, 50
		p.LaunchCity(c)
	}
	r.PlatformBefore = p.Codes()
	before := map[string]*fd.Engine{}
	parts := map[string]fd.Partition{}
	for _, pt := range p.Partitions() {
		e, _ := p.Engine(pt.Code)
		before[pt.Code], parts[pt.Code] = e, pt
	}
	e := p.LaunchCity(fd.CitySpec{Name: "Pune", Code: "pnq", Center: fd.Point{Lat: 18.5204, Lng: 73.8567}, Region: "west", Standby: "south",
		Restaurants: 120, Riders: 150, Seed: 14})
	r.PlatformAfter = p.Codes()
	r.ExistingUntouched = true
	for _, pt := range p.Partitions() {
		if pt.Code == "pnq" {
			r.NewPartition = pt
			continue
		}
		now, _ := p.Engine(pt.Code)
		if now != before[pt.Code] || pt != parts[pt.Code] {
			r.ExistingUntouched = false
			r.TableMovedCities++
		}
	}
	r.NewCityRestaurants = len(p.Cat.IDs("Pune"))
	r.NewCityRiders = e.Riders.Count()
	return r
}

func hash32(s string) uint32 {
	var h uint32 = 2166136261
	for i := 0; i < len(s); i++ {
		h ^= uint32(s[i])
		h *= 16777619
	}
	return h
}

// PartTable formats the partition table.
func PartTable(rs []PartResult) string {
	out := fmt.Sprintf("%-34s %8s %12s %14s %10s %8s %8s %12s %10s\n", "layout", "updates/s", "busiest/s", "busiest/mean", "busiest %", "moved", "late", "shards/query", "riders/q")
	for _, r := range rs {
		out += fmt.Sprintf("%-34s %8.0f %12.0f %14.2f %9.1f%% %8d %8d %12.1f %10.1f\n", r.Name, r.UpdatesPerSec, r.BusiestPerSec,
			r.MaxOverMean, r.BusiestSharePct, r.CellsMoved, r.StaleDropped, r.ShardsPerQuery, r.RidersPerQuery)
	}
	return out
}
