// Unit tests for consistenthash.go in the load-balancing package.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"errors"
	"fmt"
	"testing"
)

func TestConsistentHashIsSticky(t *testing.T) {
	c := NewConsistentHash(100, pool(4)...)
	for i := 0; i < 50; i++ {
		key := fmt.Sprintf("user-%d", i)
		first, _ := c.Pick(key, nil)
		for j := 0; j < 3; j++ {
			again, _ := c.Pick(key, nil)
			if again != first {
				t.Fatalf("%s moved from %s to %s", key, first.Name, again.Name)
			}
		}
	}
}

func TestConsistentHashSpreadsKeys(t *testing.T) {
	c := NewConsistentHash(160, pool(4)...)
	counts := map[string]int{}
	for i := 0; i < 4000; i++ {
		b, _ := c.Pick(fmt.Sprintf("key-%d", i), nil)
		counts[b.Name]++
	}
	for name, n := range counts {
		// Perfect would be 1000 each; virtual nodes keep us within ~25%.
		if n < 750 || n > 1250 {
			t.Fatalf("backend %s got %d of 4000 keys: %v", name, n, counts)
		}
	}
}

func TestConsistentHashAddingANodeMovesAboutOneNth(t *testing.T) {
	bs := pool(5)
	c := NewConsistentHash(160, bs[:4]...)
	const keys = 5000
	before := make([]string, keys)
	for i := range before {
		b, _ := c.Pick(fmt.Sprintf("key-%d", i), nil)
		before[i] = b.Name
	}
	c.Add(bs[4])
	moved := 0
	for i := range before {
		b, _ := c.Pick(fmt.Sprintf("key-%d", i), nil)
		if b.Name != before[i] {
			if b.Name != "e" {
				t.Fatalf("key moved between old nodes %s -> %s", before[i], b.Name)
			}
			moved++
		}
	}
	// Ideal is 1/5 = 20%; hash mod N would move ~80%.
	if pct := moved * 100 / keys; pct < 12 || pct > 28 {
		t.Fatalf("moved %d%% of keys", pct)
	}
}

func TestConsistentHashFailsOverOnlyTheDeadNodesKeys(t *testing.T) {
	c := NewConsistentHash(100, pool(3)...)
	for i := 0; i < 300; i++ {
		key := fmt.Sprintf("k%d", i)
		owner, _ := c.Pick(key, nil)
		got, _ := c.Pick(key, except("b"))
		if owner.Name != "b" && got != owner {
			t.Fatalf("%s moved although its owner %s is alive", key, owner.Name)
		}
		if got.Name == "b" {
			t.Fatal("picked a dead backend")
		}
	}
}

func TestConsistentHashRemoveAndEmpty(t *testing.T) {
	c := NewConsistentHash(10, pool(2)...)
	c.Remove("a")
	c.Remove("missing") // no-op
	b, _ := c.Pick("anything", nil)
	if b.Name != "b" {
		t.Fatalf("got %s", b.Name)
	}
	c.Remove("b")
	if _, err := c.Pick("x", nil); !errors.Is(err, ErrNoBackend) {
		t.Fatalf("got %v", err)
	}
	c.Add(NewBackend("z", 1))
	c.Add(NewBackend("z", 1)) // duplicate is ignored
	if len(c.ring) != 10 {
		t.Fatalf("ring has %d points, want 10", len(c.ring))
	}
}
