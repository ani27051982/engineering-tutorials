// Unit tests for OT: property-style randomized checks of TP1, compose and
// invert (seeded, so every failure can be replayed), the broken transform,
// cursor transformation and the wire format.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"encoding/json"
	"math/rand"
	"testing"
)

func TestTransformSatisfiesTP1OnRandomPairs(t *testing.T) {
	for seed := int64(1); seed <= 4; seed++ {
		fails, ex, err := CheckTP1(rand.New(rand.NewSource(seed)), 5000, 12, Transform)
		if err != nil || fails != 0 {
			t.Fatalf("seed %d: %d TP1 failures (%v), first %+v", seed, fails, err, ex)
		}
	}
}

func TestBrokenTransformDivergesAndTheCheckFindsIt(t *testing.T) {
	fails, ex, err := CheckTP1(rand.New(rand.NewSource(7)), 2000, 6, TransformBroken)
	if err != nil || fails == 0 || ex == nil {
		t.Fatalf("broken transform was not caught: %d failures, %v", fails, err)
	}
	if ex.SiteA == ex.SiteB {
		t.Fatalf("counterexample does not diverge: %+v", ex)
	}
}

func TestClassicTieExample(t *testing.T) {
	a, b := InsertAt(3, 1, "X"), InsertAt(3, 1, "Y")
	ap, bp, _ := Transform(a, b)
	s1, _ := Apply("abc", a)
	s1, _ = Apply(s1, bp)
	s2, _ := Apply("abc", b)
	s2, _ = Apply(s2, ap)
	if s1 != "aXYbc" || s2 != s1 {
		t.Fatalf("transform: %q %q", s1, s2)
	}
	ap, bp, _ = TransformBroken(a, b)
	s1, _ = Apply("abc", a)
	s1, _ = Apply(s1, bp)
	s2, _ = Apply("abc", b)
	s2, _ = Apply(s2, ap)
	if s1 != "aXYbc" || s2 != "aYXbc" {
		t.Fatalf("broken: %q %q", s1, s2)
	}
}

func TestComposeAndInvertOnRandomOps(t *testing.T) {
	rng := rand.New(rand.NewSource(11))
	for i := 0; i < 5000; i++ {
		doc := RandomText(rng, rng.Intn(15))
		a := RandomOp(rng, len(doc))
		mid, err := Apply(doc, a)
		if err != nil {
			t.Fatal(err)
		}
		b := RandomOp(rng, len([]rune(mid)))
		end, _ := Apply(mid, b)
		ab, err := Compose(a, b)
		if err != nil {
			t.Fatal(err)
		}
		if got, _ := Apply(doc, ab); got != end {
			t.Fatalf("compose %v %v on %q: %q want %q", a, b, doc, got, end)
		}
		inv, _ := Invert(a, []rune(doc))
		if back, _ := Apply(mid, inv); back != doc {
			t.Fatalf("invert %v on %q: %q", a, doc, back)
		}
	}
}

func TestBuilderKeepsCanonicalForm(t *testing.T) {
	var op Op
	op.Retain(2).Retain(1).Delete(1).Insert("x").Insert("y").Delete(2)
	if op.String() != `[3 "xy" -3]` {
		t.Fatalf("got %s", op)
	}
}

func TestTransformIndex(t *testing.T) {
	op := InsertAt(5, 2, "XY")
	if TransformIndex(op, 1, false) != 1 || TransformIndex(op, 2, false) != 2 || TransformIndex(op, 2, true) != 4 || TransformIndex(op, 3, false) != 5 {
		t.Fatal("insert")
	}
	del := DeleteAt(6, 1, 3) // removes 1,2,3
	if TransformIndex(del, 0, false) != 0 || TransformIndex(del, 2, false) != 1 || TransformIndex(del, 5, false) != 2 {
		t.Fatalf("delete %d %d", TransformIndex(del, 2, false), TransformIndex(del, 5, false))
	}
}

func TestOpJSONRoundTrip(t *testing.T) {
	op := Op{{Retain: 1}, {Insert: "héllo"}, {Delete: 2}, {Retain: 4}}
	data, _ := json.Marshal(op)
	if string(data) != `[1,"héllo",-2,4]` {
		t.Fatalf("json %s", data)
	}
	var back Op
	if err := json.Unmarshal(data, &back); err != nil || back.String() != op.String() {
		t.Fatalf("back %v %v", back, err)
	}
	if err := json.Unmarshal([]byte(`[1,0]`), &back); err == nil {
		t.Fatal("zero component accepted")
	}
	if _, err := Apply("ab", op); err == nil {
		t.Fatal("wrong base length accepted")
	}
}

func TestDiffTurnsOldIntoNew(t *testing.T) {
	for _, c := range [][2]string{{"hello world", "hello there world"}, {"abc", ""}, {"", "xyz"}, {"same", "same"}, {"aXc", "aYc"}} {
		op := Diff([]rune(c[0]), []rune(c[1]))
		if got, _ := Apply(c[0], op); got != c[1] {
			t.Errorf("%q -> %q: %q via %v", c[0], c[1], got, op)
		}
	}
}
