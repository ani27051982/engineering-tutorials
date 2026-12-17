// Unit tests for bully.go in the leader-election package.
//
// Author: Animesh Kumar Dubey

package election

import "testing"

func TestBullyHighestIDLeadsAtStart(t *testing.T) {
	if l := NewBully(3, 1, 5, 2, 5).Leader(); l != 5 {
		t.Fatalf("leader %d", l)
	}
	if l := NewBully().Leader(); l != 0 {
		t.Fatalf("empty cluster leader %d", l)
	}
}

func TestBullyHighestLiveNodeWinsWhoeverStarts(t *testing.T) {
	for starter := 1; starter <= 4; starter++ {
		b := NewBully(1, 2, 3, 4, 5)
		b.Fail(5)
		if r := b.Elect(starter); r.Leader != 4 || b.Leader() != 4 {
			t.Fatalf("starter %d: leader %d", starter, r.Leader)
		}
	}
}

func TestBullyMessagesFromNodeTwo(t *testing.T) {
	b := NewBully(1, 2, 3, 4, 5)
	b.Fail(5)
	r := b.Elect(2)
	count := map[BullyKind]int{}
	undelivered := 0
	for _, m := range r.Messages {
		count[m.Kind]++
		if !m.Delivered {
			undelivered++
		}
	}
	// 2 asks 3,4,5; 3 asks 4,5; 4 asks 5: six ELECTIONs, three to dead 5.
	// Live higher nodes answer: 3 and 4 answer 2, 4 answers 3.
	// 4 announces to 1,2,3,5.
	if count[Election] != 6 || count[Answer] != 3 || count[Coordinator] != 4 || undelivered != 4 {
		t.Fatalf("counts %v undelivered %d", count, undelivered)
	}
	if r.Timeouts != 1 {
		t.Fatalf("timeouts %d", r.Timeouts)
	}
}

func TestBullyLowestNodeAloneElectsItself(t *testing.T) {
	b := NewBully(1, 2, 3)
	b.Fail(2)
	b.Fail(3)
	r := b.Elect(1)
	if r.Leader != 1 || r.Timeouts != 1 {
		t.Fatalf("%+v", r)
	}
}

func TestBullyDeadStarterDoesNothing(t *testing.T) {
	b := NewBully(1, 2, 3)
	b.Fail(1)
	if r := b.Elect(1); r.Leader != 0 || len(r.Messages) != 0 {
		t.Fatalf("%+v", r)
	}
	if b.Leader() != 3 {
		t.Fatal("a failed election attempt must not change the leader")
	}
}

func TestBullyRecoveringHighestNodeTakesOver(t *testing.T) {
	b := NewBully(1, 2, 3)
	b.Fail(3)
	b.Elect(1)
	if b.Leader() != 2 {
		t.Fatalf("leader %d", b.Leader())
	}
	if r := b.Recover(3); r.Leader != 3 || !b.Alive(3) {
		t.Fatalf("%+v", r)
	}
}

func TestBullyPartitionElectsTwoLeaders(t *testing.T) {
	b := NewBully(1, 2, 3, 4, 5)
	left := b.ElectWithin(1, []int{1, 2, 3})
	right := b.ElectWithin(4, []int{4, 5})
	if left.Leader != 3 || right.Leader != 5 {
		t.Fatalf("left %d right %d", left.Leader, right.Leader)
	}
	if b.Leader() != 5 {
		t.Fatal("ElectWithin must not change the cluster's recorded leader")
	}
}
