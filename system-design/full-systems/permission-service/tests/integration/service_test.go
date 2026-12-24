//go:build integration

// The running service over HTTP while things break.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	ps "tutorials/system-design/full-systems/permission-service"
	"tutorials/system-design/full-systems/permission-service/internal/sim"
)

// service is the running cluster with a client for the public port.
type service struct {
	*ps.Cluster
	t    *testing.T
	docs sim.Client
	dir  sim.Client
}

func start(t *testing.T, check ps.CheckConfig) *service {
	t.Helper()
	c, err := ps.NewCluster(ps.ClusterConfig{
		Regions: []ps.RegionConfig{{Name: "us-east"}, {Name: "eu-west", Lag: 100 * time.Millisecond, RTT: 5 * time.Millisecond}, {Name: "ap-south", Lag: 200 * time.Millisecond, RTT: 10 * time.Millisecond}},
		Check:   check,
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := c.Start(); err != nil {
		t.Fatal(err)
	}
	front := httptest.NewServer(c.Handler())
	t.Cleanup(func() { front.Close(); c.Stop() })
	client := func(app string) sim.Client {
		return sim.Client{Base: front.URL, Login: c.Logins.Issue(app, time.Hour), HTTP: front.Client()}
	}
	return &service{c, t, client("docs"), client("directory")}
}

var regions = []string{"us-east", "eu-west", "ap-south"}

func tuples(list ...string) []ps.Tuple {
	var out []ps.Tuple
	for _, s := range list {
		out = append(out, ps.MustTuple(s))
	}
	return out
}

func request(q, token string) ps.CheckRequest {
	t := ps.MustTuple(q)
	return ps.CheckRequest{Object: t.Object, Relation: t.Relation, User: t.Subject.Object, Token: token, Explain: true}
}

func (s *service) write(c sim.Client, q ps.WriteRequest) string {
	s.t.Helper()
	status, body := c.Post("us-east", "/v1/write", q)
	var w ps.WriteResponse
	if err := json.Unmarshal(body, &w); err != nil || status != 200 {
		s.t.Fatalf("write: %d %s", status, body)
	}
	return w.Token
}

func (s *service) content(doc string) string {
	s.t.Helper()
	status, a := s.docs.Check("us-east", "/v1/content-check", request(doc+"#editor@user:alice", ""))
	if status != 200 || a.Token == "" {
		s.t.Fatalf("content check: %d %+v", status, a)
	}
	return a.Token
}

func (s *service) check(region, q, token string) ps.CheckResponse {
	s.t.Helper()
	status, a := s.docs.Check(region, "/v1/check", request(q, token))
	if status != 200 {
		s.t.Fatalf("%s in %s: status %d", q, region, status)
	}
	return a
}

func eventually(t *testing.T, what string, ok func() bool) {
	t.Helper()
	for end := time.Now().Add(20 * time.Second); !ok(); time.Sleep(5 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatalf("still not: %s", what)
		}
	}
}

func (s *service) everywhere(v ps.Version) {
	s.t.Helper()
	eventually(s.t, "the commit has reached every region", func() bool {
		for _, r := range s.Regions {
			if p, err := r.Position(); err != nil || p.Version < v || r.Index.Stats().Applied < v {
				return false
			}
		}
		return true
	})
}

const company = "doc:roadmap#viewer@user:bob"

func (s *service) seed() {
	s.write(s.dir, ps.WriteRequest{Add: tuples("group:eng#member@group:backend#member", "group:backend#member@user:bob")})
	s.write(s.docs, ps.WriteRequest{Add: tuples("folder:plans#viewer@group:eng#member", "doc:roadmap#parent@folder:plans", "doc:roadmap#owner@user:alice")})
	s.everywhere(2)
}

// The store goes away. What is cached and new enough is still answered,
// everything else is refused with a reason, nothing is ever allowed by
// mistake, and after the outage the service recovers by itself.
func TestStoreOutage(t *testing.T) {
	s := start(t, ps.CheckConfig{Rounding: 50 * time.Millisecond, OpenFor: 100 * time.Millisecond, Failures: 2, LocalRead: 50 * time.Millisecond, MainRead: 50 * time.Millisecond})
	s.seed()
	token := s.content("doc:roadmap")
	if a := s.check("us-east", company, token); !a.Allowed {
		t.Fatal("bob may view it")
	}
	if err := s.Break(ps.LabRequest{Do: "store-hang"}); err != nil {
		t.Fatal(err)
	}
	if a := s.check("us-east", company, token); !a.Allowed || !strings.Contains(a.Explain.Source, "cache") {
		t.Errorf("a cached answer that is new enough: %+v", a.Explain)
	}
	reasons := map[string]int{}
	for i := 0; i < 12; i++ {
		status, body := s.docs.Post(regions[i%3], "/v1/check", request(fmt.Sprintf("doc:unknown-%d#viewer@user:bob", i), ""))
		var r ps.Refusal
		if err := json.Unmarshal(body, &r); err != nil || status != 503 || r.Allowed {
			t.Fatalf("%d %s", status, body)
		}
		reasons[r.Reason]++
	}
	if reasons["breaker_open"] == 0 {
		t.Errorf("the breaker never opened: %v", reasons)
	}
	if status, body := s.docs.Post("us-east", "/v1/content-check", request("doc:roadmap#editor@user:alice", "")); status != 503 {
		t.Errorf("a content check without a store: %d %s", status, body)
	}
	if err := s.Break(ps.LabRequest{Do: "store-up"}); err != nil {
		t.Fatal(err)
	}
	eventually(t, "every region answers again", func() bool {
		for i, r := range regions {
			if status, a := s.docs.Check(r, "/v1/check", request(fmt.Sprintf("doc:later-%d#viewer@user:bob", i), "")); status != 200 || a.Allowed {
				return false
			}
		}
		return true
	})
}

// The index stops. Groups are walked instead, removals count at once, and
// the index takes over again when it is back, even if the log it needs is
// gone.
func TestIndexStoppedAndRestarted(t *testing.T) {
	s := start(t, ps.CheckConfig{})
	s.seed()
	if a := s.check("us-east", company, ""); !a.Allowed || a.Explain.Source != ps.SourceIndex {
		t.Fatalf("%+v", a.Explain)
	}
	for _, r := range s.Regions {
		r.Index.Stop()
	}
	token := s.write(s.dir, ps.WriteRequest{Remove: tuples("group:backend#member@user:bob")})
	for i, r := range regions {
		if a := s.check(r, company, token); a.Allowed {
			t.Errorf("%s: bob is still in the group", r)
		}
		eventually(t, "the removal is here", func() bool { p, err := s.Regions[i].Position(); return err == nil && p.Version >= 3 })
		if a := s.check(r, "doc:roadmap#viewer@user:zoe", token); a.Allowed || a.Explain.Source != ps.SourceWalk || a.Explain.Region != r {
			t.Errorf("%s: %v %+v", r, a.Allowed, a.Explain)
		}
	}
	if err := s.Break(ps.LabRequest{Do: "lose-log"}); err != nil {
		t.Fatal(err)
	}
	for _, r := range s.Regions {
		r.Index.Start()
	}
	token = s.write(s.dir, ps.WriteRequest{Add: tuples("group:eng#member@user:bob")})
	s.everywhere(4)
	for _, r := range regions {
		if a := s.check(r, company, token); !a.Allowed || a.Explain.Source != ps.SourceIndex || a.Explain.Region != r {
			t.Errorf("%s: %v %+v", r, a.Allowed, a.Explain)
		}
	}
}

// Check servers die while people work. The ring moves on, every request is
// answered, and every answer is right.
func TestCheckServersKilledUnderLoad(t *testing.T) {
	s := start(t, ps.CheckConfig{Rounding: 100 * time.Millisecond})
	s.seed()
	var wg sync.WaitGroup
	var served atomic.Int64
	var killed atomic.Bool
	for n := 0; n < 8; n++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := 0; i < 100; i++ {
				q, want := company, true
				if i%2 == 1 {
					q, want = fmt.Sprintf("doc:%d-%d#viewer@user:bob", n, i), false
				}
				if status, a := s.docs.Check(regions[i%3], "/v1/check", request(q, "")); status != 200 || a.Allowed != want {
					t.Errorf("%s: %d %v", q, status, a.Allowed)
				}
				if served.Add(1) == 200 && killed.CompareAndSwap(false, true) {
					for _, r := range regions {
						for _, i := range []int{0, 1} {
							if err := s.Kill(r, i); err != nil {
								t.Error(err)
							}
						}
					}
				}
			}
		}()
	}
	wg.Wait()
	if s.Failovers() == 0 {
		t.Error("nobody noticed that servers died")
	}
	if err := s.Revive("us-east", 0); err != nil {
		t.Fatal(err)
	}
	if a := s.check("us-east", company, ""); !a.Allowed {
		t.Error("after the restart")
	}
}

// A region loses its link to the main region. Checks that need something
// newer than it has are refused there, others go on with what it knows, and
// writes from there fail.
func TestRegionCutOff(t *testing.T) {
	s := start(t, ps.CheckConfig{Rounding: 20 * time.Millisecond})
	s.seed()
	if err := s.Break(ps.LabRequest{Do: "cut", Region: "ap-south"}); err != nil {
		t.Fatal(err)
	}
	s.write(s.dir, ps.WriteRequest{Remove: tuples("group:backend#member@user:bob")})
	token := s.content("doc:roadmap")
	for _, r := range regions[:2] {
		if a := s.check(r, company, token); a.Allowed {
			t.Errorf("bob opens the new content in %s", r)
		}
	}
	status, body := s.docs.Post("ap-south", "/v1/check", request(company, token))
	if status != 503 || !strings.Contains(string(body), `"allowed":false,"reason":"main_unreachable"`) {
		t.Errorf("cut off: %d %s", status, body)
	}
	if a := s.check("ap-south", company, ""); !a.Allowed || a.Explain.Version != 2 {
		t.Errorf("content from before the removal, no token: %+v", a.Explain)
	}
	if status, _ := s.docs.Post("ap-south", "/v1/write", ps.WriteRequest{Add: tuples("doc:roadmap#viewer@user:eve")}); status != 503 {
		t.Errorf("a write went through: %d", status)
	}
	if err := s.Break(ps.LabRequest{Do: "repair", Region: "ap-south"}); err != nil {
		t.Fatal(err)
	}
	if a := s.check("ap-south", company, token); a.Allowed {
		t.Error("after the repair bob opens the new content")
	}
}

func TestLoginsAtTheGateway(t *testing.T) {
	s := start(t, ps.CheckConfig{})
	s.seed()
	other, err := ps.NewKeyRing("login", "dev", ps.RandomSecret())
	if err != nil {
		t.Fatal(err)
	}
	for name, login := range map[string]string{"expired": s.Logins.Issue("docs", -time.Minute), "forged with another key": ps.NewLogins(other, ps.RealClock()).Issue("docs", time.Hour),
		"a freshness token": s.content("doc:roadmap"), "nothing": ""} {
		c := s.docs
		c.Login = login
		for _, path := range []string{"/v1/check", "/v1/content-check", "/v1/read", "/v1/expand", "/v1/write", "/v1/watch"} {
			if status, body := c.Post("us-east", path, request(company, "")); status != 401 || strings.Contains(string(body), "true") {
				t.Errorf("%s at %s: %d %s", name, path, status, body)
			}
		}
	}
	// An app that may not use a type does not even learn whether it exists.
	for q, want := range map[string]int{"group:eng#member@user:bob": 403, "payroll:x#viewer@user:bob": 403} {
		if status, _ := s.docs.Post("us-east", "/v1/check", request(q, "")); status != want {
			t.Errorf("%s: %d", q, status)
		}
	}
	if status, _ := s.docs.Post("us-east", "/v1/write", ps.WriteRequest{Add: tuples("group:eng#member@user:eve")}); status != 403 {
		t.Errorf("the docs app writes groups: %d", status)
	}
}

// Two people edit the sharing of one document at once: the second one is
// told to look again. And a watcher sees every commit once, in order.
func TestWritersAndWatchers(t *testing.T) {
	s := start(t, ps.CheckConfig{})
	s.seed()
	status, body := s.docs.Post("us-east", "/v1/read", ps.ReadRequest{Object: ps.Object{Type: "doc", ID: "roadmap"}, Relation: "viewer"})
	var seen ps.ReadResponse
	if err := json.Unmarshal(body, &seen); err != nil || status != http.StatusOK {
		t.Fatalf("%d %s", status, body)
	}
	edit := func(who string) int {
		status, _ := s.docs.Post("eu-west", "/v1/write", ps.WriteRequest{Add: tuples("doc:roadmap#viewer@user:" + who),
			If: ps.WriteConditions{Unchanged: []ps.Unchanged{{Object: ps.Object{Type: "doc", ID: "roadmap"}, Since: seen.Token}}}})
		return status
	}
	if a, b := edit("ann"), edit("zoe"); a != 200 || b != 409 {
		t.Errorf("first edit %d, second %d", a, b)
	}
	done := make(chan []string)
	go func() {
		var got []string
		token := seen.Token
		for len(got) < 6 {
			_, body := s.docs.Post("ap-south", "/v1/watch", ps.WatchRequest{Token: token, WaitMs: 5000})
			var w ps.WatchResponse
			if err := json.Unmarshal(body, &w); err != nil || w.Token == "" {
				t.Errorf("%s", body)
				break
			}
			for _, e := range w.Events {
				got = append(got, e.Changes[0].Tuple.String())
			}
			token = w.Token
		}
		done <- got
	}()
	for i := 0; i < 5; i++ {
		s.write(s.docs, ps.WriteRequest{Add: tuples(fmt.Sprintf("doc:new-%d#owner@user:ann", i))})
		s.write(s.dir, ps.WriteRequest{Add: tuples(fmt.Sprintf("group:new-%d#member@user:ann", i))}) // not for this watcher
	}
	want := "doc:roadmap#viewer@user:ann doc:new-0#owner@user:ann doc:new-1#owner@user:ann doc:new-2#owner@user:ann doc:new-3#owner@user:ann doc:new-4#owner@user:ann"
	if got := strings.Join(<-done, " "); got != want {
		t.Errorf("%s", got)
	}
}
