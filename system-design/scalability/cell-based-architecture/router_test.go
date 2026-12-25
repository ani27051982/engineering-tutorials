// Tests of the router with its limiter and its breakers, and of the signed
// calls behind it.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/scalability/cell-based-architecture/internal/vclock"
	"tutorials/system-design/scalability/cell-based-architecture/internal/vnet"
)

func TestRouterServesEachCustomerFromItsCell(t *testing.T) {
	l := newLab(t, Config{})
	l.add("acme", "globex")
	for _, c := range []string{"acme", "globex"} {
		if id := l.order(c, "k"); id != c+"-1" {
			t.Errorf("%s got %s", c, id)
		}
	}
	for i, c := range []string{"acme", "globex"} {
		n, _ := l.Cell([]string{"cell-1", "cell-2"}[i]).DB.Sizes()
		if n[Active] != 1 {
			t.Errorf("%s: %v", c, n)
		}
	}
	if status, text := l.call("acme", "GET", "/v1/orders?limit=5", "", ""); status != 200 || !strings.Contains(text, `"next":0`) {
		t.Errorf("the query is passed on: %d %s", status, text)
	}
}

func TestRouterRefusals(t *testing.T) {
	l := newLab(t, Config{Router: RouterConfig{Rate: 1, Burst: 3}})
	l.add("acme")
	acme := "Bearer " + l.Logins.Issue("acme", time.Hour)
	for _, x := range []struct {
		what, method, path, body, login string
		status                          int
		reason                          string
	}{
		{"no login", "GET", "/v1/total", "", "", 401, "login"},
		{"another word before it", "GET", "/v1/total", "", "Basic abc", 401, "login"},
		{"not the product", "GET", "/admin", "", acme, 404, "not_found"},
		{"not in the map", "GET", "/v1/total", "", "Bearer " + l.Logins.Issue("nobody", time.Hour), 404, "unknown_customer"},
		{"a large body", "POST", "/v1/orders", strings.Repeat("x", maxOrder+1), acme, 413, "too_large"},
		{"unknown path in the cell", "GET", "/v1/nothing", "", acme, 404, "not_found"},
		{"too many", "GET", "/v1/total", "", acme, 429, "rate_limited"},
	} {
		status, h, text := l.raw(x.method, l.door+x.path, x.body, "Authorization", x.login)
		if status != x.status || reason(text) != x.reason || h.Get("X-Request-Id") == "" || !strings.Contains(text, h.Get("X-Request-Id")) {
			t.Errorf("%s: %d %s", x.what, status, text)
		}
		if (h.Get("Retry-After") != "") != (status == 429) {
			t.Errorf("%s: Retry-After %q", x.what, h.Get("Retry-After"))
		}
	}
	_ = l.clock.Sleep(ctx, time.Second)
	if status, _ := l.call("acme", "GET", "/v1/total", "", ""); status != 200 {
		t.Errorf("a second later: %d", status)
	}
	if strings.Contains(l.log.String(), acme[7:]) || !strings.Contains(l.log.String(), `"reason":"rate_limited"`) {
		t.Error("the log holds a token, or not the reason")
	}
}

// brokenBody fails while it is being read.
type brokenBody struct{}

func (brokenBody) Read([]byte) (int, error) { return 0, errors.New("gone") }

func TestBodyThatBreaksOff(t *testing.T) {
	l := newLab(t, Config{})
	l.add("acme")
	req := httptest.NewRequest("POST", "/v1/orders", brokenBody{})
	req.Header.Set("Authorization", "Bearer "+l.Logins.Issue("acme", time.Hour))
	w := httptest.NewRecorder()
	l.r.ServeHTTP(w, req)
	if w.Code != 400 {
		t.Errorf("%d %s", w.Code, w.Body)
	}
}

func TestHealthNeedsAMapAndNothingElse(t *testing.T) {
	l := newLab(t, Config{})
	if status, _, text := l.raw("GET", l.door+"/health", ""); status != 503 || !strings.Contains(text, "no map") {
		t.Errorf("before the first map: %d %s", status, text)
	}
	l.add("acme")
	l.Cell("cell-1").Kill()
	l.Cell("cell-2").Kill()
	l.StopStore()
	if status, _, _ := l.raw("GET", l.door+"/health", ""); status != 200 {
		t.Errorf("a dead cell takes the router out: %d", status)
	}
}

func TestNoMapMeansNoAnswer(t *testing.T) {
	l := newLab(t, Config{})
	l.StopStore()
	if status, text := l.call("acme", "GET", "/v1/total", "", ""); status != 503 || reason(text) != "no_map" {
		t.Errorf("%d %s", status, text)
	}
}

// A dead cell costs its own customers a quick refusal and nobody else
// anything. The request is not sent to another cell.
func TestDeadCellHitsItsOwnCustomersOnly(t *testing.T) {
	l := newLab(t, Config{Router: RouterConfig{Failures: 3, OpenFor: time.Second}})
	l.add("acme", "globex")
	l.Cell("cell-1").Kill()
	asked := map[string]int{}
	l.net.Judge = func(r *http.Request) vnet.Fault { asked[r.Header.Get("X-To")]++; return vnet.Fault{} }
	for i := 0; i < 10; i++ {
		if status, text := l.call("acme", "GET", "/v1/total", "", ""); status != 503 || reason(text) != "cell_unavailable" {
			t.Fatalf("%d %s", status, text)
		}
		if status, _ := l.call("globex", "GET", "/v1/total", "", ""); status != 200 {
			t.Fatalf("the other cell: %d", status)
		}
	}
	// Three failures, each tried on all three servers; then the breaker is
	// open and nobody is asked.
	if asked["cell-1"] != 9 || asked["cell-2"] != 10 {
		t.Errorf("%v", asked)
	}
	if !l.r.openBreakers()["cell-1"] || l.r.openBreakers()["cell-2"] {
		t.Errorf("%v", l.r.openBreakers())
	}
	l.Cell("cell-1").Revive(ctx)
	_ = l.clock.Sleep(ctx, time.Second)
	if status, _ := l.call("acme", "GET", "/v1/total", "", ""); status != 200 || l.r.openBreakers()["cell-1"] {
		t.Errorf("after the revival: %d", status)
	}
}

func TestSlowCellTimesOut(t *testing.T) {
	l := newLab(t, Config{Router: RouterConfig{Timeout: 50 * time.Millisecond, Failures: 1, OpenFor: time.Hour}})
	l.add("acme")
	l.lose("total")
	start := l.clock.Now()
	if status, text := l.call("acme", "GET", "/v1/total", "", ""); status != 504 || reason(text) != "deadline" {
		t.Errorf("%d %s", status, text)
	}
	if took := l.clock.Now().Sub(start); took > 60*time.Millisecond {
		t.Errorf("took %v", took)
	}
	if status, _ := l.call("acme", "GET", "/v1/total", "", ""); status != 503 {
		t.Errorf("the breaker is open: %d", status)
	}
}

func TestOneServerDownIsPassedOver(t *testing.T) {
	l := newLab(t, Config{})
	l.add("acme")
	l.Cell("cell-1").killServer(1)
	for i := 0; i < 6; i++ {
		if status, _ := l.call("acme", "GET", "/v1/total", "", ""); status != 200 {
			t.Fatalf("%d", status)
		}
	}
}

func TestClientThatLeavesProvesNothing(t *testing.T) {
	l := newLab(t, Config{Router: RouterConfig{Failures: 1}})
	l.add("acme")
	gone, cancel := context.WithCancel(ctx)
	cancel()
	req := httptest.NewRequest("GET", "/v1/total", nil).WithContext(gone)
	req.Header.Set("Authorization", "Bearer "+l.Logins.Issue("acme", time.Hour))
	w := httptest.NewRecorder()
	l.r.ServeHTTP(w, req)
	if w.Code != 504 || l.r.openBreakers()["cell-1"] {
		t.Errorf("%d, breakers %v", w.Code, l.r.openBreakers())
	}
}

func TestBadQueryIsTheClientsFault(t *testing.T) {
	l := newLab(t, Config{})
	l.add("acme")
	req := httptest.NewRequest("GET", "/v1/total", nil)
	req.URL.RawQuery = "a=\x7f"
	req.Header.Set("Authorization", "Bearer "+l.Logins.Issue("acme", time.Hour))
	w := httptest.NewRecorder()
	l.r.ServeHTTP(w, req)
	if w.Code != 400 || strings.Contains(w.Body.String(), "host-") && strings.Contains(w.Body.String(), "dial") {
		t.Errorf("%d %s", w.Code, w.Body)
	}
}

// A cell that does not trust the router's signature is an operator's mistake
// and must not look like a login problem of the client.
func TestWrongHopKeyIsNotALoginError(t *testing.T) {
	l := newLab(t, Config{})
	l.add("acme")
	l.r.hop.ring = randomKeys("hop")
	if status, text := l.call("acme", "GET", "/v1/total", "", ""); status != 500 || reason(text) != "internal" || strings.Contains(text, "cell-1") {
		t.Errorf("%d %s", status, text)
	}
}

func TestSignedCallsOnly(t *testing.T) {
	clock := vclock.New()
	ring := randomKeys("hop")
	s := signer{ring, clock}
	make := func(change func(r *http.Request)) *http.Request {
		r := httptest.NewRequest("POST", "/v1/orders?x=1", nil)
		r.Header.Set(headerCustomer, "acme")
		r.Header.Set(headerEpoch, "3")
		r.Header.Set(headerClientKey, "k")
		s.sign(r, []byte("body"), "cell-1")
		change(r)
		return r
	}
	if err := s.verify(make(func(*http.Request) {}), []byte("body"), "cell-1"); err != nil {
		t.Fatal(err)
	}
	set := func(name, value string) func(r *http.Request) {
		return func(r *http.Request) { r.Header.Set(name, value) }
	}
	for what, change := range map[string]func(r *http.Request){
		"customer": set(headerCustomer, "globex"), "epoch": set(headerEpoch, "4"), "receiver": set(headerTo, "cell-2"), "key": set(headerClientKey, "z"),
		"time": set(headerSentAt, "1"), "signature": set(headerSignature, "x"), "id": set(headerRequestID, "z"),
		"method": func(r *http.Request) { r.Method = "PUT" }, "path": func(r *http.Request) { r.URL.Path = "/v1/total" }, "query": func(r *http.Request) { r.URL.RawQuery = "" },
	} {
		if err := s.verify(make(change), []byte("body"), "cell-1"); !errors.Is(err, ErrUnsigned) {
			t.Errorf("another %s: %v", what, err)
		}
	}
	good := make(func(*http.Request) {})
	if s.verify(good, []byte("bodx"), "cell-1") == nil || s.verify(good, []byte("body"), "cell-2") == nil {
		t.Error("another body or another cell")
	}
	if (signer{randomKeys("control"), clock}).verify(good, []byte("body"), "cell-1") == nil {
		t.Error("a router's key opened the control calls")
	}
	_ = clock.Sleep(ctx, 11*time.Second)
	if s.verify(good, []byte("body"), "cell-1") == nil {
		t.Error("an old call")
	}
}

func TestRefusalsSurviveAHop(t *testing.T) {
	for _, x := range []struct {
		body string
		want error
	}{{`{"reason":"full","error":"x"}`, ErrFull}, {`{"reason":"new"}`, ErrInternal}, {`oops`, ErrInternal}, {`{"reason":"moved","cell":"c","epoch":3}`, ErrMoved}} {
		if err := refused([]byte(x.body)); !errors.Is(err, x.want) {
			t.Errorf("%s: %v", x.body, err)
		}
	}
	for _, bad := range []string{"", "[]", `{"item":1}`, `{"customer":"globex"}`, `{} {}`} {
		if err := decode([]byte(bad), &orderRequest{}); !errors.Is(err, ErrBadRequest) {
			t.Errorf("%q: %v", bad, err)
		}
	}
}

func TestControlCallErrors(t *testing.T) {
	clock := vclock.New()
	n := vnet.New(clock, 0)
	reply := func(status int, body string) http.HandlerFunc {
		return func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(status); _, _ = w.Write([]byte(body)) }
	}
	ok, _, _ := n.Listen("", reply(200, `{"id":7}`))
	garbage, _, _ := n.Listen("", reply(200, `[`))
	full, _, _ := n.Listen("", reply(409, `{"reason":"full"}`))
	silent, _, _ := n.Listen("silent", reply(200, `{}`))
	n.Judge = func(r *http.Request) vnet.Fault { return vnet.Fault{LoseAnswer: r.URL.Host == "silent"} }
	for _, x := range []struct {
		urls []string
		want error
	}{{[]string{"http://dead", ok}, nil}, {nil, ErrUnreachable}, {[]string{"http://dead"}, ErrUnreachable}, {[]string{garbage, ok}, ErrInternal},
		{[]string{full, ok}, ErrFull}, {[]string{silent, ok}, ErrDeadline}, {[]string{"http://a b"}, ErrInternal}} {
		c := caller{signer: signer{randomKeys("control"), clock}, to: "x", urls: func() []string { return x.urls }, transport: n, timeout: time.Second}
		m, err := controlCall[Move](ctx, c, "op", storeCall{})
		if !errors.Is(err, x.want) || (x.want == nil && (err != nil || m.ID != 7)) {
			t.Errorf("%v: %+v %v", x.urls, m, err)
		}
	}
}

func TestLimiter(t *testing.T) {
	clock := vclock.New()
	l := &limiter{clock: clock, rate: 10, burst: 2, buckets: map[string]*bucket{}}
	got := []bool{l.allow("a"), l.allow("a"), l.allow("a"), l.allow("b")}
	if !got[0] || !got[1] || got[2] || !got[3] {
		t.Errorf("%v", got)
	}
	_ = clock.Sleep(ctx, 100*time.Millisecond)
	if !l.allow("a") || l.allow("a") {
		t.Error("one token comes back in 100 ms")
	}
	for i := len(l.buckets); i < maxBuckets; i++ {
		l.buckets[fmt.Sprint(i)] = &bucket{}
	}
	if !l.allow("one-more") || len(l.buckets) != 1 {
		t.Errorf("%d buckets", len(l.buckets))
	}
}

func TestBreaker(t *testing.T) {
	clock := vclock.New()
	b := &breaker{clock: clock, failures: 2, openFor: time.Second}
	fail := func() { b.done(false, true) }
	if !b.allow() {
		t.Fatal("closed")
	}
	fail()
	b.done(true, true) // an answer in between starts the count again
	fail()
	if b.isOpen() {
		t.Error("two failures, but not in a row")
	}
	fail()
	if !b.isOpen() || b.allow() {
		t.Error("two in a row must open it")
	}
	_ = clock.Sleep(ctx, time.Second)
	if !b.allow() || b.allow() {
		t.Error("exactly one probe")
	}
	b.done(false, false) // the caller of the probe left
	if !b.isOpen() || !b.allow() {
		t.Error("the next call is the probe")
	}
	fail()
	if b.allow() {
		t.Error("a failed probe opens it for another second")
	}
	_ = clock.Sleep(ctx, time.Second)
	if !b.allow() {
		t.Error("the next probe")
	}
	b.done(true, true)
	if b.isOpen() || !b.allow() || !b.allow() {
		t.Error("an answered probe closes it")
	}
}
