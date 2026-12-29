// Partitioning of limiter state over several stores by hash slot, the
// Redis Cluster scheme: 16,384 slots, CRC16 of the key's hash tag, slot
// ranges owned by shards, and online rebalancing that migrates slots.
//
// Author: Animesh Kumar Dubey

package distributed

import (
	"strings"
	"sync"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
)

// Slots is the number of hash slots, as in Redis Cluster.
const Slots = 16384

// HashTag returns the part of key that decides its slot: the text inside
// the first {...} if there is a non-empty one, else the whole key. Giving
// all of a tenant's keys the tag {tenant} keeps them on one shard, so one
// atomic script can check tenant, user and endpoint limits together.
func HashTag(key string) string {
	if i := strings.IndexByte(key, '{'); i >= 0 {
		if j := strings.IndexByte(key[i+1:], '}'); j > 0 {
			return key[i+1 : i+1+j]
		}
	}
	return key
}

// crc16 is CRC-16/XMODEM (polynomial 0x1021), the checksum Redis Cluster
// uses for slots. CRC16("123456789") is 0x31C3.
func crc16(s string) uint16 {
	var crc uint16
	for i := 0; i < len(s); i++ {
		crc ^= uint16(s[i]) << 8
		for b := 0; b < 8; b++ {
			if crc&0x8000 != 0 {
				crc = crc<<1 ^ 0x1021
			} else {
				crc <<= 1
			}
		}
	}
	return crc
}

// Slot maps a key to its hash slot.
func Slot(key string) int { return int(crc16(HashTag(key))) % Slots }

// Cluster routes every call to the shard that owns the key's slot.
type Cluster struct {
	// mu guards shards and owner. A call holds it for reading until its
	// script has finished, not only for the lookup: otherwise AddShard could
	// move the slot in between, and the script would run on the old, now
	// empty shard and grant a fresh burst.
	mu     sync.RWMutex
	clock  ratelimit.Clock
	shards []*Store
	owner  [Slots]int
}

// NewCluster creates n shards owning equal contiguous slot ranges.
func NewCluster(n int, clock ratelimit.Clock) *Cluster {
	c := &Cluster{clock: clock}
	for i := 0; i < n; i++ {
		c.shards = append(c.shards, NewStore(clock))
	}
	for s := 0; s < Slots; s++ {
		c.owner[s] = s * n / Slots
	}
	return c
}

// Shards returns the shards (for load reporting).
func (c *Cluster) Shards() []*Store {
	c.mu.RLock()
	defer c.mu.RUnlock()
	return append([]*Store(nil), c.shards...)
}

// Ops returns the commands run by all shards together.
func (c *Cluster) Ops() int64 {
	var n int64
	for _, s := range c.Shards() {
		n += s.Ops()
	}
	return n
}

// ShardOf returns the index of the shard that owns key.
func (c *Cluster) ShardOf(key string) int {
	c.mu.RLock()
	defer c.mu.RUnlock()
	return c.owner[Slot(key)]
}

// store finds the shard of keys. The caller holds c.mu.
func (c *Cluster) store(keys ...string) (*Store, error) {
	slot := Slot(keys[0])
	for _, k := range keys[1:] {
		if Slot(k) != slot {
			return nil, ErrCrossSlot
		}
	}
	return c.shards[c.owner[slot]], nil
}

// AddShard adds an empty shard and moves to it an equal share of slots
// taken from every existing shard (the minimum movement: about 1/(n+1) of
// all slots), migrating the limiter state of the keys in those slots so no
// key gets a fresh quota by moving. It returns how many slots moved.
func (c *Cluster) AddShard() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	n := len(c.shards)
	fresh := NewStore(c.clock)
	c.shards = append(c.shards, fresh)
	perShard := Slots / (n + 1) / n // slots each old shard gives away
	moved := map[int]bool{}
	given := make([]int, n)
	for s := Slots - 1; s >= 0; s-- { // take from the end of each range
		o := c.owner[s]
		if o < n && given[o] < perShard {
			given[o]++
			moved[s] = true
			c.owner[s] = n
		}
	}
	for _, old := range c.shards[:n] {
		tats, counters := old.take(func(k string) bool { return moved[Slot(k)] })
		fresh.put(tats, counters)
	}
	return len(moved)
}

// IncrWindow implements Backend.
func (c *Cluster) IncrWindow(key string, limit int, window time.Duration, clientNow *time.Time) (ratelimit.Decision, error) {
	c.mu.RLock()
	defer c.mu.RUnlock()
	s, _ := c.store(key)
	return s.IncrWindow(key, limit, window, clientNow)
}

// GCRA implements Backend; every cell must share one slot.
func (c *Cluster) GCRA(cells []Cell, cost int, clientNow *time.Time) (ratelimit.Decision, int, error) {
	keys := make([]string, len(cells))
	for i, cell := range cells {
		keys[i] = cell.Key
	}
	c.mu.RLock()
	defer c.mu.RUnlock()
	s, err := c.store(keys...)
	if err != nil {
		return ratelimit.Decision{}, -1, err
	}
	return s.GCRA(cells, cost, clientNow)
}

// SyncBucket implements Backend.
func (c *Cluster) SyncBucket(cell Cell, used int, since time.Time, clientNow *time.Time) (time.Duration, error) {
	c.mu.RLock()
	defer c.mu.RUnlock()
	s, _ := c.store(cell.Key)
	return s.SyncBucket(cell, used, since, clientNow)
}
