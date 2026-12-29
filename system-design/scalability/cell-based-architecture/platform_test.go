// Tests of the platform: signing up, growing, the operator's calls and the
// metrics.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/scalability/cell-based-architecture/internal/vclock"
	"tutorials/system-design/scalability/cell-based-architecture/internal/vnet"
)

func TestSignUpGrowsTheFleet(t *testing.T) {
	l := newLab(t, Config{Cells: 1, MaxSize: 100})
	var got []string
	for _, c := range []string{"a", "b", "c"} {
		e, err := l.Placer.Add(ctx, c, 60)
		if err != nil {
			t.Fatal(err)
		}
		got = append(got, e.Cell)
	}
	if strings.Join(got, " ") != "cell-1 cell-2 cell-3" || len(l.CellNames()) != 3 {
		t.Errorf("%v", got)
	}
	if _, err := l.Placer.Add(ctx, "d", 101); !errors.Is(err, ErrTooBig) {
		t.Errorf("%v", err)
	}
	l.Placer.net = l.net
	l.cfg.Network = &failing{l.net, -1}
	if _, err := l.Placer.Add(ctx, "d", 60); err == nil || !strings.Contains(err.Error(), "no new cell") {
		t.Errorf("%v", err)
	}
}

// Five customers find the only cell full at the same moment. One new cell has
// room for all of them.
func TestSignUpsAtOnceShareTheNewCell(t *testing.T) {
	l := newLab(t, Config{Cells: 1, MaxSize: 100})
	sizes := []float64{100, 1, 1, 1, 1, 1}
	for i, size := range sizes {
		l.clock.Go(func() {
			if i > 0 {
				_ = l.clock.Sleep(ctx, time.Second)
			}
			if _, err := l.Placer.Add(ctx, fmt.Sprint("c", i), size); err != nil {
				t.Error(err)
			}
		})
	}
	l.clock.RunFor(time.Minute)
	if names := l.CellNames(); len(names) != 2 {
		t.Errorf("%v", names)
	}
	// Big ones that need a cell each still get one each.
	for i := 0; i < 4; i++ {
		l.clock.Go(func() {
			if _, err := l.Placer.Add(ctx, fmt.Sprint("big", i), 96); err != nil {
				t.Error(err)
			}
		})
	}
	l.clock.RunFor(time.Minute)
	if names := l.CellNames(); len(names) != 6 {
		t.Errorf("%v", names)
	}
}

// The customer has a line in the map, and the cell has not heard of it yet.
// Its first requests wait. Signing up again finishes the job.
func TestSignUpInterrupted(t *testing.T) {
	l := newLab(t, Config{Router: RouterConfig{Hold: 100 * time.Millisecond}})
	l.fault("open", 1, vnet.Fault{LoseRequest: true})
	if _, err := l.Placer.Add(ctx, "acme", 1); !errors.Is(err, ErrDeadline) {
		t.Fatalf("%v", err)
	}
	if status, text := l.call("acme", "GET", "/v1/total", "", ""); status != 503 || reason(text) != "paused" {
		t.Errorf("%d %s", status, text)
	}
	l.fault("cells", 1, vnet.Fault{LoseRequest: true})
	if _, err := l.Placer.Add(ctx, "acme", 1); !errors.Is(err, ErrDeadline) {
		t.Fatalf("%v", err)
	}
	l.add("acme")
	if status, _ := l.call("acme", "GET", "/v1/total", "", ""); status != 200 {
		t.Errorf("%d", status)
	}
	if _, err := l.Mover.Move(ctx, "acme", "cell-2"); err != nil {
		t.Fatal(err)
	}
	if e, err := l.Placer.Add(ctx, "acme", 1); err != nil || e != (Entry{"cell-2", 2}) {
		t.Errorf("signing up again after a move: %+v %v", e, err)
	}
	// The map names a cell that the answer does not describe.
	l.Store.m.Customers["ghost"] = Entry{"cell-9", 1}
	if _, err := l.Placer.Add(ctx, "ghost", 1); !errors.Is(err, ErrUnreachable) {
		t.Errorf("%v", err)
	}
}

func TestHeldRequestsHaveALimit(t *testing.T) {
	l := newLab(t, Config{Router: RouterConfig{MaxHeld: 1, Hold: 50 * time.Millisecond}})
	l.add("acme")
	if _, err := l.Cell("cell-1").DB.Fence(tok(1, 1, 1), "acme", 1); err != nil {
		t.Fatal(err)
	}
	var took []time.Duration
	for i := 0; i < 2; i++ {
		l.clock.Go(func() {
			start := l.clock.Now()
			if status, text := l.call("acme", "GET", "/v1/total", "", ""); status != 503 || reason(text) != "paused" {
				t.Errorf("%d %s", status, text)
			}
			took = append(took, l.clock.Now().Sub(start))
		})
	}
	l.clock.RunFor(time.Second)
	if len(took) != 2 || took[0] > 10*time.Millisecond || took[1] < 50*time.Millisecond || l.r.held.Load() != 0 {
		t.Errorf("%v, %d held", took, l.r.held.Load())
	}
	// A client that leaves while it is held.
	short, cancel := l.clock.WithTimeout(ctx, 20*time.Millisecond)
	defer cancel()
	req := newRequest(t, l, "GET", "/v1/total").WithContext(short)
	if _, err := l.r.forward(req, nil, "acme", "id"); ReasonOf(err) != ErrDeadline || l.r.held.Load() != 0 {
		t.Errorf("%v, %d held", err, l.r.held.Load())
	}
}

// Two hops in a row: the cell where the customer was, the one where it was
// next, and the one where it is.
func TestRouterFollowsTwoMoves(t *testing.T) {
	l := newLab(t, Config{Cells: 3})
	l.add("acme")
	for _, to := range []string{"cell-2", "cell-3"} {
		if _, err := l.Mover.Move(ctx, "acme", to); err != nil {
			t.Fatal(err)
		}
	}
	l.StopStore() // the cells alone have to say where
	if status, _ := l.call("acme", "GET", "/v1/total", "", ""); status != 200 {
		t.Errorf("%d", status)
	}
}

func TestMovedToACellThatTheRouterDoesNotKnow(t *testing.T) {
	l := newLab(t, Config{Cells: 1})
	l.add("acme")
	if err := l.AddCell(); err != nil {
		t.Fatal(err)
	}
	if _, err := l.Mover.Move(ctx, "acme", "cell-2"); err != nil {
		t.Fatal(err)
	}
	if status, _ := l.call("acme", "GET", "/v1/total", "", ""); status != 200 { // it has to ask for a new map
		t.Errorf("%d", status)
	}
}

// ops sends an operator's call.
func (l *lab) ops(do, body string) (int, string) {
	status, _, text := l.raw("POST", l.door+"/ops/"+do, body, "Authorization", "Bearer "+l.Operators.Issue("operator", time.Hour))
	return status, text
}

func TestOperator(t *testing.T) {
	l := newLab(t, Config{Lab: true, Release: ReleaseConfig{Bake: time.Second, Check: 100 * time.Millisecond}})
	status, text := l.ops("customer", `{"customer":"acme","size":10}`)
	var up SignUp
	if err := json.Unmarshal([]byte(text), &up); err != nil || status != 200 || up.Cell != "cell-1" {
		t.Fatalf("%d %s", status, text)
	}
	if status, _, _ := l.raw("GET", l.door+"/v1/total", "", "Authorization", "Bearer "+up.Login); status != 200 {
		t.Errorf("the login of the sign-up: %d", status)
	}
	if status, _, _ := l.raw("POST", l.door+"/ops/state", "", "Authorization", "Bearer "+up.Login); status != 401 {
		t.Errorf("a customer is no operator: %d", status)
	}
	for _, x := range []struct {
		do, body string
		status   int
		want     string
	}{
		{"move", `{"customer":"acme","cell":"cell-2"}`, 200, `"state":"cleaning"`},
		{"move", `{"customer":"acme","cell":"cell-2"}`, 400, "bad_request"},
		{"move", `{"who":"acme"}`, 400, "bad_request"},
		{"move", strings.Repeat("x", maxOrder+1), 413, "too_large"},
		{"kill", `{"cell":"cell-2"}`, 200, "ok"},
		{"state", ``, 200, `"up":false`},
		{"revive", `{"cell":"cell-2"}`, 200, "ok"},
		{"kill", `{"cell":"cell-9"}`, 400, "cell-9"},
		{"explode", `{"cell":"cell-1"}`, 400, "explode"},
		{"store-down", ``, 200, "ok"},
		{"release", `{"version":"v2"}`, 503, "unreachable"},
		{"store-up", ``, 200, "ok"},
		{"store-up", ``, 200, "ok"},
		{"release", `{"version":"V 2"}`, 400, "bad_request"},
		{"release", `{"version":"v2"}`, 200, "ok"},
		{"release", `{"version":"v3"}`, 409, "wrong_state"},
	} {
		if status, text := l.ops(x.do, x.body); status != x.status || !strings.Contains(text, x.want) {
			t.Errorf("%s %s: %d %s", x.do, x.body, status, text)
		}
	}
	l.clock.RunFor(10 * time.Second)
	if _, text := l.ops("state", ""); !strings.Contains(text, `"what":"finished"`) || strings.Contains(text, `"version":"v1"`) {
		t.Error(text)
	}
	if err := l.AddCell(); err != nil || l.Cell("cell-3").Version() != "v2" {
		t.Errorf("a new cell gets the release that went through: %v", err)
	}
}

// Two operators press the button at the same moment. While the first release
// is being planned, the lock is free, and the second one must wait all the
// same: each would judge the cells of the other.
func TestTwoReleasesAtOnce(t *testing.T) {
	l := newLab(t, Config{Cells: 3, Release: ReleaseConfig{Bake: time.Second, Check: 100 * time.Millisecond}})
	l.add("acme")
	var errs []error
	for _, v := range []string{"v2", "v3"} {
		l.clock.Go(func() { errs = append(errs, l.StartRelease(v)) })
	}
	l.clock.RunFor(time.Minute)
	if len(errs) != 2 || errors.Join(errs...) == nil || errs[0] != nil && errs[1] != nil {
		t.Fatalf("%v", errs)
	}
	for _, c := range l.CellNames() {
		if v := l.Cell(c).Version(); v != l.release.Version {
			t.Errorf("%s runs %s, and the release was %s", c, v, l.release.Version)
		}
	}
	// A plan that fails gives the place back.
	l.StopStore()
	wantErr(t, "without the map store", l.StartRelease("v4"), ErrUnreachable)
	if err := l.StartStore(); err != nil {
		t.Fatal(err)
	}
	wantErr(t, "after that", l.StartRelease("v4"), nil)
}

// What the operator does is in the log, and so is a try with a wrong login.
func TestOperatorLeavesATrace(t *testing.T) {
	l := newLab(t, Config{Lab: true})
	l.add("acme")
	l.ops("kill", `{"cell":"cell-2"}`)
	status, h, text := l.raw("POST", l.door+"/ops/kill", `{"cell":"cell-1"}`, "Authorization", "Bearer x")
	if status != 401 || h.Get("X-Request-Id") == "" || !strings.Contains(text, h.Get("X-Request-Id")) {
		t.Errorf("%d %s", status, text)
	}
	for _, want := range []string{`"operator":"operator","do":"kill","customer":"","cell":"cell-2","version":"","status":200`,
		`"operator":"","do":"kill","customer":"","cell":"","version":"","status":401,"reason":"login"`} {
		if !strings.Contains(l.log.String(), want) {
			t.Errorf("no %s in\n%s", want, l.log)
		}
	}
}

// slowReader looks at the lock that every request needs while the text goes
// out to it.
type slowReader struct {
	r    *Router
	held bool
}

func (s *slowReader) Write(b []byte) (int, error) {
	if !s.r.stats.mu.TryLock() {
		s.held = true
		return len(b), nil
	}
	s.r.stats.mu.Unlock()
	return len(b), nil
}

func TestSlowReaderOfTheMetricsStopsNobody(t *testing.T) {
	l := newLab(t, Config{})
	l.add("acme")
	l.order("acme", "k")
	s := &slowReader{r: l.r}
	if l.r.WriteMetrics(s); s.held {
		t.Error("the metrics are sent with the lock of the counters held")
	}
}

// The disk of a router is full for a while. The new map is used all the same,
// nobody says "no new map", and the copy is written as soon as that works.
func TestCopyOnDiskIsTriedAgain(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "later")
	l := newLab(t, Config{Dir: dir})
	if _, err := l.Placer.Add(ctx, "acme", 1); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 2; i++ {
		wantErr(t, "no folder", l.r.Refresh(ctx), errNotSaved)
	}
	if status, _ := l.call("acme", "GET", "/v1/total", "", ""); status != 200 {
		t.Errorf("%d", status)
	}
	if err := os.Mkdir(dir, 0o700); err != nil {
		t.Fatal(err)
	}
	wantErr(t, "with a folder", l.r.Refresh(ctx), nil)
	if s := NewMapCache(l.cfg.MapKeys, filepath.Join(dir, "router-1.map")).Status(); s.Customers != 1 {
		t.Errorf("%+v", s)
	}
	_, _, text := l.raw("GET", l.door+"/metrics", "")
	if !strings.Contains(text, `router_map_refreshes_total{result="not saved"} 2`) || strings.Contains(l.log.String(), "no new map") {
		t.Errorf("%s\n%s", text, l.log)
	}
}

func TestLabIsOffByDefault(t *testing.T) {
	l := newLab(t, Config{})
	for _, do := range []string{"kill", "revive", "store-down", "store-up"} {
		if status, _ := l.ops(do, `{"cell":"cell-1"}`); status != 404 {
			t.Errorf("%s: %d", do, status)
		}
	}
}

func TestBadReleaseIsTakenBack(t *testing.T) {
	l := newLab(t, Config{Cells: 3, Defects: map[string]Defect{"v2": {Every: 2}}, Release: ReleaseConfig{Bake: time.Minute, Check: time.Second}})
	l.add("a", "b", "c")
	stop := false
	for _, c := range []string{"a", "b", "c"} {
		l.clock.Go(func() {
			for i := 0; !stop; i++ {
				l.call(c, "POST", "/v1/orders", c+strings.Repeat("x", i%90), `{"item":"x","cents":1}`)
				_ = l.clock.Sleep(ctx, 20*time.Millisecond)
			}
		})
	}
	l.clock.RunFor(10 * time.Second)
	if err := l.StartRelease("v2"); err != nil {
		t.Fatal(err)
	}
	l.clock.RunFor(10 * time.Second)
	stop = true
	got := l.Overview()
	if n := len(got.Release); n != 4 || got.Release[3].What != TakenBack { // deployed, failed, rolled back, taken back
		t.Errorf("%+v", got.Release)
	}
	if err := l.AddCell(); err != nil || l.Cell("cell-4").Version() != "v1" {
		t.Errorf("a new cell must not get the bad release: %v", err)
	}
}

func TestMetrics(t *testing.T) {
	l := newLab(t, Config{Lab: true})
	l.add("acme", "globex")
	l.order("acme", "k")
	if _, err := l.Mover.Move(ctx, "acme", "cell-2"); err != nil {
		t.Fatal(err)
	}
	l.order("acme", "k")
	l.Cell("cell-1").Kill()
	_, _, text := l.raw("GET", l.door+"/metrics", "")
	for _, want := range []string{
		`router_requests_total{cell="cell-1",status="201",reason=""} 1`, `router_requests_total{cell="cell-2",status="200",reason=""} 1`,
		`router_request_seconds_bucket{le="+Inf"} 2`, "router_request_seconds_count 2", "router_redirects_total 1", "router_held_requests 0",
		`router_breaker_open{cell="cell-1"} 0`, "router_map_version 4", "router_map_refused_total 0", `router_map_refreshes_total{result="ok"} 1`,
		`cell_customers{cell="cell-1",state="moved"} 1`, `cell_customers{cell="cell-2",state="active"} 2`, `cell_used{cell="cell-2"} 2`,
		`cell_max{cell="cell-1"} 300`, `cell_up{cell="cell-1",version="v1"} 0`, `cell_up{cell="cell-2",version="v1"} 1`,
		`cell_server_crashes_total{cell="cell-1"} 0`, `moves_open{state="cleaning"} 1`, "# TYPE router_request_seconds histogram",
	} {
		if !strings.Contains(text, want+"\n") {
			t.Errorf("no %q in\n%s", want, text)
		}
	}
	l.r.breaker("cell-1").open = true
	l.StopStore()
	_ = l.r.Refresh(ctx)
	if _, _, text := l.raw("GET", l.r.testURL(l), ""); !strings.Contains(text, `router_breaker_open{cell="cell-1"} 1`) || !strings.Contains(text, `{result="failed"} 1`) || strings.Contains(text, "cell_used") {
		t.Error(text) // a router alone knows only its own numbers
	}
}

// testURL serves the bare router, without the platform's routes.
func (r *Router) testURL(l *lab) string {
	url, _, err := l.net.Listen("bare", r)
	if err != nil {
		l.t.Fatal(err)
	}
	return url + "/metrics"
}

func TestPlatformThatCannotStart(t *testing.T) {
	for _, left := range []int{0, 1, 3} { // ports that open before the first one that does not
		n := &counted{vnet.New(vclock.New(), 0), left}
		if _, err := NewPlatform(Config{Clock: vclock.New(), Network: n, Cells: 1}); err == nil {
			t.Errorf("%d ports are not enough", left)
		}
	}
}

// counted opens so many ports and no more.
type counted struct {
	*vnet.Net
	left int
}

func (c *counted) Listen(addr string, h http.Handler) (string, func(), error) {
	if c.left--; c.left < 0 {
		return "", nil, errors.New("no more ports")
	}
	return c.Net.Listen(addr, h)
}

func TestBackgroundWork(t *testing.T) {
	l := newLab(t, Config{Lease: time.Second, Safety: time.Second, Sweep: 100 * time.Millisecond, Mover: fast})
	l.add("acme")
	l.Run()
	cfg := fast
	cfg.Hook = func(p Progress) error {
		if p.Call == "stage" {
			return errors.New("dead")
		}
		return nil
	}
	l.clock.Go(func() { _, _ = l.NewMover("m", cfg).Move(ctx, "acme", "cell-2") })
	l.clock.RunFor(500 * time.Millisecond)
	l.StopStore()
	l.clock.RunFor(time.Second)
	if !strings.Contains(l.log.String(), `"msg":"sweep"`) {
		t.Error("a sweep that failed is not in the log")
	}
	if err := l.StartStore(); err != nil {
		t.Fatal(err)
	}
	l.clock.RunFor(5 * time.Second)
	if e, _ := l.Store.Entry("acme"); e.Cell != "cell-2" || len(l.Store.Moves()) != 0 {
		t.Errorf("%+v %v", e, l.Store.Moves())
	}
	if s := l.r.Maps.Status(); s.Version != l.Store.m.Version {
		t.Errorf("the router has not polled: %+v", s)
	}
}

// Everything on real ports, from the defaults to the end.
func TestRealPorts(t *testing.T) {
	p, err := NewPlatform(Config{Dir: t.TempDir(), Router: RouterConfig{Poll: 5 * time.Millisecond}})
	if err != nil {
		t.Fatal(err)
	}
	p.Run()
	r := p.NewRouter("router-1")
	if _, err := p.Placer.Add(ctx, "acme", 1); err != nil {
		t.Fatal(err)
	}
	if err := r.Refresh(ctx); err != nil {
		t.Fatal(err)
	}
	if len(p.CellNames()) != 4 || r.Maps.Status().Customers != 1 {
		t.Errorf("%v %+v", p.CellNames(), r.Maps.Status())
	}
	if _, _, err := Loopback().Listen(p.storeURL[len("http://"):], nil); err == nil {
		t.Error("one port, two servers")
	}
	p.StopStore()
	p.StopStore()
	p.Close()
}

// The one that asks first is on its way with an old question. The second
// caller must not be content with that answer.
func TestRefreshWaitsForAnAnswerToItsOwnQuestion(t *testing.T) {
	l := newLab(t, Config{Router: RouterConfig{Poll: time.Hour}})
	l.add("acme")
	asked := 0
	l.net.Judge = func(r *http.Request) vnet.Fault {
		if strings.HasSuffix(r.URL.Path, "/map") {
			asked++
		}
		return vnet.Fault{}
	}
	statuses := map[int]int{}
	for i := 0; i < 5; i++ {
		l.clock.Go(func() {
			_ = l.clock.Sleep(ctx, time.Duration(i)*100*time.Microsecond)
			if i == 1 { // while the first question is on its way
				_, err := l.Store.Place("globex", 1)
				if err != nil || l.Cell("cell-2").DB.OpenNew("globex") != nil {
					t.Error("setup")
				}
			}
			status, _ := l.call("globex", "GET", "/v1/total", "", "")
			statuses[status]++
		})
	}
	l.clock.RunFor(time.Second)
	if statuses[200] < 4 || asked > 3 {
		t.Errorf("%v with %d questions", statuses, asked)
	}
	gone, cancel := l.clock.WithTimeout(ctx, 0)
	defer cancel()
	l.r.refreshing.Store(true)
	if err := l.r.Refresh(gone); err == nil {
		t.Error("waited longer than its caller")
	}
	l.r.refreshing.Store(false)
}
