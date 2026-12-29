// Tests for the gateway and the running cluster over HTTP: rights, limits, signed calls, dying servers, metrics.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestClusterRefusesABadConfiguration(t *testing.T) {
	if _, err := NewCluster(ClusterConfig{Regions: []RegionConfig{{Name: "a"}, {Name: "a"}}}); err == nil {
		t.Error("two regions with one name")
	}
	if _, err := NewCluster(ClusterConfig{Apps: []App{{Name: "x", Types: []string{"robot"}}}}); err == nil {
		t.Error("an app for a type that does not exist")
	}
	// Both names are read back from signed text, in which a space ends them.
	if _, err := NewCluster(ClusterConfig{StoreName: "my store"}); err == nil {
		t.Error("a store whose tokens can never be read back")
	}
	if _, err := NewCluster(ClusterConfig{Apps: []App{{Name: "my app"}}}); err == nil {
		t.Error("an app whose logins can never be read back")
	}
}

func TestBreak(t *testing.T) {
	c, _ := lab(t, ClusterConfig{})
	eu := c.Region("eu-west")
	for _, do := range []string{"cut", "repair", "index-stop", "index-start", "lose-log", "store-hang", "store-up"} {
		if err := c.Break(LabRequest{Do: do, Region: "eu-west"}); err != nil {
			t.Errorf("%s: %v", do, err)
		}
	}
	if eu.Link.Cut() || eu.Index.stopped || c.Main.LogLen() != 0 {
		t.Error("not repaired")
	}
	for _, bad := range []LabRequest{{Do: "cut"}, {Do: "explode", Region: "eu-west"}, {Do: "kill", Region: "eu-west", Server: 9}, {Do: "revive", Region: "mars"}} {
		wantErr(t, c.Break(bad), ErrBadRequest)
	}
}

// front is a running cluster with its gateway on a loopback port.
type front struct {
	*Cluster
	t   *testing.T
	url string
}

func serve(t *testing.T, cfg ClusterConfig) front {
	t.Helper()
	if cfg.Regions == nil {
		cfg.Regions = []RegionConfig{{Name: "us-east"}, {Name: "eu-west", Lag: 20 * time.Millisecond, RTT: time.Millisecond}}
	}
	c, err := NewCluster(cfg)
	if err != nil {
		t.Fatal(err)
	}
	if err := c.Start(); err != nil {
		t.Fatal(err)
	}
	s := httptest.NewServer(c.Handler())
	t.Cleanup(func() { s.Close(); c.Stop() })
	return front{c, t, s.URL}
}

func (f front) do(login, region, path, body string) (int, string) {
	f.t.Helper()
	req, _ := http.NewRequest("POST", f.url+path, strings.NewReader(body))
	if login != "" {
		req.Header.Set("Authorization", "Bearer "+login)
	}
	req.Header.Set("X-Region", region)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		f.t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, string(b)
}

func (f front) as(app, region, path, body string) (int, string) {
	f.t.Helper()
	return f.do(f.Logins.Issue(app, time.Minute), region, path, body)
}

func TestGatewayRoutes(t *testing.T) {
	f := serve(t, ClusterConfig{})
	status, body := f.as("docs", "eu-west", "/v1/write", `{"add":["`+bobSees+`","`+aliceOwn+`"]}`)
	var w WriteResponse
	if err := json.Unmarshal([]byte(body), &w); err != nil || status != 200 {
		t.Fatalf("%d %s", status, body)
	}
	for _, x := range []struct {
		app, region, path, body string
		status                  int
		want                    string
	}{
		{"docs", "eu-west", "/v1/check", `{"object":"doc:x","relation":"viewer","user":"user:bob","token":"` + w.Token + `"}`, 200, `{"allowed":true}`},
		{"docs", "nowhere", "/v1/check", `{"object":"doc:x","relation":"viewer","user":"user:zoe"}`, 200, `{"allowed":false}`},
		{"docs", "us-east", "/v1/check", `{"object":"doc:x","relation":"viewer","user":"user:bob","explain":true,"token":"` + w.Token + `"}`, 200, `"why":["doc:x#viewer: stored for user:bob"]`},
		{"docs", "eu-west", "/v1/content-check", `{"object":"doc:x","relation":"editor","user":"user:alice"}`, 200, `{"allowed":true,"token":"`},
		{"docs", "eu-west", "/v1/content-check", `{"object":"doc:x","relation":"editor","user":"user:bob"}`, 200, `{"allowed":false}`},
		{"docs", "eu-west", "/v1/read", `{"object":"doc:x","relation":"viewer","token":"` + w.Token + `"}`, 200, `{"tuples":["` + bobSees + `"],"token":"`},
		{"docs", "us-east", "/v1/expand", `{"object":"doc:x","relation":"owner"}`, 200, `"subjects":["user:alice"]`},
		{"docs", "us-east", "/v1/watch", `{"wait_ms":-5}`, 200, `{"events":[],"token":"`},
		// What an app may not do, and what makes no sense.
		{"search", "us-east", "/v1/write", `{"add":["` + bobSees + `"]}`, 403, `"reason":"forbidden"`},
		{"search", "us-east", "/v1/check", `{"object":"folder:x","relation":"viewer","user":"user:bob"}`, 403, `may not use type`},
		{"search", "us-east", "/v1/check", `{"object":"doc:x","relation":"viewer","user":"user:bob","explain":true}`, 403, `may not ask for reasons`},
		{"search", "us-east", "/v1/expand", `{"object":"doc:x","relation":"viewer"}`, 403, `may not ask for reasons`},
		{"docs", "us-east", "/v1/expand", `{"relation":"viewer"}`, 400, `object is needed`},
		{"docs", "us-east", "/v1/write", `{"add":["group:eng#member@user:bob"]}`, 403, `may not use type`},
		{"docs", "us-east", "/v1/write", `{"add":["` + bobSees + `"],"if":{"exists":["group:eng#member@user:bob"]}}`, 403, `may not use type`},
		{"docs", "us-east", "/v1/watch", `{"types":["group"]}`, 403, `may not use type`},
		{"docs", "us-east", "/v1/check", `{"relation":"viewer"}`, 400, `object and user are needed`},
		{"docs", "us-east", "/v1/read", `{"relation":"viewer"}`, 400, `object is needed`},
		{"docs", "us-east", "/v1/check", `{"object":"doc:x","relation":"viewer","user":"user:bob","token":"made-up"}`, 400, `"allowed":false,"reason":"bad_token"`},
		{"docs", "us-east", "/v1/check", strings.Repeat("x", maxBody+1), 413, `"reason":"too_large"`},
		{"docs", "us-east", "/v1/write", `{"remove":["` + bobSees + `"],"if":{"absent":["` + bobSees + `"]}}`, 409, `"reason":"precondition_failed"`},
		{"docs", "us-east", "/v1/lab", `{}`, 404, ``},
	} {
		if status, body := f.as(x.app, x.region, x.path, x.body); status != x.status || !strings.Contains(body, x.want) {
			t.Errorf("%s %s %.80s: %d %s", x.app, x.path, x.body, status, body)
		}
	}
	for name, login := range map[string]string{"none": "", "forged": "k1.abc.def", "expired": f.Logins.Issue("docs", -time.Second), "unknown app": f.Logins.Issue("ghost", time.Minute)} {
		status, body := f.do(login, "", "/v1/check", `{"object":"doc:x","relation":"viewer","user":"user:bob"}`)
		if status != 401 || !strings.Contains(body, `"allowed":false,"reason":"login","error":"a valid login token is needed"`) {
			t.Errorf("%s: %d %s", name, status, body)
		}
	}
	resp, err := http.Get(f.url + "/health")
	if err != nil || resp.StatusCode != 200 {
		t.Errorf("health: %v", err)
	}
	resp.Body.Close()
}

func TestRequestIDsAndTheRequestLog(t *testing.T) {
	var out bytes.Buffer
	log := newLockedWriter(&out)
	f := serve(t, ClusterConfig{Requests: jsonLogger(log), Decisions: log})
	login := f.Logins.Issue("docs", time.Minute)
	for _, id := range []string{"my-id-1", "no good id"} {
		req, _ := http.NewRequest("POST", f.url+"/v1/check", strings.NewReader(`{"object":"doc:x","relation":"viewer","user":"user:bob"}`))
		req.Header.Set("Authorization", "Bearer "+login)
		req.Header.Set(HeaderRequestID, id)
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		if got := resp.Header.Get(HeaderRequestID); (got == id) != (id == "my-id-1") || got == "" {
			t.Errorf("sent %q, got %q", id, got)
		}
	}
	text := log.String()
	if strings.Count(text, `"request_id":"my-id-1"`) != 2 || !strings.Contains(text, `"app":"docs"`) {
		t.Errorf("the request and its decision carry the id:\n%s", text)
	}
	if strings.Contains(text, login) {
		t.Error("the login token is in the log")
	}
}

func TestRateLimitPerApp(t *testing.T) {
	f := serve(t, ClusterConfig{Apps: []App{{Name: "small", Types: []string{"doc"}, Rate: 0.001, Burst: 2}, {Name: "other", Types: []string{"doc"}}}})
	body := `{"object":"doc:x","relation":"viewer","user":"user:bob"}`
	var got []int
	for i := 0; i < 3; i++ {
		s, _ := f.as("small", "", "/v1/check", body)
		got = append(got, s)
	}
	s, _ := f.as("other", "", "/v1/check", body)
	if fmt.Sprint(got, s) != "[200 200 429] 200" {
		t.Errorf("%v, another app %d", got, s)
	}
}

func TestServersRefuseUnsignedCalls(t *testing.T) {
	f := serve(t, ClusterConfig{})
	for _, x := range []*target{f.gateway.checks["us-east"][0], f.gateway.writer} {
		for _, path := range []string{"/v1/check", "/v1/content-check", "/v1/read", "/v1/expand", "/v1/write", "/v1/watch"} {
			resp, err := http.Post(*x.url.Load()+path, "application/json", strings.NewReader(`{}`))
			if err != nil {
				t.Fatal(err)
			}
			resp.Body.Close()
			if resp.StatusCode != 401 && resp.StatusCode != 404 {
				t.Errorf("%s: %d", path, resp.StatusCode)
			}
		}
		resp, _ := http.Post(*x.url.Load()+"/v1/check", "application/json", strings.NewReader(strings.Repeat("x", maxBody+1)))
		resp.Body.Close()
		if resp.StatusCode != 413 && resp.StatusCode != 404 {
			t.Errorf("a huge body: %d", resp.StatusCode)
		}
	}
}

// A server behind the gateway checks what it gets once more.
func TestServersValidateSignedCalls(t *testing.T) {
	c, _ := lab(t, ClusterConfig{Clock: RealClock()})
	keys := ring(t, "hop")
	sign := NewHop(keys, RealClock())
	for path, h := range map[string]http.Handler{"/v1/check": c.Servers["us-east"][0].Handler(NewHop(keys, RealClock())), "/v1/read": c.Servers["us-east"][0].Handler(NewHop(keys, RealClock())),
		"/v1/expand": c.Servers["us-east"][0].Handler(NewHop(keys, RealClock())), "/v1/write": c.Writer.Handler(NewHop(keys, RealClock())), "/v1/watch": c.Writer.Handler(NewHop(keys, RealClock()))} {
		r := httptest.NewRequest("POST", path, strings.NewReader("nonsense"))
		sign.Sign(r, []byte("nonsense"), "docs", time.Second)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code != 400 {
			t.Errorf("%s: %d %s", path, w.Code, w.Body)
		}
	}
}

func TestKillAndRevive(t *testing.T) {
	f := serve(t, ClusterConfig{})
	owner := f.ring.Order("doc:x")[0]
	body := `{"object":"doc:x","relation":"viewer","user":"user:bob","explain":true}`
	_, before := f.as("docs", "", "/v1/check", body)
	if !strings.Contains(before, fmt.Sprintf(`"server":"us-east-%d"`, owner)) {
		t.Errorf("%s", before)
	}
	if err := f.Kill("us-east", owner); err != nil {
		t.Fatal(err)
	}
	if err := f.Kill("us-east", owner); err != nil {
		t.Errorf("killed twice: %v", err)
	}
	next := f.ring.Order("doc:x")[1]
	for i := 0; i < 2; i++ {
		if status, after := f.as("docs", "", "/v1/check", body); status != 200 || !strings.Contains(after, fmt.Sprintf(`"server":"us-east-%d"`, next)) {
			t.Errorf("%d %s", status, after)
		}
	}
	if f.Failovers() != 1 { // the second call knew already
		t.Errorf("%d failovers", f.Failovers())
	}
	for i := 0; i < 3; i++ {
		if err := f.Kill("us-east", i); err != nil {
			t.Fatal(err)
		}
	}
	if status, body := f.as("docs", "", "/v1/check", body); status != 503 || !strings.Contains(body, `"reason":"no_server"`) {
		t.Errorf("%d %s", status, body)
	}
	if status, _ := f.as("docs", "eu-west", "/v1/content-check", `{"object":"doc:x","relation":"editor","user":"user:bob"}`); status != 503 {
		t.Errorf("a content check without the main region's servers: %d", status)
	}
	if err := f.Revive("us-east", owner); err != nil {
		t.Fatal(err)
	}
	if status, body := f.as("docs", "", "/v1/check", body); status != 200 {
		t.Errorf("%d %s", status, body)
	}
}

func TestLab(t *testing.T) {
	f := serve(t, ClusterConfig{Lab: true})
	if status, body := f.as("operator", "", "/v1/lab", `{"do":"cut","region":"eu-west"}`); status != 200 || !f.Region("eu-west").Link.Cut() {
		t.Errorf("%d %s", status, body)
	}
	for _, x := range []struct {
		app, body string
		status    int
	}{{"docs", `{"do":"store-down"}`, 403}, {"operator", `{"do":"nothing"}`, 400}, {"operator", `nonsense`, 400}, {"operator", strings.Repeat("x", maxBody+1), 413}} {
		if status, body := f.as(x.app, "", "/v1/lab", x.body); status != x.status {
			t.Errorf("%s: %d %s", x.app, status, body)
		}
	}
	if status, _ := f.as("docs", "eu-west", "/v1/write", `{"add":["`+bobSees+`"]}`); status != 503 {
		t.Errorf("a write from a region that is cut off: %d", status)
	}
}

func TestRequestTimeoutIsARefusal(t *testing.T) {
	f := serve(t, ClusterConfig{Timeout: 50 * time.Millisecond, Check: CheckConfig{LocalRead: time.Minute, MainRead: time.Minute, NoHedge: true}})
	if err := f.Break(LabRequest{Do: "store-hang"}); err != nil {
		t.Fatal(err)
	}
	status, body := f.as("docs", "", "/v1/check", `{"object":"doc:x","relation":"viewer","user":"user:bob"}`)
	if status != 503 || !strings.Contains(body, `"allowed":false,"reason":"deadline"`) {
		t.Errorf("%d %s", status, body)
	}
}

func TestMetrics(t *testing.T) {
	f := serve(t, ClusterConfig{})
	_, body := f.as("docs", "us-east", "/v1/write", `{"add":["`+bobSees+`"]}`)
	var w WriteResponse
	if err := json.Unmarshal([]byte(body), &w); err != nil {
		t.Fatal(err)
	}
	f.as("docs", "us-east", "/v1/check", `{"object":"doc:x","relation":"viewer","user":"user:bob","token":"`+w.Token+`"}`)
	eventually(t, "the index has version 1", func() bool { return f.Region("us-east").Index.Stats().Applied == 1 })
	resp, err := http.Get(f.url + "/metrics")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	for _, want := range []string{
		`gateway_requests_total{route="/v1/check",status="200"} 1`, `gateway_request_seconds_bucket{le="+Inf"} 2`, `gateway_request_seconds_count 2`,
		`gateway_failovers_total 0`, `permission_breaker_state{server="us-east-0",to="replicas"} 0`, `permission_tuple_reads_total{region="us-east",how="store"}`,
		`permission_version{region="us-east"} 1`, `permission_index_version{region="us-east"} 1`, `permission_log_records 1`,
		"# TYPE permission_decisions_total counter", `permission_decisions_total{answer="allowed",from="store"} 1`,
	} {
		if !strings.Contains(string(b), want) {
			t.Errorf("no %s in\n%s", want, b)
		}
	}
}

// A server that accepts the call and then says nothing costs the request its
// time limit and ends in a refusal.
func TestSilentServer(t *testing.T) {
	f := serve(t, ClusterConfig{Timeout: 50 * time.Millisecond})
	silent := httptest.NewServer(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		_, _ = io.Copy(io.Discard, r.Body)
		<-r.Context().Done()
	}))
	defer silent.Close()
	for _, x := range f.gateway.checks["us-east"] {
		x.url.Store(&silent.URL)
	}
	status, body := f.as("docs", "", "/v1/check", `{"object":"doc:x","relation":"viewer","user":"user:bob"}`)
	if status != 503 || !strings.Contains(body, `"reason":"deadline"`) {
		t.Errorf("%d %s", status, body)
	}
}

// Bug: a server that accepts a call and stays silent used up the whole time
// of every request for its objects, and the next one was never asked.
func TestTheNextServerCoversForASilentOne(t *testing.T) {
	f := serve(t, ClusterConfig{Timeout: 4 * time.Second})
	calls := make(chan bool, 10)
	silent := httptest.NewServer(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		calls <- true
		_, _ = io.Copy(io.Discard, r.Body)
		<-r.Context().Done()
	}))
	defer silent.Close()
	first := f.gateway.order("us-east", "doc:x")[0]
	first.url.Store(&silent.URL)
	body := `{"object":"doc:x","relation":"viewer","user":"user:bob"}`
	for i := 0; i < 5; i++ {
		if status, text := f.as("docs", "", "/v1/check", body); status != 200 {
			t.Errorf("call %d: %d %s", i, status, text)
		}
	}
	if f.Failovers() == 0 || len(calls) == 5 {
		t.Errorf("%d failovers, %d of 5 calls waited for the silent server", f.Failovers(), len(calls))
	}
	// A client that leaves is no reason to skip a server.
	first.down.Store(0)
	for len(calls) > 0 {
		<-calls
	}
	ctx, cancel := context.WithCancel(ctx0)
	go func() { <-calls; cancel() }()
	req, _ := http.NewRequestWithContext(ctx, "POST", f.url+"/v1/check", strings.NewReader(body))
	req.Header.Set("Authorization", "Bearer "+f.Logins.Issue("docs", time.Minute))
	if _, err := http.DefaultClient.Do(req); err == nil {
		t.Error("the client has left")
	}
	eventually(t, "the call is over", func() bool { return f.gateway.stats.total() == 6 })
	if first.down.Load() != 0 {
		t.Error("the server is skipped because a client has left")
	}
}

// An answer that breaks off is no answer: half a tree must not look like a
// whole one.
func TestAnAnswerThatBreaksOffIsNone(t *testing.T) {
	f := serve(t, ClusterConfig{})
	half := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Length", "100")
		_, _ = io.WriteString(w, `{"allowed":true`)
	}))
	defer half.Close()
	f.gateway.order("us-east", "doc:x")[0].url.Store(&half.URL)
	status, body := f.as("docs", "", "/v1/check", `{"object":"doc:x","relation":"viewer","user":"user:bob"}`)
	if status != 200 || body != "{\"allowed\":false}\n" {
		t.Errorf("%d %s", status, body)
	}
}

// Bug: a check that ended at the gateway, because the main region or every
// server was out of reach, was in no decision log and in no decision count.
func TestChecksThatNoServerDecidedAreLoggedToo(t *testing.T) {
	f := serve(t, ClusterConfig{Check: CheckConfig{Rounding: time.Millisecond}})
	eventually(t, "eu-west has heard from the main region", func() bool { _, err := f.Region("eu-west").Position(); return err == nil })
	f.Region("eu-west").Link.SetCut(true)
	token := f.Tokens.Issue(mustWrite(t, f.Main, adds(bobSees)))
	body := `{"object":"doc:x","relation":"viewer","user":"user:bob","token":"` + token + `"}`
	if status, text := f.as("docs", "eu-west", "/v1/check", body); status != 503 {
		t.Fatalf("%d %s", status, text)
	}
	for i := range f.gateway.checks["us-east"] {
		if err := f.Kill("us-east", i); err != nil {
			t.Fatal(err)
		}
	}
	f.as("docs", "us-east", "/v1/content-check", `{"object":"doc:x","relation":"editor","user":"user:bob"}`)
	f.as("docs", "us-east", "/v1/read", `{"object":"doc:x","relation":"editor"}`) // no check, no decision
	got := f.Log.Recent()
	if len(got) != 2 || got[0].Refused != "main_unreachable" || got[0].Region != "eu-west" || got[0].App != "docs" || got[0].RequestID == "" ||
		got[1].Refused != "no_server" || got[1].Kind != "content-check" || got[1].User.ID != "bob" {
		t.Errorf("%+v", got)
	}
	if n := f.Log.Counts()[[2]string{"refused", "main_unreachable"}]; n != 1 {
		t.Errorf("%d counted", n)
	}
}

// Bug: each server knows only the numbers that it has seen itself, so a
// recorded call worked once more on every other check server.
func TestARecordedCallWorksOnNoOtherServer(t *testing.T) {
	f := serve(t, ClusterConfig{})
	body := []byte(`{"object":"doc:x","relation":"viewer","user":"user:bob"}`)
	call := httptest.NewRequest("POST", "/v1/check", nil)
	f.gateway.hop.signFor("us-east-0", call, body, "docs", time.Second)
	var got []int
	for _, i := range []int{0, 0, 1, 2} {
		req, _ := http.NewRequest("POST", *f.gateway.checks["us-east"][i].url.Load()+"/v1/check", bytes.NewReader(body))
		req.Header = call.Header.Clone()
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		got = append(got, resp.StatusCode)
	}
	if fmt.Sprint(got) != "[200 401 401 401]" {
		t.Errorf("%v", got)
	}
}

func TestLabCallsAndPanicsAreInTheRequestLog(t *testing.T) {
	var out bytes.Buffer
	log := newLockedWriter(&out)
	f := serve(t, ClusterConfig{Lab: true, Requests: jsonLogger(log)})
	f.as("operator", "", "/v1/lab", `{"do":"store-up"}`)
	f.gateway.lab = func(LabRequest) error { panic("a mistake") }
	status, body := f.as("operator", "", "/v1/lab", `{"do":"store-up"}`)
	if status != 500 || !strings.Contains(body, `"allowed":false,"reason":"internal","error":"internal error"`) {
		t.Errorf("%d %s", status, body)
	}
	text := log.String()
	if strings.Count(text, `"app":"operator","route":"/v1/lab"`) != 1 || !strings.Contains(text, `"status":500,"error":"panic: a mistake`) {
		t.Errorf("%s", text)
	}
}

// Bug: /metrics was written to the client while the lock was held that every
// request needs at its end. One client that did not read stopped them all.
func TestAClientThatDoesNotReadMetricsStopsNobody(t *testing.T) {
	f := serve(t, ClusterConfig{})
	f.as("docs", "", "/v1/check", `{"object":"doc:x","relation":"viewer","user":"user:bob"}`)
	eventually(t, "the request is counted", func() bool { return f.gateway.stats.total() == 1 })
	r, w := io.Pipe()
	defer r.Close() // ends the write
	go f.WriteMetrics(w)
	first := make([]byte, 1)
	if _, err := r.Read(first); err != nil { // it is writing now, and waits for the next read
		t.Fatal(err)
	}
	if !f.gateway.stats.mu.TryLock() {
		t.Fatal("the lock of the request counters is held while a client reads")
	}
	f.gateway.stats.mu.Unlock()
}

// Bug: there was a limit for the header of a request, but none for its body.
func TestNobodyHoldsAConnectionForEver(t *testing.T) {
	f := serve(t, ClusterConfig{})
	srv := NewHTTPServer(f.Handler())
	if srv.ReadTimeout < 12*time.Second || srv.WriteTimeout <= srv.ReadTimeout || srv.IdleTimeout <= idleClient || srv.ReadHeaderTimeout == 0 {
		t.Errorf("a watch may take 12 s; %v %v %v", srv.ReadTimeout, srv.WriteTimeout, srv.IdleTimeout)
	}
	srv.ReadTimeout = 500 * time.Millisecond
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	conn, err := net.Dial("tcp", ln.Addr().String())
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	fmt.Fprintf(conn, "POST /v1/check HTTP/1.1\r\nHost: x\r\nContent-Length: 100\r\n\r\n{")
	// The server begins only now, when the header is there. Its time runs from
	// the moment it takes the connection, and a busy machine could let it pass
	// before the client has written anything.
	go func() { _ = srv.Serve(ln) }()
	defer srv.Close()
	_ = conn.SetReadDeadline(time.Now().Add(20 * time.Second))
	resp, err := http.ReadResponse(bufio.NewReader(conn), nil)
	if err != nil {
		t.Fatalf("the server still waits for the body: %v", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != 400 || !resp.Close {
		t.Errorf("status %d, connection closed: %v", resp.StatusCode, resp.Close)
	}
}
