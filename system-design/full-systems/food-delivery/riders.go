// Rider location ingestion, partitioned by cell.
//
// Every online rider sends a position every few seconds: at dinner time
// that is the largest write stream in the system (300,000 riders every 5 s
// is 60,000 writes per second in a big country). The index is split into
// shards by geohash cell, so "riders near this restaurant" reads only the
// shards that own the cells around it, and the writes of one city spread
// over many shards.
//
// Cells are assigned to shards by a table that starts as a hash of the
// cell's 5 km block (its 5-character geohash prefix), so neighbouring cells
// share a shard and "riders within 3 km" reads 2 to 4 shards instead of all
// of them. The table can be changed: a hot cell (the business district at
// 20:00) can be moved to the least loaded shard by Rebalance, which plain
// hash(cell) mod N cannot do.
//
// Positions are ephemeral (a fresh one arrives in 5 s), so the index lives
// in memory; updates carry a per-rider sequence number and an older update
// that arrives late (reordered by the network) is dropped instead of moving
// the rider back.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"hash/fnv"
	"sort"
	"sync"
	"time"
)

// RiderPos is the last known position of a rider.
type RiderPos struct {
	ID   string    `json:"rider_id"`
	Loc  Point     `json:"location"`
	Cell string    `json:"cell"`
	Seq  int64     `json:"seq"`
	At   time.Time `json:"at"`
}

type riderShard struct {
	mu          sync.RWMutex
	riders      map[string]*RiderPos
	cells       map[string]map[string]bool
	Updates     int
	cellUpdates map[string]int
}

type riderMeta struct {
	cell string
	seq  int64
}

type metaStripe struct {
	mu sync.Mutex
	m  map[string]riderMeta
}

// RiderIndex is the sharded rider location index of one city.
type RiderIndex struct {
	// BlockPrecision is the geohash length hashed to pick a cell's shard:
	// 5 (about 5 km blocks, the default) keeps neighbours together; 6 hashes
	// every cell on its own and scatters neighbours over all shards.
	BlockPrecision int
	mu             sync.RWMutex
	shards         []*riderShard
	assign         map[string]int // cell -> shard, for moved cells
	meta           [16]*metaStripe
	Stale          int // updates dropped because they were older than the last one
	Moves          int // cells moved by Rebalance
	updates        int
	statMu         sync.Mutex
}

// NewRiderIndex creates an index with n shards.
func NewRiderIndex(n int) *RiderIndex {
	if n < 1 {
		n = 1
	}
	idx := &RiderIndex{assign: map[string]int{}, BlockPrecision: 5}
	for i := 0; i < n; i++ {
		idx.shards = append(idx.shards, &riderShard{riders: map[string]*RiderPos{}, cells: map[string]map[string]bool{},
			cellUpdates: map[string]int{}})
	}
	for i := range idx.meta {
		idx.meta[i] = &metaStripe{m: map[string]riderMeta{}}
	}
	return idx
}

func hash32(s string) uint32 {
	h := fnv.New32a()
	h.Write([]byte(s))
	return h.Sum32()
}

// ShardFor returns the shard that owns a cell.
func (idx *RiderIndex) ShardFor(cell string) int {
	idx.mu.RLock()
	defer idx.mu.RUnlock()
	return idx.shardForLocked(cell)
}

func (idx *RiderIndex) shardForLocked(cell string) int {
	if s, ok := idx.assign[cell]; ok {
		return s
	}
	key := cell
	if idx.BlockPrecision > 0 && idx.BlockPrecision < len(cell) {
		key = cell[:idx.BlockPrecision]
	}
	return int(hash32(key) % uint32(len(idx.shards)))
}

// Shards returns the number of shards.
func (idx *RiderIndex) Shards() int { return len(idx.shards) }

// Update records a position. It returns false if the update is older than
// the last one seen for the rider (dropped).
func (idx *RiderIndex) Update(id string, p Point, seq int64, now time.Time) bool {
	st := idx.meta[hash32(id)%16]
	st.mu.Lock()
	m, known := st.m[id]
	if known && seq <= m.seq {
		st.mu.Unlock()
		idx.statMu.Lock()
		idx.Stale++
		idx.statMu.Unlock()
		return false
	}
	cell := Cell(p)
	st.m[id] = riderMeta{cell: cell, seq: seq}
	// Holding the stripe lock while touching shards keeps one rider's updates
	// in order; different riders proceed in parallel.
	idx.mu.RLock()
	newShard := idx.shardForLocked(cell)
	oldShard := -1
	if known {
		oldShard = idx.shardForLocked(m.cell)
	}
	if known && (oldShard != newShard || m.cell != cell) {
		s := idx.shards[oldShard]
		s.mu.Lock()
		delete(s.riders, id)
		delete(s.cells[m.cell], id)
		s.mu.Unlock()
	}
	s := idx.shards[newShard]
	s.mu.Lock()
	s.riders[id] = &RiderPos{ID: id, Loc: p, Cell: cell, Seq: seq, At: now}
	if s.cells[cell] == nil {
		s.cells[cell] = map[string]bool{}
	}
	s.cells[cell][id] = true
	s.Updates++
	s.cellUpdates[cell]++
	s.mu.Unlock()
	idx.mu.RUnlock()
	st.mu.Unlock()
	idx.statMu.Lock()
	idx.updates++
	idx.statMu.Unlock()
	return true
}

// Remove forgets a rider (went offline).
func (idx *RiderIndex) Remove(id string) {
	st := idx.meta[hash32(id)%16]
	st.mu.Lock()
	defer st.mu.Unlock()
	m, ok := st.m[id]
	if !ok {
		return
	}
	idx.mu.RLock()
	s := idx.shards[idx.shardForLocked(m.cell)]
	idx.mu.RUnlock()
	s.mu.Lock()
	delete(s.riders, id)
	delete(s.cells[m.cell], id)
	s.mu.Unlock()
	st.m[id] = riderMeta{cell: "", seq: m.seq} // keep the sequence: a late old update stays dropped
}

// Get returns a rider's last position.
func (idx *RiderIndex) Get(id string) (RiderPos, bool) {
	st := idx.meta[hash32(id)%16]
	st.mu.Lock()
	m, ok := st.m[id]
	st.mu.Unlock()
	if !ok || m.cell == "" {
		return RiderPos{}, false
	}
	s := idx.shards[idx.ShardFor(m.cell)]
	s.mu.RLock()
	defer s.mu.RUnlock()
	p, ok := s.riders[id]
	if !ok {
		return RiderPos{}, false
	}
	return *p, true
}

// Nearby returns riders within radiusKm of p, sorted by id, and the number
// of shards it had to read.
func (idx *RiderIndex) Nearby(p Point, radiusKm float64) ([]RiderPos, int) {
	byShard := map[int][]string{}
	idx.mu.RLock()
	for _, c := range CellsWithin(p, radiusKm) {
		s := idx.shardForLocked(c)
		byShard[s] = append(byShard[s], c)
	}
	idx.mu.RUnlock()
	var out []RiderPos
	for s, cells := range byShard {
		sh := idx.shards[s]
		sh.mu.RLock()
		for _, c := range cells {
			for id := range sh.cells[c] {
				r := sh.riders[id]
				if r != nil && DistanceKm(p, r.Loc) <= radiusKm {
					out = append(out, *r)
				}
			}
		}
		sh.mu.RUnlock()
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out, len(byShard)
}

// Clear forgets every position but keeps the sequence numbers, so late
// updates from before the clear are still dropped.
func (idx *RiderIndex) Clear() {
	for _, st := range idx.meta {
		st.mu.Lock()
		for id, m := range st.m {
			st.m[id] = riderMeta{seq: m.seq}
		}
		st.mu.Unlock()
	}
	for _, s := range idx.shards {
		s.mu.Lock()
		s.riders = map[string]*RiderPos{}
		s.cells = map[string]map[string]bool{}
		s.mu.Unlock()
	}
}

// ShardLoad returns the updates each shard took since the last reset.
func (idx *RiderIndex) ShardLoad() []int {
	out := make([]int, len(idx.shards))
	for i, s := range idx.shards {
		s.mu.RLock()
		out[i] = s.Updates
		s.mu.RUnlock()
	}
	return out
}

// ResetLoad zeroes the load counters.
func (idx *RiderIndex) ResetLoad() {
	for _, s := range idx.shards {
		s.mu.Lock()
		s.Updates = 0
		s.cellUpdates = map[string]int{}
		s.mu.Unlock()
	}
}

// Count returns the number of riders in the index.
func (idx *RiderIndex) Count() int {
	n := 0
	for _, s := range idx.shards {
		s.mu.RLock()
		n += len(s.riders)
		s.mu.RUnlock()
	}
	return n
}

// Rebalance moves the hottest cells off the most loaded shard while that
// lowers the maximum load, at most maxMoves cells. Loads are the update
// counts since the last ResetLoad. It returns the cells moved.
func (idx *RiderIndex) Rebalance(maxMoves int) []string {
	idx.mu.Lock()
	defer idx.mu.Unlock()
	load := make([]int, len(idx.shards))
	cellLoad := map[string]int{}
	for i, s := range idx.shards {
		s.mu.RLock()
		load[i] = s.Updates
		for c, n := range s.cellUpdates {
			cellLoad[c] = n
		}
		s.mu.RUnlock()
	}
	var moved []string
	for len(moved) < maxMoves {
		hi, lo := 0, 0
		for i := range load {
			if load[i] > load[hi] {
				hi = i
			}
			if load[i] < load[lo] {
				lo = i
			}
		}
		// the cell on hi whose move best evens hi and lo
		best, bestGain := "", 0
		for _, c := range sortedKeys(cellLoad) {
			if idx.shardForLocked(c) != hi {
				continue
			}
			n := cellLoad[c]
			newMax := max(load[hi]-n, load[lo]+n)
			if gain := load[hi] - newMax; gain > bestGain {
				best, bestGain = c, gain
			}
		}
		if best == "" {
			break
		}
		n := cellLoad[best]
		from, to := idx.shards[hi], idx.shards[lo]
		from.mu.Lock()
		to.mu.Lock()
		if to.cells[best] == nil {
			to.cells[best] = map[string]bool{}
		}
		for id := range from.cells[best] {
			to.riders[id] = from.riders[id]
			to.cells[best][id] = true
			delete(from.riders, id)
		}
		delete(from.cells, best)
		from.Updates -= n
		to.Updates += n
		to.cellUpdates[best] = from.cellUpdates[best]
		delete(from.cellUpdates, best)
		to.mu.Unlock()
		from.mu.Unlock()
		idx.assign[best] = lo
		load[hi] -= n
		load[lo] += n
		moved = append(moved, best)
		idx.Moves++
	}
	return moved
}
