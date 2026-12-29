// Unit tests for cluster.go: hash slots, hash tags, routing, rebalancing.
//
// Author: Animesh Kumar Dubey

package distributed

import (
	"errors"
	"strconv"
	"testing"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
)

func TestCRC16MatchesRedisCluster(t *testing.T) {
	if got := crc16("123456789"); got != 0x31C3 {
		t.Fatalf("crc16 = %#x, want 0x31c3 (the Redis Cluster spec's check value)", got)
	}
	if got := Slot("123456789"); got != 12739 {
		t.Fatalf("slot %d", got)
	}
}

func TestHashTags(t *testing.T) {
	cases := map[string]string{
		"rl:{acme}:tenant": "acme", "rl:{acme}:user:7": "acme", "plain": "plain",
		"rl:{}:x": "rl:{}:x", "a{b}{c}": "b", "a{b": "a{b",
	}
	for key, want := range cases {
		if got := HashTag(key); got != want {
			t.Fatalf("HashTag(%q) = %q, want %q", key, got, want)
		}
	}
	tk, uk, ek := Keys("acme", "u1", "/search")
	if Slot(tk) != Slot(uk) || Slot(uk) != Slot(ek) {
		t.Fatal("a tenant's keys are on different slots")
	}
}

func TestClusterRejectsCrossSlotScripts(t *testing.T) {
	c := NewCluster(4, ratelimit.NewFakeClock(t0))
	_, _, err := c.GCRA([]Cell{{Key: "rl:{a}:tenant", Policy: perSecond(1)}, {Key: "rl:{b}:tenant", Policy: perSecond(1)}}, 1, nil)
	if !errors.Is(err, ErrCrossSlot) {
		t.Fatalf("err = %v, want CROSSSLOT", err)
	}
}

func TestClusterSpreadsTenantsOverShards(t *testing.T) {
	c := NewCluster(4, ratelimit.NewFakeClock(t0))
	count := make([]int, 4)
	for i := 0; i < 4000; i++ {
		count[c.ShardOf("rl:{t"+strconv.Itoa(i)+"}:tenant")]++
	}
	for i, n := range count {
		if n < 850 || n > 1150 {
			t.Fatalf("shard %d owns %d of 4000 tenants: %v", i, n, count)
		}
	}
}

// Adding a fifth shard moves a fifth of the slots and carries the moved
// keys' state with them, so no tenant gets a fresh burst by moving.
func TestAddShardMovesAFifthAndMigratesState(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	c := NewCluster(4, clk)
	keys := make([]string, 500)
	before := make([]int, len(keys))
	for i := range keys {
		keys[i] = "rl:{t" + strconv.Itoa(i) + "}:tenant"
		for j := 0; j < 3; j++ { // spend the whole burst of 3
			c.GCRA([]Cell{{Key: keys[i], Policy: perSecond(3)}}, 1, nil)
		}
		before[i] = c.ShardOf(keys[i])
	}
	moved := c.AddShard()
	if moved != Slots/5/4*4 {
		t.Fatalf("moved %d slots", moved)
	}
	movedKeys := 0
	for i, k := range keys {
		if after := c.ShardOf(k); after != before[i] {
			if after != 4 {
				t.Fatalf("key moved between old shards")
			}
			movedKeys++
		}
		if d, _, _ := c.GCRA([]Cell{{Key: k, Policy: perSecond(3)}}, 1, nil); d.Allowed {
			t.Fatalf("key %s got a fresh burst after the move", k)
		}
	}
	if movedKeys < 70 || movedKeys > 130 {
		t.Fatalf("%d of 500 keys moved, want about 100", movedKeys)
	}
	clk.Advance(time.Second)
	if d, _, _ := c.GCRA([]Cell{{Key: keys[0], Policy: perSecond(3)}}, 1, nil); !d.Allowed {
		t.Fatal("refill lost after the move")
	}
}

// The window number is part of a counter's name in the store, but it must not
// change the slot: without a hash tag, 291 of 1,000 keys used to get a fresh
// quota when a shard was added.
func TestAddShardMovesWindowCountersOfKeysWithoutAHashTag(t *testing.T) {
	c := NewCluster(4, ratelimit.NewFakeClock(t0))
	for i := 0; i < 1000; i++ {
		c.IncrWindow("rl:t"+strconv.Itoa(i), 1, time.Minute, nil)
	}
	c.AddShard()
	for i := 0; i < 1000; i++ {
		if d, _ := c.IncrWindow("rl:t"+strconv.Itoa(i), 1, time.Minute, nil); d.Allowed {
			t.Fatalf("key %d got a fresh quota after the move", i)
		}
	}
}

// clockHook runs fn whenever a script reads the store's time.
type clockHook struct{ fn func() }

func (c clockHook) Now() time.Time { c.fn(); return t0 }

// The shard used to be looked up first and called later, so AddShard could
// move the slot in between and the script ran on the old, empty shard.
func TestAddShardWaitsForRunningScripts(t *testing.T) {
	var c *Cluster
	scripts := 0
	hook := clockHook{func() {
		if c.mu.TryLock() {
			c.mu.Unlock()
			t.Error("slots could move while a script was running")
		}
		scripts++
	}}
	c = NewCluster(4, hook)
	cell := Cell{Key: "rl:{a}:tenant", Policy: perSecond(1)}
	c.GCRA([]Cell{cell}, 1, nil)
	c.IncrWindow("k", 1, time.Second, nil)
	c.SyncBucket(cell, 1, t0, nil)
	if scripts < 3 {
		t.Fatalf("the hook ran %d times", scripts)
	}
}
