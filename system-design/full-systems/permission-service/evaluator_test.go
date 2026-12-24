// Tests for the evaluator: rules, circles, limits, errors, one version per check.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"fmt"
	"strings"
	"testing"
	"time"
)

// failingBackend fails the n-th read (1 is the first).
type failingBackend struct {
	Backend
	n int
}

func (f *failingBackend) Read(ctx context.Context, v Version, qs []Query) ([]Result, error) {
	if f.n--; f.n == 0 {
		return nil, ErrStoreDown
	}
	return f.Backend.Read(ctx, v, qs)
}

func evaluator(schema string, cache *AnswerCache, tuples ...string) (*Evaluator, *Tuples) {
	s := NewTuples()
	s.Apply(1, adds(tuples...))
	return NewEvaluator(MustSchema(schema), s, nil, cache, DefaultLimits()), s
}

func ask(t *testing.T, e *Evaluator, v Version, q string) (Answer, Work) {
	t.Helper()
	a, w, err := e.Check(ctx0, Snapshot{Version: v}, question(q))
	if err != nil {
		t.Fatal(err)
	}
	return a, w
}

func TestRules(t *testing.T) {
	e, _ := evaluator(DefaultSchema, nil,
		"doc:d#parent@folder:f", "folder:f#parent@folder:root", "folder:root#viewer@group:all#member", "group:all#member@group:eng#member",
		"group:eng#member@user:bob", "group:eng#member@user:carol", "doc:d#banned@user:carol", "doc:d#owner@user:alice",
		"folder:root#editor@user:ed", "doc:d#viewer@user:guest")
	for q, want := range map[string]bool{
		"doc:d#viewer@user:alice": true, "doc:d#viewer@user:bob": true, "doc:d#viewer@user:carol": false, "doc:d#viewer@user:ed": true,
		"doc:d#viewer@user:guest": true, "doc:d#viewer@user:zoe": false, "doc:d#editor@user:ed": true, "doc:d#editor@user:bob": false,
		"folder:f#viewer@user:carol": true, "group:all#member@user:bob": true, "group:all#member@user:alice": false,
	} {
		if a, _ := ask(t, e, 1, q); a.Allowed != want {
			t.Errorf("%s: %v\n%s", q, a.Allowed, strings.Join(a.Why.Steps(), "\n"))
		}
	}
	a, w := ask(t, e, 1, "doc:d#viewer@user:bob")
	want := "doc:d#viewer: through parent folder:f\nfolder:f#viewer: through parent folder:root\nfolder:root#viewer: stored for a group:\n" +
		"group:all#member: contains group:eng#member\ngroup:eng#member: stored for user:bob"
	if got := strings.Join(a.Why.Steps(), "\n"); got != want {
		t.Errorf("why:\n%s", got)
	}
	if w.Trips != 5 || w.Walked != 2 { // one per object, one per level of groups
		t.Errorf("%+v", w)
	}
	if a, _ := ask(t, e, 1, "doc:d#viewer@user:carol"); a.Why.Steps()[0] != "doc:d#viewer: taken out by banned" {
		t.Error(a.Why.Steps())
	}
}

const loops = `type user
type doc {
  a: user | doc#b = this & c
  b: user | doc#a
  c: user | doc#c
  d: user | doc#d | doc#a
}`

func TestIntersectionAndUsersetsWithRules(t *testing.T) {
	e, _ := evaluator(loops, nil, "doc:x#a@user:bob", "doc:x#a@user:ann", "doc:x#c@user:bob", "doc:y#b@doc:x#a", "doc:z#d@doc:y#d", "doc:y#d@doc:x#a")
	for q, want := range map[string]bool{"doc:x#a@user:bob": true, "doc:x#a@user:ann": false, "doc:y#b@user:bob": true, "doc:y#b@user:ann": false, "doc:z#d@user:bob": true} {
		if a, _ := ask(t, e, 1, q); a.Allowed != want {
			t.Errorf("%s: %v", q, a.Allowed)
		}
	}
}

// Two documents that refer to each other. While doc:1 is being asked, the
// part of doc:2 that leads back to doc:1 counts as no. That no is only true
// inside this question; it used to be cached as the answer for doc:2.
func TestProvisionalNoIsNotCached(t *testing.T) {
	const schema = `type user
type doc { viewer: user | doc#viewer = this | extra
  extra: user }`
	cache := NewAnswerCache(NewManualClock(Epoch), 100)
	// 1 -> 2 -> 1, and 1 also has bob, but only in the relation that is asked last.
	e, _ := evaluator(schema, cache, "doc:1#viewer@doc:2#viewer", "doc:2#viewer@doc:1#viewer", "doc:1#extra@user:bob")
	if a, _ := ask(t, e, 1, "doc:1#viewer@user:bob"); !a.Allowed {
		t.Fatal("bob may view doc:1")
	}
	if a, _ := ask(t, e, 1, "doc:2#viewer@user:bob"); !a.Allowed {
		t.Error("bob may view doc:2 as well, through doc:1")
	}
	if a, _ := ask(t, e, 1, "doc:1#viewer@user:zoe"); a.Allowed {
		t.Error("zoe is nowhere")
	}
	// A no at the outermost question is final and is kept.
	if _, w := ask(t, e, 1, "doc:1#viewer@user:zoe"); w.Cached != 1 || w.Reads != 0 {
		t.Errorf("%+v", w)
	}
}

func TestGroupCyclesEnd(t *testing.T) {
	cache := NewAnswerCache(NewManualClock(Epoch), 100)
	e, _ := evaluator(DefaultSchema, cache, "group:a#member@group:b#member", "group:b#member@group:a#member", "group:b#member@user:bob", "folder:f#parent@folder:f")
	if a, _ := ask(t, e, 1, "group:a#member@user:bob"); !a.Allowed {
		t.Error("bob is in a through b")
	}
	if a, w := ask(t, e, 1, "group:a#member@user:zoe"); a.Allowed || w.Walked != 2 {
		t.Errorf("%v %+v", a.Allowed, w)
	}
	if a, _ := ask(t, e, 1, "folder:f#viewer@user:bob"); a.Allowed {
		t.Error("a folder in itself lets nobody in")
	}
}

func TestSubAnswersAreReused(t *testing.T) {
	cache := NewAnswerCache(NewManualClock(Epoch), 100)
	e, _ := evaluator(DefaultSchema, cache, "doc:1#parent@folder:f", "doc:2#parent@folder:f", "folder:f#viewer@group:g#member",
		"group:g#member@group:h#member", "group:h#member@user:bob", "doc:3#viewer@group:g#member", "doc:4#viewer@group:top#member", "group:top#member@group:g#member",
		"doc:5#viewer@group:out#member", "group:out#member@group:empty#member", "doc:6#viewer@group:empty#member")
	ask(t, e, 1, "doc:1#viewer@user:bob")
	if a, w := ask(t, e, 1, "doc:2#viewer@user:bob"); !a.Allowed || w.Trips != 1 || w.Cached != 1 {
		t.Errorf("the folder's answer is known: %v %+v", a.Allowed, w)
	}
	if a, w := ask(t, e, 1, "doc:3#viewer@user:bob"); !a.Allowed || w.Walked != 0 {
		t.Errorf("the group's answer is known: %v %+v", a.Allowed, w)
	}
	if a, w := ask(t, e, 1, "doc:4#viewer@user:bob"); !a.Allowed || w.Walked != 1 {
		t.Errorf("a walk stops at a group whose answer is known: %v %+v", a.Allowed, w)
	}
	ask(t, e, 1, "doc:5#viewer@user:bob")
	if a, w := ask(t, e, 1, "doc:6#viewer@user:bob"); a.Allowed || w.Walked != 0 || w.Cached != 1 {
		t.Errorf("that bob is not in a group is known as well: %v %+v", a.Allowed, w)
	}
}

func TestLimits(t *testing.T) {
	deep := []string{"doc:x#viewer@group:g0#member"}
	for i := 0; i < 10; i++ {
		deep = append(deep, fmt.Sprintf("group:g%d#member@group:g%d#member", i, i+1), fmt.Sprintf("folder:f%d#parent@folder:f%d", i, i+1),
			fmt.Sprintf("group:wide#member@group:w%d#member", i))
	}
	e, _ := evaluator(DefaultSchema, nil, deep...)
	e.limits = Limits{Depth: 5, Width: 8, Batch: 3}
	for q, want := range map[string]error{"doc:x#viewer@user:u": ErrTooDeep, "folder:f0#owner@user:u": nil, "folder:f0#viewer@user:u": ErrTooDeep, "group:wide#member@user:u": ErrTooWide} {
		a, _, err := e.Check(ctx0, Snapshot{Version: 1}, question(q))
		if want == nil && err != nil || want != nil && Classify(err) != want || a.Allowed {
			t.Errorf("%s: %v", q, err)
		}
	}
	e.limits = Limits{Depth: 50, Width: 8, Batch: 3}
	_, _, err := e.Check(ctx0, Snapshot{Version: 1}, question("folder:f0#viewer@user:u"))
	wantErr(t, err, ErrTooWide)
	_, err = e.Expand(ctx0, Snapshot{Version: 1}, set(t, "folder:f0#viewer"))
	wantErr(t, err, ErrTooWide)
	e.limits.Depth, e.limits.Width = 3, 1000
	_, err = e.Expand(ctx0, Snapshot{Version: 1}, set(t, "folder:f0#viewer"))
	wantErr(t, err, ErrTooDeep)
}

// Whatever read fails, the check fails. It never becomes a yes, not even
// when what failed is the list of banned people.
func TestAnErrorIsNeverAnAnswer(t *testing.T) {
	schema := strings.Replace(DefaultSchema, "banned: user | group#member", "banned: user | group#member | folder#viewer", 1)
	tuples := []string{"doc:d#parent@folder:f", "folder:f#viewer@group:g#member", "group:g#member@group:h#member", "group:h#member@user:bob",
		"doc:d#banned@folder:blocked#viewer", "folder:blocked#viewer@group:x#member"}
	for n := 1; ; n++ {
		cache := NewAnswerCache(NewManualClock(Epoch), 100)
		e, s := evaluator(schema, cache, tuples...)
		broken := &failingBackend{s, n}
		e.reader = broken
		a, _, err := e.Check(ctx0, Snapshot{Version: 1}, question("doc:d#viewer@user:bob"))
		if broken.n > 0 { // every read has had its turn to fail
			if err != nil || !a.Allowed || n < 6 {
				t.Errorf("%d reads, %v %v", n-1, a.Allowed, err)
			}
			break
		}
		wantErr(t, err, ErrStoreDown)
		if a.Allowed {
			t.Errorf("read %d failed and bob got in", n)
		}
		if _, ok := cache.Get(question("doc:d#viewer@user:bob"), 1); ok {
			t.Errorf("read %d failed and something was cached as the answer", n)
		}
	}
	for n := 1; n <= 4; n++ {
		e, s := evaluator(DefaultSchema, nil, tuples[:4]...)
		e.reader = &failingBackend{s, n}
		_, err := e.Expand(ctx0, Snapshot{Version: 1}, set(t, "doc:d#viewer"))
		wantErr(t, err, ErrStoreDown)
	}
}

func TestUnknownRelations(t *testing.T) {
	e, _ := evaluator(DefaultSchema, nil)
	_, _, err := e.Check(ctx0, Snapshot{Version: 1}, question("doc:x#reader@user:bob"))
	wantErr(t, err, ErrBadRequest)
	_, err = e.Expand(ctx0, Snapshot{Version: 1}, set(t, "robot:x#viewer"))
	wantErr(t, err, ErrBadRequest)
}

func TestExpand(t *testing.T) {
	e, _ := evaluator(DefaultSchema, nil, "folder:f#parent@folder:f", "folder:f#editor@user:ed", "folder:f#viewer@group:g#member")
	tree, err := e.Expand(ctx0, Snapshot{Version: 1}, set(t, "folder:f#viewer"))
	if err != nil {
		t.Fatal(err)
	}
	if tree.Rule != "union" || len(tree.Children) != 3 || tree.Children[0].Subjects[0].String() != "group:g#member" {
		t.Errorf("%+v", tree)
	}
	if up := tree.Children[1].Children[0]; !up.Repeated {
		t.Errorf("the folder lies in itself: %+v", up)
	}
}

// A check runs at one version from its first read to its last, however many
// commits a replica applies in between.
func TestACheckSeesOneVersionWhileTheReplicaMovesOn(t *testing.T) {
	m, clock := newMain(time.Hour)
	r := NewRegion("eu", m, 1, 0, 0)
	mustWrite(t, m, adds("folder:secret#viewer@user:bob", "doc:d#parent@folder:open"))
	r.Pump()
	// Between two reads of the check: bob loses the folder, and only then the
	// document moves into it. At no version may Bob see it.
	var moves []func()
	moves = append(moves, func() { mustWrite(t, m, removes("folder:secret#viewer@user:bob")) },
		func() {
			mustWrite(t, m, append(adds("doc:d#parent@folder:secret"), removes("doc:d#parent@folder:open")...))
		})
	r.Replicas[0].SetDelay(func() time.Duration {
		if len(moves) > 0 {
			moves[0]()
			moves = moves[1:]
			r.Replicas[0].Pump()
		}
		return 0
	})
	e := NewEvaluator(m.schema, NewLockTable(clientFor(r, clock, nil), 100, 16), r.Index, NewAnswerCache(clock, 100), DefaultLimits())
	for v := Version(1); v <= 3; v++ {
		for m.tuples.Head() < v {
			moves[0]()
			moves = moves[1:]
			r.Pump()
		}
		a, _, err := e.Check(ctx0, Snapshot{Version: v}, question("doc:d#viewer@user:bob"))
		if err != nil || a.Allowed {
			t.Errorf("version %d: %v %v", v, a.Allowed, err)
		}
	}
}
