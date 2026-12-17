// Unit tests for frontier.go in the web-crawler package.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"testing"
	"time"
)

var t0 = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

func item(host, path string) Item { return Item{URL: "http://" + host + path, Host: host} }

func TestFrontierOneRequestPerHostAndDelay(t *testing.T) {
	clk := NewFakeClock(t0)
	f := NewFrontier(clk, time.Second)
	f.Push(item("a", "/1"))
	f.Push(item("a", "/2"))
	it, ok := f.Pop()
	if !ok || it.URL != "http://a/1" {
		t.Fatal(it, ok)
	}
	if _, ok := f.Pop(); ok {
		t.Fatal("host a is busy: a second request must wait")
	}
	if _, ok := f.NextReady(); ok {
		t.Fatal("the only non-empty host is busy: waiting does not help")
	}
	f.Done("a")
	if _, ok := f.Pop(); ok {
		t.Fatal("inside the crawl delay")
	}
	if w, ok := f.NextReady(); !ok || w != time.Second {
		t.Fatal(w, ok)
	}
	clk.Advance(999 * time.Millisecond)
	if _, ok := f.Pop(); ok {
		t.Fatal("1 ms early")
	}
	clk.Advance(time.Millisecond)
	if it, ok := f.Pop(); !ok || it.URL != "http://a/2" {
		t.Fatal(it, ok)
	}
	if f.Len() != 0 || f.Hosts() != 1 {
		t.Fatal(f.Len(), f.Hosts())
	}
}

func TestFrontierInterleavesHosts(t *testing.T) {
	clk := NewFakeClock(t0)
	f := NewFrontier(clk, time.Second)
	for _, p := range []string{"/1", "/2", "/3"} {
		f.Push(item("big", p))
	}
	f.Push(item("small", "/1"))
	var got []string
	for f.Len() > 0 {
		for {
			it, ok := f.Pop()
			if !ok {
				break
			}
			got = append(got, it.URL)
			f.Done(it.Host)
		}
		w, _ := f.NextReady()
		clk.Advance(w)
	}
	want := []string{"http://big/1", "http://small/1", "http://big/2", "http://big/3"}
	if len(got) != 4 {
		t.Fatal(got)
	}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("got %v want %v", got, want)
		}
	}
	if clk.Now().Sub(t0) != 2*time.Second {
		t.Fatalf("elapsed %v", clk.Now().Sub(t0))
	}
}

func TestFrontierPerHostDelay(t *testing.T) {
	clk := NewFakeClock(t0)
	f := NewFrontier(clk, time.Second)
	f.SetDelay("slow", 5*time.Second)
	if f.Delay("slow") != 5*time.Second || f.Delay("other") != time.Second {
		t.Fatal("delays")
	}
	f.Push(item("slow", "/1"))
	f.Push(item("slow", "/2"))
	it, _ := f.Pop()
	f.Done(it.Host)
	if w, _ := f.NextReady(); w != 5*time.Second {
		t.Fatal(w)
	}
}

func TestFrontierDelayStartsWhenFetchEnds(t *testing.T) {
	clk := NewFakeClock(t0)
	f := NewFrontier(clk, time.Second)
	f.Push(item("a", "/1"))
	f.Push(item("a", "/2"))
	f.Pop()
	clk.Advance(3 * time.Second) // a slow response
	f.Done("a")
	if _, ok := f.Pop(); ok {
		t.Fatal("the delay counts from the end of the slow fetch")
	}
}

func TestFrontierEmpty(t *testing.T) {
	f := NewFrontier(NewFakeClock(t0), time.Second)
	if _, ok := f.Pop(); ok {
		t.Fatal("pop from empty")
	}
	if _, ok := f.NextReady(); ok {
		t.Fatal("next ready on empty")
	}
}

func TestFakeClock(t *testing.T) {
	c := NewFakeClock(t0)
	c.Sleep(2 * time.Second)
	c.Advance(-time.Second)
	if c.Now() != t0.Add(time.Second) {
		t.Fatal(c.Now())
	}
	if (SystemClock{}).Now().IsZero() {
		t.Fatal("system clock")
	}
	SystemClock{}.Sleep(0)
}
