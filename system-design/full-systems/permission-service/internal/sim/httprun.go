// The short real run behind make load-test: the whole service on loopback
// ports, with clients that ask, a writer that takes permissions away, and a
// check server that dies halfway. It checks answers, never speed.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"math/rand/v2"
	"net/http"
	"net/http/httptest"
	"sort"
	"sync"
	"sync/atomic"
	"time"

	ps "tutorials/system-design/full-systems/permission-service"
	"tutorials/system-design/full-systems/permission-service/internal/oracle"
)

// HTTPConfig sizes the run.
type HTTPConfig struct {
	Clients  int // that check at the same time
	Requests int // per client
	Removals int // people removed one after the other meanwhile
	Seed     uint64
}

// DefaultHTTPConfig is what make load-test runs.
func DefaultHTTPConfig() HTTPConfig {
	return HTTPConfig{Clients: 16, Requests: 250, Removals: 40, Seed: 1}
}

// HTTPResult is what the run found.
type HTTPResult struct {
	Checks    int
	Refused   int // answers other than 200
	Wrong     int // answers that differ from the oracle at their version, or are older than their token
	LetIn     int // removed people who could open the new content
	Visits    int
	Failovers bool
	P50, P99  time.Duration
	Took      time.Duration
}

// OK reports whether every check passed.
func (r HTTPResult) OK() bool { return r.Refused+r.Wrong+r.LetIn == 0 && r.Failovers }

// Client calls the public API as one app.
type Client struct {
	Base  string
	Login string
	HTTP  *http.Client
}

// Post sends one request from a region and returns the status and the raw
// body.
func (c Client) Post(region, path string, body any) (int, []byte) {
	b, err := json.Marshal(body)
	check(err)
	req, err := http.NewRequest(http.MethodPost, c.Base+path, bytes.NewReader(b))
	check(err)
	req.Header.Set("Authorization", "Bearer "+c.Login)
	req.Header.Set("X-Region", region)
	resp, err := c.HTTP.Do(req)
	check(err)
	defer resp.Body.Close()
	var out bytes.Buffer
	_, err = out.ReadFrom(resp.Body)
	check(err)
	return resp.StatusCode, out.Bytes()
}

// expectOK turns a status other than 200 into an error.
func expectOK(status int, body []byte) error {
	if status != http.StatusOK {
		return fmt.Errorf("status %d: %s", status, body)
	}
	return nil
}

// Check sends a check and returns the status and the answer.
func (c Client) Check(region, path string, q ps.CheckRequest) (int, ps.CheckResponse) {
	status, body := c.Post(region, path, q)
	var out ps.CheckResponse
	check(json.Unmarshal(body, &out))
	return status, out
}

func leaver(i int) ps.Object { return ps.Object{Type: "user", ID: fmt.Sprintf("leaver-%d", i)} }

type seenAnswer struct {
	q      ps.CheckRequest
	status int
	a      ps.CheckResponse
}

// judge counts the answers that were refused and those that are wrong: they
// differ from the oracle at the version they claim, or that version is older
// than the token.
func judge(c *ps.Cluster, seen []seenAnswer) (refused, wrong int) {
	o := oracle.New(c.Schema)
	check(o.Sync(c.Main))
	for _, x := range seen {
		if x.status != http.StatusOK {
			refused++
			continue
		}
		at := x.a.Explain.Version
		ask := ps.Ask{Set: ps.Subject{Object: x.q.Object, Relation: x.q.Relation}, User: x.q.User}
		if o.Allowed(at, ask) != x.a.Allowed || at < must(c.Tokens.Open(x.q.Token)).Version {
			wrong++
		}
	}
	return refused, wrong
}

// RunHTTP starts the service, runs the clients and checks every answer.
func RunHTTP(cfg HTTPConfig) HTTPResult {
	c := must(ps.NewCluster(ps.ClusterConfig{
		Regions: []ps.RegionConfig{{Name: "us-east"}, {Name: "eu-west", Lag: 60 * time.Millisecond, RTT: 5 * time.Millisecond},
			{Name: "ap-south", Lag: 150 * time.Millisecond, RTT: 10 * time.Millisecond}},
		Check:   ps.CheckConfig{Rounding: time.Second},
		Timeout: 20 * time.Second, // a busy machine must not look like a wrong answer
		Apps:    []ps.App{{Name: "docs", Types: []string{"doc", "folder", "group"}, Write: true, Explain: true, Rate: 1e6, Burst: 1e6}},
	}))
	const docs, users, groups = 40, 60, 12
	var setup []ps.Change
	for i := 0; i < users; i++ {
		setup = append(setup, ps.Change{Add: true, Tuple: tuple(members(i%groups), "member", object("user", i), "")})
	}
	for i := 1; i < groups; i++ {
		setup = append(setup, ps.Change{Add: true, Tuple: tuple(members(i/2), "member", members(i), "member")})
	}
	for i := 0; i < docs; i++ {
		setup = append(setup, ps.Change{Add: true, Tuple: tuple(object("doc", i), "viewer", members(i%groups), "member")},
			ps.Change{Add: true, Tuple: tuple(object("doc", i), "owner", object("user", 0), "")})
	}
	for i := 0; i < cfg.Removals; i++ {
		setup = append(setup, ps.Change{Add: true, Tuple: tuple(object("doc", i%docs), "viewer", leaver(i), "")})
	}
	must(c.Main.Write(context.Background(), unique(setup), nil))
	check(c.Start())
	defer c.Stop()
	front := httptest.NewServer(c.Handler())
	defer front.Close()
	client := Client{front.URL, c.Logins.Issue("docs", time.Hour), &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: 2 * cfg.Clients}}}
	defer client.HTTP.CloseIdleConnections()
	regions := []string{"us-east", "eu-west", "ap-south"}
	time.Sleep(300 * time.Millisecond) // let the first commit reach every region

	var res HTTPResult
	tokens := make([]atomic.Value, docs)
	for i := range tokens {
		tokens[i].Store("")
	}
	var mu sync.Mutex
	var seen []seenAnswer
	var times []float64
	start := time.Now()
	var wg sync.WaitGroup
	for n := 0; n < cfg.Clients; n++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			r := rand.New(rand.NewPCG(cfg.Seed, uint64(n)))
			for i := 0; i < cfg.Requests; i++ {
				if n == 0 && i == cfg.Requests/2 {
					check(c.Kill("eu-west", 0))
				}
				d := r.IntN(docs)
				q := ps.CheckRequest{Object: object("doc", d), Relation: "viewer", User: object("user", r.IntN(users)), Explain: true, Token: tokens[d].Load().(string)}
				began := time.Now()
				status, a := client.Check(regions[r.IntN(3)], "/v1/check", q)
				took := Millis(time.Since(began))
				mu.Lock()
				seen = append(seen, seenAnswer{q, status, a})
				times = append(times, took)
				mu.Unlock()
			}
		}()
	}
	// The writer: remove somebody, save new content, and let them try.
	for i := 0; i < cfg.Removals; i++ {
		d, who := object("doc", i%docs), leaver(i)
		check(expectOK(client.Post(regions[i%3], "/v1/write", ps.WriteRequest{Remove: []ps.Tuple{tuple(d, "viewer", who, "")}})))
		_, content := client.Check(regions[i%3], "/v1/content-check", ps.CheckRequest{Object: d, Relation: "editor", User: object("user", 0)})
		tokens[i%docs].Store(content.Token)
		for _, region := range regions {
			res.Visits++
			_, a := client.Check(region, "/v1/check", ps.CheckRequest{Object: d, Relation: "viewer", User: who, Token: content.Token})
			res.LetIn += One(a.Allowed)
		}
	}
	wg.Wait()
	res.Took = time.Since(start)
	res.Checks, res.Failovers = len(seen), c.Failovers() > 0
	res.Refused, res.Wrong = judge(c, seen)
	sort.Float64s(times)
	res.P50 = time.Duration(Percentile(times, 50) * float64(time.Millisecond))
	res.P99 = time.Duration(Percentile(times, 99) * float64(time.Millisecond))
	return res
}

// String writes the result for the terminal.
func (r HTTPResult) String() string {
	verdict := "PASS"
	if !r.OK() {
		verdict = "FAIL"
	}
	return fmt.Sprintf(`checks answered                                   %d
refused                                           %d
answers that differ from the oracle               %d
removed people let in to new content              %d of %d visits
a check server died and the ring moved on         %v
speed on this machine (not checked)               %.0f checks/s, p50 %v, p99 %v
%s
`, r.Checks, r.Refused, r.Wrong, r.LetIn, r.Visits, r.Failovers, float64(r.Checks)/r.Took.Seconds(), r.P50, r.P99, verdict)
}
