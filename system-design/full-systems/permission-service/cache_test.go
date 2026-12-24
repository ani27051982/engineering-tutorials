// Tests for the answer cache: versions, bounds, and the unsafe mode with a lifetime.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"testing"
	"time"
)

func answer(v Version, yes bool) Answer {
	return Answer{Allowed: yes, Snap: Snapshot{Version: v, AsOf: Epoch}}
}

func TestAnswersBelongToOneVersion(t *testing.T) {
	c := NewAnswerCache(NewManualClock(Epoch), 10)
	q := question("doc:x#viewer@user:bob")
	c.Put(q, answer(5, true))
	c.Put(q, answer(7, false))
	c.Put(q, answer(6, true)) // arrives late, sorts in
	c.Put(q, answer(6, true))
	for v, want := range map[Version]bool{5: true, 6: true, 7: false} {
		if a, ok := c.Get(q, v); !ok || a.Allowed != want {
			t.Errorf("version %d: %v %v", v, a.Allowed, ok)
		}
	}
	if _, ok := c.Get(q, 8); ok {
		t.Error("an answer for a version nobody asked about")
	}
	if a, ok := c.Newest(q, 6); !ok || a.Snap.Version != 7 {
		t.Errorf("newest from 6 on: %d %v", a.Snap.Version, ok)
	}
	if _, ok := c.Newest(q, 8); ok {
		t.Error("nothing here is as new as version 8")
	}
	if _, ok := c.Newest(question("doc:x#viewer@user:ann"), 0); ok {
		t.Error("nobody asked about ann")
	}
}

func TestCacheIsBounded(t *testing.T) {
	c := NewAnswerCache(NewManualClock(Epoch), 2)
	a, b, d := question("doc:a#viewer@user:x"), question("doc:b#viewer@user:x"), question("doc:d#viewer@user:x")
	for v := Version(1); v <= 9; v++ {
		c.Put(a, answer(v, true))
	}
	if _, ok := c.Get(a, 5); ok {
		t.Error("the oldest versions of an answer are dropped")
	}
	c.Put(b, answer(1, true))
	c.Get(a, 9) // a was used last, so b goes
	c.Put(d, answer(1, true))
	if _, ok := c.Get(b, 1); ok || c.Len() != 2 {
		t.Errorf("%d questions, b there: %v", c.Len(), ok)
	}
	if _, ok := c.Get(a, 9); !ok {
		t.Error("a is gone")
	}
}

func TestCacheWithALifetimeIgnoresVersions(t *testing.T) {
	clock := NewManualClock(Epoch)
	c := NewAnswerCache(clock, 10)
	c.IgnoreVersion = time.Minute
	q := question("doc:x#viewer@user:bob")
	c.Put(q, answer(1, true))
	if _, ok := c.Get(q, 99); !ok {
		t.Error("the bug does not show")
	}
	clock.Advance(time.Minute)
	if _, ok := c.Get(q, 99); ok {
		t.Error("the lifetime is over")
	}
}
