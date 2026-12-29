// Tests for the group index at every version, against one built from scratch.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"fmt"
	"math/rand/v2"
	"testing"
	"time"
)

// indexed is a main store with one replica and one index.
func indexed(t *testing.T) (*Main, *Region, *ManualClock) {
	m, clock := newMain(time.Hour)
	r := NewRegion("eu", m, 1, 0, 0)
	r.Pump()
	return m, r, clock
}

func contains(t *testing.T, x *Index, v Version, user, group string) (hit, known bool) {
	t.Helper()
	hit, _, _, known = x.Contains(v, obj(t, user), []Subject{set(t, group)})
	return hit, known
}

func TestIndexKnowsNestedGroupsAtEveryVersion(t *testing.T) {
	m, r, _ := indexed(t)
	mustWrite(t, m, adds("group:a#member@group:b#member", "group:b#member@group:c#member", "group:c#member@user:bob")) // 1
	mustWrite(t, m, adds("group:a#member@group:c#member"))                                                             // 2: a second path
	mustWrite(t, m, removes("group:b#member@group:c#member"))                                                          // 3: the first path ends
	mustWrite(t, m, removes("group:a#member@group:c#member"))                                                          // 4: and the second
	mustWrite(t, m, removes("group:c#member@user:bob"))                                                                // 5
	if hit, known := contains(t, r.Index, 1, "user:bob", "group:a#member"); hit || known {
		t.Error("the index has not seen version 1 yet")
	}
	r.Pump()
	for v, want := range map[Version][2]bool{0: {false, false}, 1: {true, true}, 2: {true, true}, 3: {true, false}, 4: {false, false}, 5: {false, false}} {
		a, _ := contains(t, r.Index, v, "user:bob", "group:a#member")
		b, known := contains(t, r.Index, v, "user:bob", "group:b#member")
		if !known || a != want[0] || b != want[1] {
			t.Errorf("version %d: in a %v, in b %v", v, a, b)
		}
	}
	if _, known := contains(t, r.Index, 6, "user:bob", "group:a#member"); known {
		t.Error("it answers for a version it does not have")
	}
	hit, group, via, _ := r.Index.Contains(2, obj(t, "user:bob"), []Subject{set(t, "group:z#member"), set(t, "group:c#member")})
	if !hit || group != via || via.ID != "c" {
		t.Errorf("found %v through %v", group, via)
	}
	st := r.Index.Stats()
	if st.Applied != 5 || st.Direct != 0 || st.Nested != 1 || st.Rebuilds != 1 {
		t.Errorf("%+v", st)
	}
}

func TestGroupsThatContainEachOther(t *testing.T) {
	m, r, _ := indexed(t)
	mustWrite(t, m, adds("group:a#member@group:b#member", "group:b#member@group:a#member", "group:b#member@user:bob", "group:c#member@group:c#member"))
	r.Pump()
	for _, g := range []string{"group:a#member", "group:b#member"} {
		if hit, _ := contains(t, r.Index, 1, "user:bob", g); !hit {
			t.Errorf("bob is in %s", g)
		}
	}
	mustWrite(t, m, removes("group:a#member@group:b#member"))
	r.Pump()
	if hit, _ := contains(t, r.Index, 2, "user:bob", "group:a#member"); hit {
		t.Error("bob is still in group a")
	}
}

func TestStoppedIndexSaysThatItIsBehind(t *testing.T) {
	m, r, _ := indexed(t)
	mustWrite(t, m, adds("group:a#member@user:bob"))
	r.Pump()
	r.Index.Stop()
	mustWrite(t, m, removes("group:a#member@user:bob"))
	r.Pump()
	if _, known := contains(t, r.Index, 2, "user:bob", "group:a#member"); known {
		t.Error("it answered for a version it has not seen")
	}
	r.Index.Start()
	m.TrimLog(2) // what it missed is no longer in the log
	r.Pump()
	if hit, known := contains(t, r.Index, 2, "user:bob", "group:a#member"); hit || !known || r.Index.Stats().Rebuilds != 2 {
		t.Errorf("hit %v, known %v, %d rebuilds", hit, known, r.Index.Stats().Rebuilds)
	}
	if _, known := contains(t, r.Index, 1, "user:bob", "group:a#member"); known {
		t.Error("a rebuilt index knows nothing about older versions")
	}
	m.SetFault(FaultDown)
	mustPump := r.Index.Stats()
	r.Index.Pump(m, r.Replicas[0])
	if r.Index.Stats() != mustPump {
		t.Error("the index moved without a log")
	}
}

func TestIndexForgetsOldVersions(t *testing.T) {
	m, clock := newMain(10 * time.Second)
	r := NewRegion("eu", m, 1, 0, 0)
	r.Pump()
	mustWrite(t, m, adds("group:a#member@user:bob", "group:a#member@group:b#member", "group:c#member@user:ann"))
	mustWrite(t, m, removes("group:a#member@user:bob", "group:a#member@group:b#member"))
	r.Pump()
	clock.Advance(11 * time.Second)
	m.Clean()
	r.Pump()
	if len(r.Index.direct) != 1 || len(r.Index.nested) != 0 {
		t.Errorf("%d users and %d groups left", len(r.Index.direct), len(r.Index.nested))
	}
	if _, known := contains(t, r.Index, 1, "user:bob", "group:a#member"); known {
		t.Error("version 1 is over")
	}
	if hit, known := contains(t, r.Index, 2, "user:ann", "group:c#member"); !hit || !known {
		t.Error("ann is still in group c")
	}
}

// Random joins and leaves, and after each the whole index is compared with
// one that was built from nothing.
func TestIndexEqualsOneBuiltFromScratch(t *testing.T) {
	r := rand.New(rand.NewPCG(1, 2))
	m, region, _ := indexed(t)
	there := map[string]bool{}
	for step := 0; step < 600; step++ {
		s := fmt.Sprintf("group:%d#member@group:%d#member", r.IntN(8), r.IntN(8))
		if r.IntN(3) == 0 {
			s = fmt.Sprintf("group:%d#member@user:%d", r.IntN(8), r.IntN(5))
		}
		c := adds(s)
		c[0].Add = !there[s]
		there[s] = !there[s]
		mustWrite(t, m, c)
		region.Pump()
		fresh := NewIndex(m.schema, m.clock)
		fresh.Pump(m, region.Replicas[0])
		for u := 0; u < 5; u++ {
			for g := 0; g < 8; g++ {
				user, group := fmt.Sprintf("user:%d", u), fmt.Sprintf("group:%d#member", g)
				a, _ := contains(t, region.Index, m.tuples.Head(), user, group)
				b, _ := contains(t, fresh, m.tuples.Head(), user, group)
				if a != b {
					t.Fatalf("step %d (%s): %s in %s: %v, from scratch %v", step, s, user, group, a, b)
				}
			}
		}
	}
}

func TestIndexLooksThroughTheSmallerSide(t *testing.T) {
	m, r, _ := indexed(t)
	var many []string
	for i := 0; i < 20; i++ {
		many = append(many, fmt.Sprintf("group:big#member@group:%02d#member", i))
	}
	mustWrite(t, m, adds(append(many, "group:07#member@user:bob", "group:03#member@user:bob", // bob: 2 groups, big: 20
		"group:small#member@group:07#member")...)) // small: 1 group
	r.Pump()
	for _, g := range []string{"group:big#member", "group:small#member"} {
		hit, _, via, _ := r.Index.Contains(1, obj(t, "user:bob"), []Subject{set(t, g)})
		if want := map[string]string{"group:big#member": "03", "group:small#member": "07"}[g]; !hit || via.ID != want {
			t.Errorf("%s: %v through %v", g, hit, via)
		}
	}
}

// Bug: replica 0 was down when the log was lost. The index was built from
// its old state again at every pump and never caught up, although the other
// replica was there and up to date.
func TestIndexStartsAgainFromTheReplicaThatIsAhead(t *testing.T) {
	m, _ := newMain(time.Hour)
	r := NewRegion("eu", m, 2, 0, 0)
	mustWrite(t, m, adds("group:a#member@user:bob"))
	r.Pump()
	r.Index.Stop()
	r.Replicas[0].SetFault(FaultDown)
	mustWrite(t, m, removes("group:a#member@user:bob"))
	m.TrimLog(2)
	r.Index.Start()
	for i := 0; i < 5; i++ {
		r.Pump()
	}
	if hit, known := contains(t, r.Index, 2, "user:bob", "group:a#member"); hit || !known || r.Index.Stats().Rebuilds != 2 {
		t.Errorf("hit %v, known %v, %d rebuilds", hit, known, r.Index.Stats().Rebuilds)
	}
	// If no replica is ahead, a new start would bring nothing: it waits.
	r.Replicas[1].SetFault(FaultDown)
	mustWrite(t, m, adds("group:a#member@user:bob"))
	m.TrimLog(3)
	r.Pump()
	if st := r.Index.Stats(); st.Rebuilds != 2 || st.Applied != 2 {
		t.Errorf("%+v", st)
	}
	r.Replicas[1].SetFault(FaultNone)
	r.Pump()
	if hit, _ := contains(t, r.Index, 3, "user:bob", "group:a#member"); !hit || r.Index.Stats().Rebuilds != 3 {
		t.Errorf("hit %v, %+v", hit, r.Index.Stats())
	}
}

// Groups come and go; what is left of them must not pile up.
func TestIndexKeepsNothingOfGroupsThatAreGone(t *testing.T) {
	m, clock := newMain(10 * time.Second)
	r := NewRegion("eu", m, 1, 0, 0)
	for i := 0; i < 50; i++ {
		s := []string{fmt.Sprintf("group:%d#member@group:x%d#member", i, i), fmt.Sprintf("group:x%d#member@user:%d", i, i)}
		mustWrite(t, m, adds(s...))
		r.Pump()
		mustWrite(t, m, removes(s...))
	}
	r.Pump()
	clock.Advance(11 * time.Second)
	m.Clean()
	r.Pump()
	if x := r.Index; len(x.direct)+len(x.nested)+len(x.children)+len(x.parents)+len(x.over) != 0 {
		t.Errorf("%d users, %d groups, %d and %d links, %d notes left", len(x.direct), len(x.nested), len(x.children), len(x.parents), len(x.over))
	}
}
