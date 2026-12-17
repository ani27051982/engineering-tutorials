// Unit tests for leastconn.go in the load-balancing package.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"errors"
	"testing"
)

func TestLeastConnectionsPicksLeastBusy(t *testing.T) {
	bs := pool(3)
	bs[0].Acquire()
	bs[0].Acquire()
	bs[1].Acquire()
	b, err := NewLeastConnections(bs...).Pick("", nil)
	if err != nil || b.Name != "c" {
		t.Fatalf("got %v, %v; want c", b, err)
	}
}

func TestLeastConnectionsFollowsReleases(t *testing.T) {
	bs := pool(2)
	s := NewLeastConnections(bs...)
	first, _ := s.Pick("", nil)
	first.Acquire()
	second, _ := s.Pick("", nil)
	if second == first {
		t.Fatal("second request went to the busy backend")
	}
	second.Acquire()
	second.Acquire()
	first.Release()
	third, _ := s.Pick("", nil)
	if third != first {
		t.Fatalf("expected the idle backend %s, got %s", first.Name, third.Name)
	}
}

func TestLeastConnectionsSkipsDead(t *testing.T) {
	bs := pool(2)
	bs[1].Acquire()
	b, _ := NewLeastConnections(bs...).Pick("", except("a"))
	if b.Name != "b" {
		t.Fatalf("got %s", b.Name)
	}
	if _, err := NewLeastConnections(bs...).Pick("", noneAlive); !errors.Is(err, ErrNoBackend) {
		t.Fatalf("got %v", err)
	}
}
