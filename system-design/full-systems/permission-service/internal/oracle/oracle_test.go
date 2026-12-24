// Tests for the oracle, checked by hand.
//
// Author: Animesh Kumar Dubey

package oracle

import (
	"context"
	"testing"
	"time"

	ps "tutorials/system-design/full-systems/permission-service"
)

const schema = `type user
type group { member: user | group#member }
type doc {
  parent: doc
  staff: user
  banned: user
  viewer: user | group#member = ((this & staff) | parent->viewer) - banned
}`

func ask(s string) ps.Ask {
	t := ps.MustTuple(s)
	return ps.Ask{Set: t.Set(), User: t.Subject.Object}
}

// The oracle judges everything else, so it is checked by hand.
func TestOracleByHand(t *testing.T) {
	sch := ps.MustSchema(schema)
	m := ps.NewMain(sch, ps.NewManualClock(ps.Epoch), time.Hour)
	o := New(sch)
	write := func(add bool, tuples ...string) {
		var cs []ps.Change
		for _, s := range tuples {
			cs = append(cs, ps.Change{Add: add, Tuple: ps.MustTuple(s)})
		}
		if _, err := m.Write(context.Background(), cs, nil); err != nil {
			t.Fatal(err)
		}
	}
	write(true, "doc:a#viewer@group:g#member", "group:g#member@group:h#member", "group:h#member@group:g#member", "group:h#member@user:bob", "doc:b#parent@doc:a")
	write(true, "doc:a#staff@user:bob", "doc:a#viewer@user:ann")
	write(true, "doc:b#banned@user:bob")
	write(false, "group:h#member@user:bob")
	if err := o.Sync(m); err != nil {
		t.Fatal(err)
	}
	for _, c := range []struct {
		q    string
		want [5]bool // at versions 0 to 4
	}{
		{"doc:a#viewer@user:bob", [5]bool{false, false, true, true, false}}, // in the group, and staff from version 2 on
		{"doc:b#viewer@user:bob", [5]bool{false, false, true, false, false}},
		{"doc:a#viewer@user:ann", [5]bool{}}, // a viewer, but not staff
		{"group:g#member@user:bob", [5]bool{false, true, true, true, false}},
		{"robot:a#viewer@user:bob", [5]bool{}},
	} {
		for _, v := range []ps.Version{4, 0, 3, 1, 2, 2} { // back and forth
			if got := o.Allowed(v, ask(c.q)); got != c.want[v] {
				t.Errorf("%s at version %d: %v", c.q, v, got)
			}
		}
	}
	if yes, no := o.EverIn(1, 2, ask("doc:a#viewer@user:bob")); !yes || !no || o.Head() != 4 {
		t.Errorf("%v %v, head %d", yes, no, o.Head())
	}
}
