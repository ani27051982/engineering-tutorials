// Tests for check servers: which version a check uses, hand-over, fallbacks, refusals, the decision log.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"bytes"
	"encoding/json"
	"fmt"
	"math/rand/v2"
	"strings"
	"testing"
	"time"
)

const (
	bobSees  = "doc:x#viewer@user:bob"
	aliceOwn = "doc:x#owner@user:alice"
)

func check(t *testing.T, c *Cluster, region, q, token string) Decision {
	t.Helper()
	d, err := c.Check(ctx0, region, request(q, token))
	if err != nil {
		t.Fatal(err)
	}
	return d
}

func TestChecksInOneWindowShareAVersion(t *testing.T) {
	c, clock := lab(t, ClusterConfig{Check: CheckConfig{Rounding: 5 * time.Second}})
	mustWrite(t, c.Main, adds(bobSees))
	clock.Advance(5 * time.Second)
	first := check(t, c, "us-east", bobSees, "")
	mustWrite(t, c.Main, adds("doc:other#viewer@user:ann"))
	clock.Advance(4 * time.Second)
	if d := check(t, c, "us-east", bobSees, ""); d.Version != first.Version || d.Source != SourceCache {
		t.Errorf("version %d from %s", d.Version, d.Source)
	}
	clock.Advance(time.Second)
	if d := check(t, c, "us-east", bobSees, ""); d.Version != 2 {
		t.Errorf("version %d in the next window", d.Version)
	}
}

// Rounding may only pick versions that are new enough. For many moments,
// roundings and tokens: the version used is never below the token.
func TestRoundingNeverGoesBelowTheToken(t *testing.T) {
	r := rand.New(rand.NewPCG(4, 4))
	for _, rounding := range []time.Duration{0, time.Second, 5 * time.Second, time.Minute} {
		c, clock := lab(t, ClusterConfig{Check: CheckConfig{Rounding: rounding}, Retention: time.Hour})
		for i := 0; i < 300; i++ {
			snap := mustWrite(t, c.Main, adds(fmt.Sprintf("doc:x#viewer@user:u%d", i)))
			clock.Advance(time.Duration(r.IntN(700)) * time.Millisecond)
			region := c.Regions[r.IntN(3)].Name
			q := fmt.Sprintf("doc:x#viewer@user:u%d", i)
			if d := check(t, c, region, q, c.Tokens.Issue(snap)); d.Version < snap.Version || !d.Allowed {
				t.Fatalf("rounding %v: token %d, evaluated at %d in %s: %v", rounding, snap.Version, d.Version, region, d.Allowed)
			}
		}
	}
}

func TestChecksWithTheSameTokenShareAnswers(t *testing.T) {
	c, clock := lab(t, ClusterConfig{Check: CheckConfig{Rounding: time.Minute}})
	clock.Advance(time.Second)
	check(t, c, "us-east", bobSees, "") // the window begins at version 0
	token := c.Tokens.Issue(mustWrite(t, c.Main, adds(bobSees)))
	clock.Advance(time.Second)
	if d := check(t, c, "us-east", bobSees, token); d.Source == SourceCache || !d.Allowed {
		t.Errorf("%+v", d)
	}
	if d := check(t, c, "us-east", bobSees, token); d.Source != SourceCache || !d.Allowed {
		t.Errorf("%+v", d)
	}
}

func TestBadTokensAreRefused(t *testing.T) {
	c, clock := lab(t, ClusterConfig{})
	clock.Advance(time.Second)
	_, err := c.Check(ctx0, "us-east", request(bobSees, "version-1"))
	wantErr(t, err, ErrBadToken)
	_, err = c.Check(ctx0, "eu-west", request(bobSees, c.Tokens.Issue(Snapshot{99, clock.Now()})))
	wantErr(t, err, ErrFutureToken) // signed, but from a store that has lost commits
	_, err = c.Check(ctx0, "us-east", request("doc:x#reader@user:bob", ""))
	wantErr(t, err, ErrBadRequest)
}

func TestARegionThatIsBehindHandsTheCheckOver(t *testing.T) {
	c, clock := lab(t, ClusterConfig{})
	mustWrite(t, c.Main, adds(bobSees))
	clock.Advance(10 * time.Second)
	token := c.Tokens.Issue(mustWrite(t, c.Main, removes(bobSees)))
	before := clock.Now()
	d := check(t, c, "ap-south", bobSees, token)
	if d.Allowed || d.Region != "us-east" || clock.Now().Sub(before) != 190*time.Millisecond {
		t.Errorf("%v from %s after %v", d.Allowed, d.Region, clock.Now().Sub(before))
	}
	clock.Advance(3 * time.Second)
	if d := check(t, c, "ap-south", bobSees, token); d.Allowed || d.Region != "ap-south" {
		t.Errorf("%v from %s", d.Allowed, d.Region)
	}
	// Cut off, with a token it cannot serve: refused, not answered with what it has.
	token = c.Tokens.Issue(mustWrite(t, c.Main, adds(bobSees)))
	c.Region("ap-south").Link.SetCut(true)
	d, err := c.Check(ctx0, "ap-south", request(bobSees, token))
	wantErr(t, err, ErrMainCut)
	if d.Allowed {
		t.Error("an error that says yes")
	}
	_, _, err = c.ContentCheck(ctx0, "ap-south", request("doc:x#editor@user:alice", ""))
	wantErr(t, err, ErrMainCut)
}

func TestContentCheckRunsAtTheNewestVersion(t *testing.T) {
	c, clock := lab(t, ClusterConfig{Check: CheckConfig{Rounding: time.Minute}})
	mustWrite(t, c.Main, adds(aliceOwn, bobSees))
	clock.Advance(time.Second)
	check(t, c, "us-east", bobSees, "")
	mustWrite(t, c.Main, removes(bobSees))
	d, token, err := c.ContentCheck(ctx0, "eu-west", request("doc:x#editor@user:alice", ""))
	if err != nil || !d.Allowed || d.Version != 2 || token == "" {
		t.Fatalf("%+v %q %v", d, token, err)
	}
	if d := check(t, c, "us-east", bobSees, token); d.Allowed {
		t.Error("bob can open the new content")
	}
	if _, token, err := c.ContentCheck(ctx0, "us-east", request("doc:x#editor@user:bob", "")); err != nil || token != "" {
		t.Errorf("no permission, no token: %q %v", token, err)
	}
	c.Main.SetFault(FaultDown)
	_, _, err = c.ContentCheck(ctx0, "us-east", request("doc:x#editor@user:alice", ""))
	wantErr(t, err, ErrStoreDown) // although the answer is in the cache: nobody knows the newest version
}

func TestStoreDownMeansCachedOrRefused(t *testing.T) {
	c, clock := lab(t, ClusterConfig{Check: CheckConfig{Rounding: time.Second}, Servers: 1})
	old := c.Tokens.Issue(mustWrite(t, c.Main, adds(bobSees)))
	clock.Advance(5 * time.Second)
	check(t, c, "us-east", bobSees, "")
	newer := c.Tokens.Issue(mustWrite(t, c.Main, adds("doc:y#viewer@user:bob")))
	if err := c.Break(LabRequest{Do: "store-down"}); err != nil {
		t.Fatal(err)
	}
	clock.Advance(2 * time.Second)
	if d := check(t, c, "us-east", bobSees, old); !d.Allowed || d.Version != 1 {
		t.Errorf("an answer that is new enough is in the cache: %+v", d)
	}
	d, err := c.Check(ctx0, "us-east", request(bobSees, newer))
	if !Unavailable(err) || d.Allowed || d.Refused == "" {
		t.Errorf("no answer is new enough: %v %+v", err, d)
	}
	d, err = c.Check(ctx0, "us-east", request("doc:z#viewer@user:bob", ""))
	if !Unavailable(err) || d.Allowed {
		t.Errorf("nothing is known about doc:z: %v %+v", err, d)
	}
	clock.Advance(2 * time.Minute)
	_, err = c.Check(ctx0, "us-east", request(bobSees, ""))
	wantErr(t, err, ErrTooStale) // the cached yes is older than a minute
	if err := c.Break(LabRequest{Do: "store-up"}); err != nil {
		t.Fatal(err)
	}
	clock.Advance(3 * time.Second)
	if d := check(t, c, "us-east", "doc:z#viewer@user:bob", newer); d.Allowed || d.Version != 2 {
		t.Errorf("after the outage: %+v", d)
	}
}

func TestAnOlderCachedAnswerCoversForAFailedRead(t *testing.T) {
	c, clock := lab(t, ClusterConfig{Servers: 1})
	mustWrite(t, c.Main, adds(bobSees))
	clock.Advance(5 * time.Second)
	check(t, c, "eu-west", bobSees, "")
	mustWrite(t, c.Main, adds("doc:y#viewer@user:bob"))
	clock.Advance(5 * time.Second)
	for _, x := range c.Region("eu-west").Replicas {
		x.SetFault(FaultDown)
	}
	if d := check(t, c, "eu-west", bobSees, ""); !d.Allowed || d.Source != SourceOld || d.Version != 1 || d.Region != "eu-west" {
		t.Errorf("%+v", d)
	}
	if d := check(t, c, "eu-west", "doc:y#viewer@user:bob", ""); !d.Allowed || d.Region != "us-east" {
		t.Errorf("without one the main region answers: %+v", d)
	}
}

func TestACutOffRegionStopsAnsweringAfterAMinute(t *testing.T) {
	c, clock := lab(t, ClusterConfig{Check: CheckConfig{Rounding: time.Second}})
	mustWrite(t, c.Main, adds(bobSees))
	clock.Advance(5 * time.Second)
	c.Region("eu-west").Link.SetCut(true)
	mustWrite(t, c.Main, removes(bobSees))
	clock.Advance(30 * time.Second)
	if d := check(t, c, "eu-west", bobSees, ""); !d.Allowed {
		t.Error("without a token, half a minute old is accepted")
	}
	clock.Advance(40 * time.Second)
	_, err := c.Check(ctx0, "eu-west", request(bobSees, ""))
	wantErr(t, err, ErrMainCut)
	c.Region("eu-west").Link.SetCut(false)
	clock.Advance(2 * time.Second)
	if d := check(t, c, "eu-west", bobSees, ""); d.Allowed {
		t.Error("bob was removed long ago")
	}
}

func TestMainRegionWithoutReplicaNewsAsksTheMainStore(t *testing.T) {
	c, clock := lab(t, ClusterConfig{})
	mustWrite(t, c.Main, adds(bobSees))
	clock.OnMove(nil) // nobody pumps: no replica has heard anything yet
	if d := check(t, c, "us-east", bobSees, ""); !d.Allowed || d.Version != 1 {
		t.Errorf("%+v", d)
	}
	token := c.Tokens.Issue(Snapshot{1, clock.Now()})
	if d := check(t, c, "eu-west", bobSees, token); !d.Allowed || d.Region != "us-east" {
		t.Errorf("%+v", d)
	}
}

func TestReadAndExpand(t *testing.T) {
	c, clock := lab(t, ClusterConfig{})
	token := c.Tokens.Issue(mustWrite(t, c.Main, adds(bobSees, "doc:x#viewer@group:g#member")))
	s := c.Server("us-east", obj(t, "doc:x"))
	clock.Advance(time.Second)
	q := ReadRequest{Object: obj(t, "doc:x"), Relation: "viewer", Token: token}
	got, err := s.Read(ctx0, q)
	if err != nil || len(got.Tuples) != 2 || got.Tuples[0].String() != "doc:x#viewer@group:g#member" || got.Token == "" {
		t.Errorf("%+v %v", got, err)
	}
	tree, err := s.Expand(ctx0, q)
	if err != nil || tree.Tree.Rule != "exclusion" || tree.Token == "" {
		t.Errorf("%+v %v", tree, err)
	}
	for want, bad := range map[*Error]ReadRequest{ErrBadRequest: {Object: q.Object, Relation: "reader"}, ErrBadToken: {Object: q.Object, Relation: "viewer", Token: "x"}} {
		_, err := s.Read(ctx0, bad)
		wantErr(t, err, want)
		_, err = s.Expand(ctx0, bad)
		wantErr(t, err, want)
	}
	far := c.Server("ap-south", obj(t, "doc:x"))
	_, err = far.Read(ctx0, q) // two seconds behind
	wantErr(t, err, errBehind)
	if err := c.Break(LabRequest{Do: "store-down"}); err != nil {
		t.Fatal(err)
	}
	fresh := c.Servers["us-east"][0]
	if fresh == s {
		fresh = c.Servers["us-east"][1]
	}
	_, err = fresh.Read(ctx0, ReadRequest{Object: obj(t, "doc:q"), Relation: "viewer"})
	wantErr(t, err, ErrStoreDown)
	_, err = fresh.Expand(ctx0, ReadRequest{Object: obj(t, "doc:q"), Relation: "viewer"})
	wantErr(t, err, ErrStoreDown)
}

func TestDecisionLogSaysWhoAskedWhatAndWhy(t *testing.T) {
	var out bytes.Buffer
	c, clock := lab(t, ClusterConfig{Decisions: &out})
	token := c.Tokens.Issue(mustWrite(t, c.Main, adds(bobSees)))
	clock.Advance(5 * time.Second)
	check(t, c, "us-east", bobSees, token)
	_, _ = c.Check(ctx0, "us-east", request(bobSees, "forged"))
	lines := strings.Split(strings.TrimSpace(out.String()), "\n")
	var d Decision
	if err := json.Unmarshal([]byte(lines[0]), &d); err != nil || len(lines) != 2 {
		t.Fatalf("%v in %q", err, out.String())
	}
	if !d.Allowed || d.Version != 1 || d.Needed != 1 || d.User.ID != "bob" || len(d.Why) != 1 || d.Kind != "check" {
		t.Errorf("%+v", d)
	}
	if strings.Contains(out.String(), token) || strings.Contains(out.String(), "forged") {
		t.Error("a token is in the log")
	}
	if got := c.Log.Recent(); len(got) != 2 || got[1].Refused != "bad_token" {
		t.Errorf("%+v", got)
	}
	if n := c.Log.Counts(); n[[2]string{"allowed", "store"}] != 1 || n[[2]string{"refused", "bad_token"}] != 1 {
		t.Errorf("%v", n)
	}
}

func TestDecisionLogIsBounded(t *testing.T) {
	l := NewDecisionLog(&bytes.Buffer{}, 3)
	for i := 1; i <= 5; i++ {
		l.Add(Decision{Version: Version(i)})
	}
	got := l.Recent()
	if len(got) != 3 || got[0].Version != 3 || got[2].Version != 5 {
		t.Errorf("%+v", got)
	}
	NewDecisionLog(&bytes.Buffer{}, 0).Add(Decision{})
}

// The index answers for the version of the check or not at all, so turning
// it off changes the work and never the answer.
func TestIndexAndWalkGiveTheSameAnswer(t *testing.T) {
	for source, cfg := range map[string]CheckConfig{SourceIndex: {}, SourceWalk: {NoIndex: true}} {
		c, clock := lab(t, ClusterConfig{Check: cfg})
		mustWrite(t, c.Main, adds("doc:x#viewer@group:a#member", "group:a#member@group:b#member", "group:b#member@user:bob", "doc:y#viewer@group:b#member"))
		clock.Advance(time.Second)
		if d := check(t, c, "us-east", bobSees, ""); !d.Allowed || d.Source != source {
			t.Errorf("%s: %+v", source, d)
		}
		if d := check(t, c, "us-east", "doc:x#viewer@user:zoe", ""); d.Allowed || d.Source != source {
			t.Errorf("%s: %+v", source, d)
		}
		c.Region("us-east").Index.Stop()
		token := c.Tokens.Issue(mustWrite(t, c.Main, removes("group:b#member@user:bob")))
		clock.Advance(time.Second)
		if d := check(t, c, "us-east", bobSees, token); d.Allowed || d.Source != SourceWalk {
			t.Errorf("behind: %+v", d)
		}
	}
}
