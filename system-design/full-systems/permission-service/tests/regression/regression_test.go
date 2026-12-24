//go:build regression

// Package regression holds the golden files of the worked examples and the
// load simulation, the check that README.md shows their numbers, and named
// tests for bugs that are easy to bring back. Where a bug has a switch, the
// test also shows that the bug does harm. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	ps "tutorials/system-design/full-systems/permission-service"
	"tutorials/system-design/full-systems/permission-service/internal/scenarios"
)

// TestGoldenFilesAndReadme runs every example again and compares it with
// the committed JSON, and then looks for its tables in the README.
func TestGoldenFilesAndReadme(t *testing.T) {
	readme, err := os.ReadFile(filepath.Join("..", "..", "README.md"))
	if err != nil {
		t.Fatal(err)
	}
	for _, name := range scenarios.Names {
		t.Run(name, func(t *testing.T) {
			result := scenarios.Run(name)
			got, _ := json.MarshalIndent(result, "", "  ")
			want, err := os.ReadFile(filepath.Join("golden", name+".json"))
			if err != nil {
				t.Fatalf("%v (run make golden)", err)
			}
			if string(got)+"\n" != string(want) {
				t.Errorf("behaviour has changed; run make golden and read the diff if that is intended")
			}
			for _, s := range scenarios.Sections(result) {
				if !strings.Contains(string(readme), s.Text) {
					t.Errorf("README.md does not show the current numbers of %q:\n%s", s.Title, s.Text)
				}
			}
		})
	}
	if !strings.Contains(string(readme), strings.TrimSpace(ps.DefaultSchema)) {
		t.Error("README.md does not show the current schema")
	}
}

var ctx = context.Background()

type stage struct {
	*ps.Cluster
	t     *testing.T
	clock *ps.ManualClock
}

func newStage(t *testing.T, cfg ps.ClusterConfig) *stage {
	t.Helper()
	clock := ps.NewManualClock(ps.Epoch)
	cfg.Clock, cfg.Check.NoHedge = clock, true
	c, err := ps.NewCluster(cfg)
	if err != nil {
		t.Fatal(err)
	}
	clock.OnMove(c.Pump)
	return &stage{c, t, clock}
}

// write applies tuples, each with a + or a - in front.
func (s *stage) write(list ...string) ps.Snapshot {
	s.t.Helper()
	var changes []ps.Change
	for _, x := range list {
		changes = append(changes, ps.Change{Add: x[0] == '+', Tuple: ps.MustTuple(x[1:])})
	}
	snap, err := s.Main.Write(ctx, changes, nil)
	if err != nil {
		s.t.Fatal(err)
	}
	return snap
}

func request(q, token string) ps.CheckRequest {
	t := ps.MustTuple(q)
	return ps.CheckRequest{Object: t.Object, Relation: t.Relation, User: t.Subject.Object, Token: token}
}

func (s *stage) check(region, q, token string) ps.Decision {
	s.t.Helper()
	d, err := s.Check(ctx, region, request(q, token))
	if err != nil {
		s.t.Fatalf("%s in %s: %v", q, region, err)
	}
	return d
}

func (s *stage) content(doc string) string {
	s.t.Helper()
	_, token, err := s.ContentCheck(ctx, "us-east", request(doc+"#editor@user:alice", ""))
	if err != nil || token == "" {
		s.t.Fatalf("no token: %v", err)
	}
	return token
}

// TestRemovedUserCannotOpenNewContentInAnyRegion is the promise of the whole
// design. Bob loses access in four different ways, new content is saved,
// and Bob tries in every region, at many moments, with several roundings,
// after filling every cache with yes. With the content's token the answer is
// always no. Without tokens the same story ends with a yes, which shows that
// the test can fail.
func TestRemovedUserCannotOpenNewContentInAnyRegion(t *testing.T) {
	const alice = "+doc:x#owner@user:alice"
	stories := map[string]struct{ before, removal, then []string }{
		"from the document": {[]string{"+doc:x#viewer@user:bob"}, []string{"-doc:x#viewer@user:bob"}, nil},
		"from the group":    {[]string{"+doc:x#viewer@group:a#member", "+group:a#member@group:b#member", "+group:b#member@user:bob"}, []string{"-group:b#member@user:bob"}, nil},
		"by a ban":          {[]string{"+doc:x#viewer@user:bob"}, []string{"+doc:x#banned@user:bob"}, nil},
		"from the folder, then the document moves in": {[]string{"+folder:f#viewer@user:bob", "+doc:warm#parent@folder:f"},
			[]string{"-folder:f#viewer@user:bob"}, []string{"+doc:x#parent@folder:f"}},
	}
	letIn := 0
	for name, story := range stories {
		for _, rounding := range []time.Duration{0, time.Second, 10 * time.Second} {
			for _, bug := range []bool{false, true} {
				s := newStage(t, ps.ClusterConfig{Check: ps.CheckConfig{Rounding: rounding, BugIgnoreTokens: bug}})
				s.write(append(story.before, alice)...)
				s.clock.Advance(13300 * time.Millisecond)
				for _, r := range s.Regions {
					for _, doc := range []string{"doc:x", "doc:warm"} {
						s.check(r.Name, doc+"#viewer@user:bob", "")
					}
				}
				s.write(story.removal...)
				if story.then != nil {
					s.write(story.then...)
				}
				token := s.content("doc:x")
				for _, wait := range []time.Duration{0, 10 * time.Millisecond, 700 * time.Millisecond, 1500 * time.Millisecond, 3 * time.Second, 20 * time.Second} {
					s.clock.Advance(wait)
					for _, r := range s.Regions {
						d := s.check(r.Name, "doc:x#viewer@user:bob", token)
						if d.Allowed && !bug {
							t.Errorf("removed %s, rounding %v: bob is let in to the new content in %s, at version %d from %s", name, rounding, r.Name, d.Version, d.Source)
						}
						if d.Allowed && bug {
							letIn++
						}
					}
				}
			}
		}
	}
	if letIn == 0 {
		t.Error("without tokens nothing happens: this test proves nothing")
	}
}

// Bug: the group index answered from its newest state, although it was
// behind the check. Bob had left the group, the document was then shared
// with that group, and the index still had bob in it.
func TestRegression_StaleIndexLetsAFormerMemberIn(t *testing.T) {
	for _, bug := range []bool{true, false} {
		s := newStage(t, ps.ClusterConfig{})
		index := s.Region("us-east").Index
		index.AnyVersion = bug
		s.write("+group:g#member@user:bob", "+doc:x#owner@user:alice")
		s.clock.Advance(time.Second)
		index.Stop()
		s.write("-group:g#member@user:bob")
		s.write("+doc:x#viewer@group:g#member")
		s.clock.Advance(time.Second)
		if d := s.check("us-east", "doc:x#viewer@user:bob", s.content("doc:x")); d.Allowed != bug {
			t.Errorf("bug %v: allowed %v from %s", bug, d.Allowed, d.Source)
		}
	}
}

// Bug: the same in the other direction. The index was ahead of the check. At
// version 1 the document was shared with the group and bob was not in it; at
// version 3 it was the other way round. Mixing the two let bob in, although
// bob may see the document at no version at all.
func TestRegression_IndexAheadOfTheCheckMixesVersions(t *testing.T) {
	for _, bug := range []bool{true, false} {
		s := newStage(t, ps.ClusterConfig{Check: ps.CheckConfig{Rounding: time.Minute}})
		s.Region("us-east").Index.AnyVersion = bug
		s.write("+doc:x#viewer@group:g#member")
		s.clock.Advance(time.Second)
		s.check("us-east", "doc:x#viewer@user:ann", "") // the window begins at version 1
		s.write("-doc:x#viewer@group:g#member")
		s.write("+group:g#member@user:bob")
		s.clock.Advance(time.Second)
		if d := s.check("us-east", "doc:x#viewer@user:bob", ""); d.Allowed != bug || d.Version != 1 {
			t.Errorf("bug %v: allowed %v at version %d", bug, d.Allowed, d.Version)
		}
	}
}

// Bug: answers were cached by question only, with a lifetime. The answer for
// the folder was from before the removal, the document's folder was read
// fresh, and together they let bob in.
func TestRegression_CacheWithoutVersionsMixesOldAndNew(t *testing.T) {
	for _, life := range []time.Duration{time.Minute, 0} {
		s := newStage(t, ps.ClusterConfig{Servers: 1, Check: ps.CheckConfig{BugUnversioned: life}})
		s.write("+folder:f#viewer@user:bob", "+doc:old#parent@folder:f", "+doc:new#owner@user:alice")
		s.clock.Advance(time.Second)
		s.check("us-east", "doc:old#viewer@user:bob", "")
		s.write("-folder:f#viewer@user:bob")
		s.write("+doc:new#parent@folder:f")
		s.clock.Advance(time.Second)
		if d := s.check("us-east", "doc:new#viewer@user:bob", s.content("doc:new")); d.Allowed != (life > 0) {
			t.Errorf("lifetime %v: allowed %v", life, d.Allowed)
		}
	}
}

// Bug: while the store was down, the newest cached answer was used without
// a look at the token. It was from before the removal.
func TestRegression_OutageFallbackIgnoresTheToken(t *testing.T) {
	s := newStage(t, ps.ClusterConfig{Servers: 1})
	s.write("+doc:x#viewer@user:bob", "+doc:x#owner@user:alice")
	s.clock.Advance(5 * time.Second)
	for _, r := range s.Regions {
		if !s.check(r.Name, "doc:x#viewer@user:bob", "").Allowed {
			t.Fatal("bob may view it at first")
		}
	}
	s.write("-doc:x#viewer@user:bob")
	token := s.content("doc:x")
	if err := s.Break(ps.LabRequest{Do: "store-down"}); err != nil {
		t.Fatal(err)
	}
	for _, r := range s.Regions {
		d, err := s.Check(ctx, r.Name, request("doc:x#viewer@user:bob", token))
		if err == nil || !ps.Unavailable(err) || d.Allowed {
			t.Errorf("%s: %v %v", r.Name, d.Allowed, err)
		}
	}
}

// Bug: a content check used the rounded version. The token it returned was
// then older than the removal, and useless.
func TestRegression_ContentCheckAtTheRoundedVersion(t *testing.T) {
	s := newStage(t, ps.ClusterConfig{Check: ps.CheckConfig{Rounding: time.Hour}})
	s.write("+doc:x#viewer@user:bob", "+doc:x#owner@user:alice")
	s.clock.Advance(5 * time.Second)
	s.check("us-east", "doc:x#editor@user:alice", "")
	removal := s.write("-doc:x#viewer@user:bob")
	snap, err := s.Tokens.Open(s.content("doc:x"))
	if err != nil || snap.Version < removal.Version {
		t.Errorf("token for version %d, removal at %d, %v", snap.Version, removal.Version, err)
	}
}

// Bug: a cleaned-up version was answered with what was left of it. A tuple
// that had been removed looked as if it had never been there, and a ban
// that had been lifted was gone from the past as well.
func TestRegression_CleanedUpVersionIsNotAnswered(t *testing.T) {
	m := ps.NewTuples()
	for v := 1; v <= 5; v++ {
		m.Apply(ps.Version(v), []ps.Change{{Add: v%2 == 1, Tuple: ps.MustTuple("doc:x#banned@user:bob")}})
	}
	m.Clean(4)
	for v := ps.Version(0); v <= 5; v++ {
		_, err := m.Read(ctx, v, []ps.Query{{Set: ps.Subject{Object: ps.Object{Type: "doc", ID: "x"}, Relation: "banned"}, Kind: ps.KindAll}})
		if gone := err == ps.ErrVersionGone; gone != (v < 4) {
			t.Errorf("version %d: %v", v, err)
		}
	}
}

// Bug: "doc:a" with relation "b#c" and similar tricks gave two different
// questions the same cache key. Names cannot hold separators any more.
func TestRegression_NamesCannotForgeAnotherQuestion(t *testing.T) {
	for _, bad := range []string{`"doc:a#viewer"`, `"doc:a@user:b"`, `"doc:a:b"`, `"doc:a b"`, `"doc:a\u0000b"`, `"doc:"`} {
		var q ps.CheckRequest
		if err := json.Unmarshal([]byte(fmt.Sprintf(`{"object":%s}`, bad)), &q); err == nil {
			t.Errorf("%s was accepted as %v", bad, q.Object)
		}
	}
}
