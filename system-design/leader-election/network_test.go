// Unit tests for network.go in the leader-election package.
//
// Author: Animesh Kumar Dubey

package election

import (
	"math/rand/v2"
	"testing"
)

func TestNetworkDeliversAfterDelayInSendOrder(t *testing.T) {
	n := NewNetwork(NetConfig{MinDelay: 2, MaxDelay: 2}, rand.New(rand.NewPCG(1, 0)))
	n.Send(1, 2, "first", 0)
	n.Send(1, 2, "second", 0)
	if got := n.Deliver(1); len(got) != 0 {
		t.Fatalf("delivered early: %v", got)
	}
	got := n.Deliver(2)
	if len(got) != 2 || got[0].Payload != "first" || got[1].Payload != "second" {
		t.Fatalf("got %+v", got)
	}
	if s := n.Stats(); s.Sent != 2 || s.Delivered != 2 || n.InFlight() != 0 {
		t.Fatalf("stats %+v", s)
	}
}

func TestNetworkClampsDelays(t *testing.T) {
	n := NewNetwork(NetConfig{MinDelay: 0, MaxDelay: -5}, rand.New(rand.NewPCG(1, 0)))
	n.Send(1, 2, "x", 10)
	if got := n.Deliver(10); len(got) != 0 {
		t.Fatal("a message must never arrive in the tick it was sent")
	}
	if got := n.Deliver(11); len(got) != 1 {
		t.Fatalf("got %v", got)
	}
}

func TestNetworkPartitionBlocksBothWaysAndInFlight(t *testing.T) {
	n := NewNetwork(NetConfig{MinDelay: 3, MaxDelay: 3}, rand.New(rand.NewPCG(1, 0)))
	n.Send(1, 3, "in flight", 0)
	n.Partition([]int{1, 2})
	if n.Connected(1, 3) || n.Connected(3, 1) || !n.Connected(1, 2) || !n.Connected(3, 4) {
		t.Fatal("wrong connectivity")
	}
	n.Send(3, 1, "blocked", 0)
	if got := n.Deliver(10); len(got) != 0 {
		t.Fatalf("crossed the partition: %v", got)
	}
	if s := n.Stats(); s.Blocked != 2 {
		t.Fatalf("blocked = %d, want 2 (one at send, one in flight)", s.Blocked)
	}
	n.Heal()
	n.Send(3, 1, "after heal", 10)
	if got := n.Deliver(13); len(got) != 1 {
		t.Fatalf("not delivered after heal: %v", got)
	}
}

func TestNetworkDropsAboutTheConfiguredShare(t *testing.T) {
	n := NewNetwork(NetConfig{MinDelay: 1, MaxDelay: 1, DropPermille: 250}, rand.New(rand.NewPCG(7, 0)))
	for i := 0; i < 4000; i++ {
		n.Send(1, 2, i, 0)
	}
	s := n.Stats()
	if s.Dropped < 850 || s.Dropped > 1150 {
		t.Fatalf("dropped %d of 4000 at 25%%", s.Dropped)
	}
	if len(n.Deliver(1))+s.Dropped != 4000 {
		t.Fatal("every message is either dropped or delivered")
	}
}

func TestNetworkSameSeedSameLosses(t *testing.T) {
	run := func() NetStats {
		n := NewNetwork(NetConfig{MinDelay: 1, MaxDelay: 5, DropPermille: 300}, rand.New(rand.NewPCG(42, 0)))
		for i := 0; i < 100; i++ {
			n.Send(1, 2, i, i)
		}
		n.Deliver(200)
		return n.Stats()
	}
	if a, b := run(), run(); a != b {
		t.Fatalf("%+v vs %+v", a, b)
	}
}
