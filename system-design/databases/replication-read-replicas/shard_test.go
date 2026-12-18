// Unit tests for shard.go: the consistent-hash ring and adding a shard of
// replication groups.
//
// Author: Animesh Kumar Dubey

package repl

import (
	"fmt"
	"testing"
	"time"
)

func TestRingIsStableAndMovesFewKeysWhenANodeIsAdded(t *testing.T) {
	r := NewRing(64, "a", "b", "c", "d")
	counts := map[string]int{}
	before := map[string]string{}
	for i := 0; i < 10000; i++ {
		k := fmt.Sprintf("key-%d", i)
		before[k] = r.Owner(k)
		counts[before[k]]++
		if r.Owner(k) != before[k] {
			t.Fatal("owner must be stable")
		}
	}
	for n, c := range counts {
		if c < 1500 || c > 3500 {
			t.Fatalf("node %s owns %d of 10,000 keys", n, c)
		}
	}
	r.Add("e")
	moved := 0
	for k, o := range before {
		if now := r.Owner(k); now != o {
			if now != "e" {
				t.Fatalf("%s moved from %s to %s, not to the new node", k, o, now)
			}
			moved++
		}
	}
	if moved < 1000 || moved > 3000 { // about 1/5
		t.Fatalf("moved %d keys", moved)
	}
	r.Remove("e")
	for k, o := range before {
		if r.Owner(k) != o {
			t.Fatal("removing the node must restore the old owners")
		}
	}
}

func TestAddShardBackfillsMovedKeysToTheNewGroupsReplicas(t *testing.T) {
	build := func(name string) *Cluster {
		specs := StandardReplicas(1)
		specs[0].ID = name + "/replica-1"
		return New(Config{Primary: NodeSpec{ID: name + "/primary", Zone: "us-east-1a", Region: "us-east-1"},
			Replicas: specs})
	}
	s := NewSharded(2, 32, build)
	keys := make([]string, 500)
	rows := map[string]string{}
	for i := range keys {
		keys[i] = fmt.Sprintf("u%03d", i)
		rows[keys[i]] = "v0"
	}
	s.Load(rows)
	for _, k := range keys[:50] {
		s.Write(k, "v1")
	}
	s.RunFor(100 * time.Millisecond)
	moved, bytes := s.AddShard("shard-2", keys)
	if moved < 100 || moved > 250 || bytes == 0 {
		t.Fatalf("moved %d keys, %d bytes", moved, bytes)
	}
	g := s.Group("shard-2")
	n := 0
	for i, k := range keys {
		if s.Owner(k) != "shard-2" {
			continue
		}
		n++
		v, ok := g.Value("shard-2/replica-1", k)
		want := "v0"
		if i < 50 {
			want = "v1"
		}
		if !ok || v.Value != want {
			t.Fatalf("%s on the new replica = %+v %v, want %s", k, v, ok, want)
		}
	}
	if n != moved || len(s.Shards()) != 3 {
		t.Fatalf("%d keys owned by shard-2, %d moved", n, moved)
	}
}
