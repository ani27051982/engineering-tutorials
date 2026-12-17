// Unit tests for mercator.go: priority through the front queues,
// politeness through the back queues and the heap, and host hand-off.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"fmt"
	"testing"
	"time"
)

func mitem(host string, n, prio int) Item {
	return Item{URL: fmt.Sprintf("http://%s/%d", host, n), Host: host, Priority: prio}
}

// drain pops everything, each fetch taking no time, every host waiting delay.
func drain(f *MercatorFrontier, delay time.Duration) (order []string, at []time.Duration) {
	now := t0
	for f.Len() > 0 {
		it, ok := f.Pop(now)
		if !ok {
			next, ok := f.NextReady()
			if !ok {
				break
			}
			now = next
			continue
		}
		order = append(order, it.URL)
		at = append(at, now.Sub(t0))
		f.Done(it.Host, now.Add(delay))
	}
	return order, at
}

func TestFrontQueuesFavourPriorityWithoutStarving(t *testing.T) {
	f := NewMercatorFrontier(MercatorConfig{Priorities: 2, Weights: []int{3, 1}, BackQueues: 100})
	for i := 0; i < 8; i++ {
		f.Push(mitem(fmt.Sprintf("low%d.test", i), 0, 1))
		f.Push(mitem(fmt.Sprintf("high%d.test", i), 0, 0))
	}
	order, _ := drain(f, time.Second)
	// One host each, all ready at once: the order is the router's, 3 high per low.
	want := []string{"high0", "high1", "low0", "high2", "high3", "high4", "low1", "high5"}
	for i, w := range want {
		if order[i] != "http://"+w+".test/0" {
			t.Fatalf("position %d: %s, want %s (order %v)", i, order[i], w, order[:8])
		}
	}
	if len(order) != 16 {
		t.Fatalf("fetched %d", len(order))
	}
}

func TestBackQueuesKeepOneHostPolite(t *testing.T) {
	f := NewMercatorFrontier(MercatorConfig{BackQueues: 4})
	for i := 0; i < 5; i++ {
		f.Push(mitem("a.test", i, 0))
		f.Push(mitem("b.test", i, 0))
	}
	order, at := drain(f, 2*time.Second)
	last := map[string]time.Duration{}
	for i, u := range order {
		h := HostOf(u)
		if prev, ok := last[h]; ok && at[i]-prev < 2*time.Second {
			t.Fatalf("%s fetched %v after the previous one", h, at[i]-prev)
		}
		last[h] = at[i]
	}
	if at[len(at)-1] != 8*time.Second {
		t.Fatalf("two hosts in parallel should end at 8 s, ended at %v", at[len(at)-1])
	}
}

func TestOnlyBackQueuesHostsAreActive(t *testing.T) {
	f := NewMercatorFrontier(MercatorConfig{BackQueues: 2})
	for i := 0; i < 5; i++ {
		f.Push(mitem(fmt.Sprintf("h%d.test", i), 0, 0))
	}
	f.Pop(t0)
	if f.BackQueueCount() != 2 {
		t.Fatalf("back queues %d", f.BackQueueCount())
	}
}

func TestEmptiedBackQueueKeepsTheHostsDelay(t *testing.T) {
	f := NewMercatorFrontier(MercatorConfig{})
	f.Push(mitem("a.test", 1, 0))
	it, _ := f.Pop(t0)
	f.Done(it.Host, t0.Add(10*time.Second)) // the back queue is now empty and freed
	f.Push(mitem("a.test", 2, 0))
	if _, ok := f.Pop(t0.Add(time.Second)); ok {
		t.Fatal("a.test fetched 1 s after the last fetch; its delay is 10 s")
	}
	if _, ok := f.Pop(t0.Add(10 * time.Second)); !ok {
		t.Fatal("a.test should be ready after 10 s")
	}
}

func TestTakeHostRefusesWhileBusyAndKeepsTheDelay(t *testing.T) {
	f := NewMercatorFrontier(MercatorConfig{})
	for i := 0; i < 3; i++ {
		f.Push(mitem("a.test", i, i))
		f.Push(mitem("b.test", i, 0))
	}
	it, _ := f.Pop(t0)
	if _, _, ok := f.TakeHost(it.Host); ok {
		t.Fatal("a busy host must not move")
	}
	f.Done(it.Host, t0.Add(5*time.Second))
	items, next, ok := f.TakeHost(it.Host)
	if !ok || len(items) != 2 || !next.Equal(t0.Add(5*time.Second)) {
		t.Fatalf("take: %v %v %v", items, next, ok)
	}
	if f.Len() != 3 {
		t.Fatalf("left %d", f.Len())
	}
	g := NewMercatorFrontier(MercatorConfig{})
	g.GiveHost(it.Host, items, next)
	if _, ok := g.Pop(t0.Add(time.Second)); ok {
		t.Fatal("the new owner ignored the host's delay")
	}
	if got, ok := g.Pop(t0.Add(5 * time.Second)); !ok || got.Host != it.Host {
		t.Fatal("the new owner should fetch after the delay")
	}
}
