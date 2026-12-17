// Unit tests for roundrobin.go in the load-balancing package.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"errors"
	"testing"
)

func TestRoundRobinRotates(t *testing.T) {
	got := picks(t, NewRoundRobin(pool(3)...), 7, "", nil)
	want := []string{"a", "b", "c", "a", "b", "c", "a"}
	if !equal(got, want) {
		t.Fatalf("got %v want %v", got, want)
	}
}

func TestRoundRobinSkipsDeadBackends(t *testing.T) {
	got := picks(t, NewRoundRobin(pool(3)...), 4, "", except("b"))
	want := []string{"a", "c", "a", "c"}
	if !equal(got, want) {
		t.Fatalf("got %v want %v", got, want)
	}
}

func TestRoundRobinNoBackends(t *testing.T) {
	if _, err := NewRoundRobin().Pick("", nil); !errors.Is(err, ErrNoBackend) {
		t.Fatalf("empty pool: got %v", err)
	}
	if _, err := NewRoundRobin(pool(2)...).Pick("", noneAlive); !errors.Is(err, ErrNoBackend) {
		t.Fatalf("all dead: got %v", err)
	}
}
