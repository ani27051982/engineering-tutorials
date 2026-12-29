// Tests of a cell and its servers: the product, crashes, restarts and what
// the control plane may ask.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"strings"
	"testing"
	"time"
)

func TestProduct(t *testing.T) {
	l := newLab(t, Config{Work: 100 * time.Millisecond})
	l.add("acme")
	for i, x := range []struct {
		key, body string
		status    int
		want      string
	}{
		{"a", `{"item":"paper","cents":1200}`, 201, `"id":"acme-1"`},
		{"a", `{"item":"paper","cents":1200}`, 200, `"id":"acme-1"`},
		{"a", `{"item":"paper","cents":1300}`, 422, "key_reused"},
		{"", `{"item":"paper","cents":1200}`, 400, "Idempotency-Key"},
		{strings.Repeat("k", 101), `{"item":"paper","cents":1200}`, 400, "Idempotency-Key"},
		{"caf\xe9", `{"item":"paper","cents":1200}`, 400, "UTF-8"}, // the mover could not carry it
		{"b", `{"item":"","cents":1200}`, 400, "item"},
		{"b", `{"item":"` + strings.Repeat("i", 101) + `","cents":1}`, 400, "item"},
		{"b", `{"item":"ink","cents":0}`, 400, "cents"},
		{"b", `{"item":"ink","cents":1000000000001}`, 400, "cents"}, // two huge ones would overflow the total
		{"b", `{"item":"ink","cents":1}] and more`, 400, "bad_request"},
		{"b", `{"item":"ink"`, 400, "bad_request"},
		{"b", `{"item":"` + CrashItem + `","cents":1}`, 201, CrashItem}, // without the lab switch it is an item like any other
		{"c", `{"item":"ink","cents":900}`, 201, `"id":"acme-3"`},
	} {
		if status, text := l.call("acme", "POST", "/v1/orders", x.key, x.body); status != x.status || !strings.Contains(text, x.want) {
			t.Errorf("%d: %d %s", i, status, text)
		}
	}
	if _, text := l.call("acme", "GET", "/v1/total", "", ""); text != "{\"orders\":3,\"cents\":2101,\"waiting\":3}\n" {
		t.Error(text)
	}
	l.clock.RunFor(time.Second) // the worker
	if _, text := l.call("acme", "GET", "/v1/total", "", ""); !strings.Contains(text, `"waiting":0`) {
		t.Error(text)
	}
	var list OrderList
	next := "0"
	var ids []string
	for i := 0; i < 2; i++ {
		_, text := l.call("acme", "GET", "/v1/orders?limit=2&after="+next, "", "")
		list = OrderList{}
		if err := json.Unmarshal([]byte(text), &list); err != nil {
			t.Fatal(err)
		}
		for _, o := range list.Orders {
			ids = append(ids, o.ID)
			if !o.Confirmed {
				t.Errorf("%+v", o)
			}
		}
		next = "2"
		if i == 0 && list.Next != 2 {
			t.Errorf("next is %d", list.Next)
		}
	}
	if strings.Join(ids, " ") != "acme-1 acme-2 acme-3" || list.Next != 0 {
		t.Errorf("%v %d", ids, list.Next)
	}
	for _, q := range []string{"limit=x", "limit=501", "limit=0", "limit=-1", "after=x", "after=-1"} {
		if status, _ := l.call("acme", "GET", "/v1/orders?"+q, "", ""); status != 400 {
			t.Errorf("%s: %d", q, status)
		}
	}
	l.Cell("cell-1").DB.live["acme"].owner.State = Fenced
	r := newRequest(t, l, "GET", "/v1/orders")
	if status, _, text := l.send(r); status != 503 || reason(text) != "paused" {
		t.Errorf("list while fenced: %d %s", status, text)
	}
}

// newRequest signs a product call for cell-1 as a router would.
func newRequest(t *testing.T, l *lab, method, path string) *http.Request {
	r, err := http.NewRequest(method, l.Cell("cell-1").URLs()[0]+path, nil)
	if err != nil {
		t.Fatal(err)
	}
	r.Header.Set(headerCustomer, "acme")
	r.Header.Set(headerEpoch, "1")
	l.r.hop.sign(r, nil, "cell-1")
	return r
}

func (l *lab) send(r *http.Request) (int, http.Header, string) {
	status, h, body, err := send(l.net, r)
	if err != nil {
		l.t.Fatal(err)
	}
	return status, h, string(body)
}

// The crashing request takes one server with it. The router does not send it
// to the next one, the others go on, and the server comes back.
func TestCrashTakesOneServer(t *testing.T) {
	l := newLab(t, Config{Lab: true, Servers: 2, Restart: time.Second})
	l.add("acme")
	crash := func() {
		t.Helper()
		if status, text := l.call("acme", "POST", "/v1/orders", "k", `{"item":"`+CrashItem+`","cents":1}`); status != 502 || reason(text) != "broken" {
			t.Errorf("%d %s", status, text)
		}
	}
	c := l.Cell("cell-1")
	crash()
	if c.Crashes() != 1 {
		t.Fatalf("%d servers crashed", c.Crashes())
	}
	if status, _ := l.call("acme", "GET", "/v1/total", "", ""); status != 200 {
		t.Errorf("the other server: %d", status)
	}
	crash() // sent again by the client: now both are gone
	if status, _ := l.call("acme", "GET", "/v1/total", "", ""); status != 503 {
		t.Errorf("no server left: %d", status)
	}
	l.clock.RunFor(1100 * time.Millisecond)
	if status, _ := l.call("acme", "GET", "/v1/total", "", ""); status != 200 {
		t.Errorf("after the restart: %d", status)
	}
	if !strings.Contains(l.log.String(), "server crashed") {
		t.Error("no log line")
	}
	c.crash(0)
	c.crash(0) // two requests crash the same server
	if c.Crashes() != 3 {
		t.Errorf("%d", c.Crashes())
	}
	c.Kill()
	l.clock.RunFor(2 * time.Second)
	if c.Up() || c.kill[0] != nil {
		t.Error("a restart opened a port of a dead cell")
	}
}

func TestKillAndRevive(t *testing.T) {
	l := newLab(t, Config{Work: 100 * time.Millisecond})
	l.add("acme")
	l.order("acme", "k")
	c := l.Cell("cell-1")
	c.Revive(ctx) // it is up: nothing happens
	c.Kill()
	l.clock.RunFor(time.Second)
	if _, d := c.DB.Status("acme"); d.Queued != 1 {
		t.Error("the worker of a dead cell worked")
	}
	c.Revive(ctx)
	if status, text := l.call("acme", "GET", "/v1/total", "", ""); status != 200 || !strings.Contains(text, `"orders":1`) {
		t.Errorf("%d %s", status, text)
	}
}

// failing is a network that cannot open ports for a while.
type failing struct {
	Network
	left int
}

func (f *failing) Listen(addr string, h http.Handler) (string, func(), error) {
	if f.left != 0 {
		f.left--
		return "", nil, errors.New("no port")
	}
	return f.Network.Listen(addr, h)
}

func TestStartServerTriesAgain(t *testing.T) {
	l := newLab(t, Config{Servers: 1})
	c := l.Cell("cell-1")
	c.killServer(0)
	busy := &failing{l.net, 3}
	c.net = busy
	start := l.clock.Now()
	c.startServer(ctx, 0)
	if c.kill[0] == nil || l.clock.Now().Sub(start) != 150*time.Millisecond {
		t.Errorf("after %v", l.clock.Now().Sub(start))
	}
	c.killServer(0)
	busy.left = -1
	gone, cancel := context.WithCancel(ctx)
	cancel()
	c.startServer(gone, 0)
	if c.kill[0] != nil {
		t.Error("started")
	}
}

// killedMeanwhile kills the cell while its port is being opened.
type killedMeanwhile struct {
	Network
	c *Cell
}

func (k killedMeanwhile) Listen(addr string, h http.Handler) (string, func(), error) {
	k.c.Kill()
	return k.Network.Listen(addr, h)
}

func TestKillDuringStart(t *testing.T) {
	l := newLab(t, Config{Servers: 1})
	c := l.Cell("cell-1")
	c.killServer(0)
	c.net = killedMeanwhile{l.net, c}
	c.startServer(ctx, 0)
	if c.kill[0] != nil || c.Up() {
		t.Error("a dead cell has an open port")
	}
	if _, _, err := l.net.Listen(c.urls[0][len("http://"):], nil); err != nil {
		t.Errorf("the port was not closed: %v", err)
	}
}

// The largest order that is taken, and a key in another alphabet.
func TestLargestOrder(t *testing.T) {
	l := newLab(t, Config{})
	l.add("acme")
	for _, key := range []string{"größer-1", "größer-2"} {
		if status, text := l.call("acme", "POST", "/v1/orders", key, `{"item":"tower","cents":1000000000000}`); status != 201 {
			t.Errorf("%d %s", status, text)
		}
	}
	if _, text := l.call("acme", "GET", "/v1/total", "", ""); !strings.Contains(text, `"cents":2000000000000`) {
		t.Error(text)
	}
	if _, err := l.Mover.Move(ctx, "acme", "cell-2"); err != nil {
		t.Errorf("the keys could not be moved: %v", err)
	}
}

func TestDefects(t *testing.T) {
	for _, x := range []struct {
		d        Defect
		customer string
		n        int
		age      time.Duration
		want     bool
	}{{Defect{}, "a", 1, 0, false}, {Defect{Every: 3}, "a", 3, 0, true}, {Defect{Every: 3}, "a", 4, 0, false},
		{Defect{Every: 1, After: time.Minute}, "a", 1, time.Second, false}, {Defect{Every: 1, After: time.Minute}, "a", 1, time.Minute, true},
		{Defect{Every: 1, Customers: []string{"b"}}, "a", 1, 0, false}, {Defect{Every: 1, Customers: []string{"c", "a"}}, "a", 1, 0, true}} {
		if got := x.d.hits(x.customer, x.n, x.age); got != x.want {
			t.Errorf("%+v: %v", x, got)
		}
	}
}

func TestDeployAndHealth(t *testing.T) {
	l := newLab(t, Config{Defects: map[string]Defect{"v2": {Every: 2}}})
	l.add("acme")
	f := fleet{l.Platform}
	place := func(key string) int {
		status, _ := l.call("acme", "POST", "/v1/orders", key, `{"item":"x","cents":1}`)
		return status
	}
	if place("a") != 201 || f.Deploy(ctx, "cell-1", "v2") != nil || f.Deploy(ctx, "cell-1", "v2") != nil {
		t.Fatal("setup")
	}
	if a, b := place("b"), place("c"); a != 201 || b != 500 {
		t.Errorf("%d %d", a, b)
	}
	h, err := f.Health(ctx, "cell-1", l.clock.Now())
	if err != nil || h != (Health{Version: "v2", Requests: 3, Errors: 1, Customers: 1}) {
		t.Errorf("%+v %v", h, err)
	}
	if err := f.Deploy(ctx, "cell-1", "../v3"); !errors.Is(err, ErrBadRequest) {
		t.Errorf("%v", err)
	}
	if l.Cell("cell-1").Name() != "cell-1" || l.Cell("cell-1").Version() != "v2" {
		t.Error("name or version")
	}
}

func TestControlCallsAreForTheControlPlane(t *testing.T) {
	l := newLab(t, Config{})
	l.add("acme")
	c := caller{signer: l.r.hop, to: "cell-1", urls: l.Cell("cell-1").URLs, transport: l.net, timeout: time.Second}
	if _, err := controlCall[copied](ctx, c, "status", step{Customer: "acme"}); !errors.Is(err, ErrUnsigned) {
		t.Errorf("with a router's key: %v", err)
	}
	c.signer = l.Mover.cells
	if _, err := controlCall[copied](ctx, c, "status", map[string]int{"oops": 1}); !errors.Is(err, ErrBadRequest) {
		t.Errorf("an unknown field: %v", err)
	}
	if status, _, _ := l.raw("POST", c.urls()[0]+"/control/status", strings.Repeat("x", controlLimit+1)); status != 413 {
		t.Errorf("too large: %d", status)
	}
}

func TestHealthLog(t *testing.T) {
	var h HealthLog
	start := RealClock().Now().Truncate(time.Hour)
	h.Add(start, "a", 10, 1)
	h.Add(start.Add(time.Second), "a", 10, 1) // the same slot
	h.Add(start.Add(time.Minute), "a", 10, 9)
	h.Add(start.Add(time.Minute), "b", 4, 4) // too few to call it cut off
	h.Add(start.Add(time.Minute), "c", 5, 3)
	if got := h.Since(start); got != (Health{Requests: 39, Errors: 18, Customers: 3, Failing: 1}) {
		t.Errorf("%+v", got)
	}
	if got := h.Since(start.Add(time.Minute)); got != (Health{Requests: 19, Errors: 16, Customers: 3, Failing: 2}) {
		t.Errorf("%+v", got)
	}
	h.Add(start.Add(2*time.Hour), "a", 1, 0)
	if got := h.Since(start); got.Requests != 1 || len(h.slots) != 1 {
		t.Errorf("an old hour is still there: %+v, %d slots", got, len(h.slots))
	}
	if share(1, 0) != 1 || share(0, 0) != 0 || share(1, 4) != 0.25 {
		t.Error("share")
	}
}
