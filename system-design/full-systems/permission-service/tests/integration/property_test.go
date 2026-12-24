//go:build integration

// Package integration tests the parts together: random schemas against the
// oracle, many goroutines at once, and the running service over HTTP while
// things break. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"context"
	"fmt"
	"math/rand/v2"
	"strings"
	"testing"
	"time"

	ps "tutorials/system-design/full-systems/permission-service"
	"tutorials/system-design/full-systems/permission-service/internal/oracle"
)

// randomSchema writes a schema at random: two or three types with computed
// relations, arrows, unions, intersections and exclusions. Most attempts are
// refused by the validation, which is part of the point; the first one that
// passes is used.
func randomSchema(r *rand.Rand) (*ps.Schema, string) {
	for {
		var b strings.Builder
		b.WriteString("type user\ntype group { member: user | group#member }\n")
		types := []string{"item", "box"}
		rels := []string{"a", "b", "c", "d"}
		for _, typ := range types {
			fmt.Fprintf(&b, "type %s {\n  up: box\n", typ)
			for _, rel := range rels {
				rule := randomRule(r, rels, 2)
				if !strings.Contains(rule, "this") {
					fmt.Fprintf(&b, "  %s = %s\n", rel, rule)
					continue
				}
				accepts := []string{"user", "group#member"}
				if r.IntN(3) == 0 {
					accepts = append(accepts, types[r.IntN(2)]+"#"+rels[r.IntN(4)])
				}
				fmt.Fprintf(&b, "  %s: %s = %s\n", rel, strings.Join(accepts, " | "), rule)
			}
			b.WriteString("}\n")
		}
		if s, err := ps.ParseSchema(b.String()); err == nil {
			return s, b.String()
		}
	}
}

func randomRule(r *rand.Rand, rels []string, depth int) string {
	leaf := func() string {
		switch r.IntN(6) {
		case 0:
			return rels[r.IntN(len(rels))]
		case 1:
			return "up->" + rels[r.IntN(len(rels))]
		default:
			return "this"
		}
	}
	if depth == 0 || r.IntN(4) == 0 {
		return leaf()
	}
	left, right := randomRule(r, rels, depth-1), randomRule(r, rels, depth-1)
	return "(" + left + ") " + []string{"|", "|", "&", "-"}[r.IntN(4)] + " (" + right + ")"
}

// randomTuple picks a tuple that the schema accepts, from few enough names
// that groups and boxes often contain each other.
func randomTuple(r *rand.Rand, s *ps.Schema) ps.Tuple {
	for {
		typ := []string{"group", "group", "item", "box"}[r.IntN(4)]
		rel := "member"
		if typ != "group" {
			rel = []string{"a", "b", "c", "d", "up"}[r.IntN(5)]
		}
		def, err := s.Relation(typ, rel)
		if err != nil || len(def.Accepts) == 0 {
			continue
		}
		a := def.Accepts[r.IntN(len(def.Accepts))]
		n := map[string]int{"user": 4, "group": 6, "item": 3, "box": 4}
		return ps.Tuple{Object: ps.Object{Type: typ, ID: fmt.Sprint(r.IntN(n[typ]))}, Relation: rel,
			Subject: ps.Subject{Object: ps.Object{Type: a.Type, ID: fmt.Sprint(r.IntN(n[a.Type]))}, Relation: a.Relation}}
	}
}

// TestRandomSchemasMatchTheOracle is the property test: random rules, random
// tuples and random writes, and every answer of every region compared with
// the oracle at the version that the service says it used.
func TestRandomSchemasMatchTheOracle(t *testing.T) {
	for seed := uint64(1); seed <= 60; seed++ {
		r := rand.New(rand.NewPCG(seed, 7))
		schema, text := randomSchema(r)
		clock := ps.NewManualClock(ps.Epoch)
		cfg := ps.CheckConfig{Rounding: time.Duration(r.IntN(3)) * time.Second, NoIndex: r.IntN(4) == 0, NoCache: r.IntN(4) == 0,
			NoHedge: true, HotReads: 1 + r.IntN(3), Answers: 20 + r.IntN(500)}
		c, err := ps.NewCluster(ps.ClusterConfig{Schema: schema, Clock: clock, Check: cfg, Retention: 10 * time.Second,
			Apps: []ps.App{{Name: "test"}}})
		if err != nil {
			t.Fatal(err)
		}
		clock.OnMove(c.Pump)
		o := oracle.New(schema)
		ctx := context.Background()
		token := ""
		for step := 0; step < 120; step++ {
			var changes []ps.Change
			seen := map[ps.Tuple]bool{}
			for i := r.IntN(4); i >= 0; i-- {
				if x := randomTuple(r, schema); !seen[x] {
					seen[x] = true
					changes = append(changes, ps.Change{Add: r.IntN(5) > 1, Tuple: x})
				}
			}
			snap, err := c.Main.Write(ctx, changes, nil)
			if err != nil {
				t.Fatal(err)
			}
			if err := o.Sync(c.Main); err != nil {
				t.Fatal(err)
			}
			switch r.IntN(12) {
			case 0:
				c.Regions[r.IntN(3)].Index.Stop()
			case 1, 2:
				c.Regions[r.IntN(3)].Index.Start()
			case 3:
				c.Main.TrimLog(snap.Version)
			}
			if r.IntN(2) == 0 {
				token = c.Tokens.Issue(snap)
			}
			clock.Advance(time.Duration(r.IntN(900)) * time.Millisecond)
			for i := 0; i < 12; i++ {
				q := ps.CheckRequest{Object: ps.Object{Type: []string{"item", "box"}[r.IntN(2)], ID: fmt.Sprint(r.IntN(3))},
					Relation: []string{"a", "b", "c", "d"}[r.IntN(4)], User: ps.Object{Type: "user", ID: fmt.Sprint(r.IntN(4))}}
				if r.IntN(2) == 0 {
					q.Token = token
				}
				region := c.Regions[r.IntN(3)].Name
				d, err := c.Check(ctx, region, q)
				if err != nil {
					t.Fatalf("seed %d step %d: %s#%s@%s in %s: %v\n%s", seed, step, q.Object, q.Relation, q.User, region, err, text)
				}
				ask := ps.Ask{Set: ps.Subject{Object: q.Object, Relation: q.Relation}, User: q.User}
				if want := o.Allowed(d.Version, ask); d.Allowed != want || d.Version < d.Needed {
					t.Fatalf("seed %d step %d: %s#%s@%s in %s at version %d (needed %d, source %s): got %v, want %v\n%s\n%s",
						seed, step, q.Object, q.Relation, q.User, region, d.Version, d.Needed, d.Source, d.Allowed, want, text, strings.Join(d.Why, "\n"))
				}
			}
		}
	}
}
