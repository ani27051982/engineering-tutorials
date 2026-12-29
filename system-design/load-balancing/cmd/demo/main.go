// Command demo walks through every example in this folder and prints one
// line per step, so you can see the strategies and the proxy work without
// writing any code.
//
//	go run ./cmd/demo          # or: make run
//
// What it shows, in order:
//
//  1. Each strategy picking among three backends a (weight 5), b and c
//     (weight 1): round robin, smooth weighted round robin (the nginx
//     sequence), least connections, consistent hash (sticky keys, and only
//     the dead backend's keys moving) and power of two choices.
//  2. The reverse proxy forwarding real HTTP requests to three in-process
//     httptest backends on 127.0.0.1, with passive health checks: backend c
//     answers 500, is ejected after two failures, stays out during the
//     cooldown, and comes back once it is healthy and the cooldown is over.
//  3. The advanced proxy: retries with a retry budget hide a failing
//     backend from clients, outlier detection ejects it after 3 failures in
//     a row, and GET /metrics shows what happened; then the slow-start ramp
//     of a new backend and zone-aware spill-over, computed by the library.
//
// The output is deterministic: the random source is seeded, the health
// checker reads an injected clock that the demo moves forward by hand, and
// nothing leaves the loopback interface. It finishes in well under a second.
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"io"
	"math/rand/v2"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync/atomic"
	"time"

	lb "tutorials/system-design/load-balancing"
)

func main() {
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, "demo failed:", err)
		os.Exit(1)
	}
}

func run() error {
	strategies()
	if err := proxyWithHealth(); err != nil {
		return err
	}
	return advanced()
}

// pool returns fresh backends so that each strategy starts from a clean
// state (least connections reads the active counters on the backends).
func pool() (a, b, c *lb.Backend) {
	return lb.NewBackend("a", 5), lb.NewBackend("b", 1), lb.NewBackend("c", 1)
}

// pickN asks s for n backends and returns their names.
func pickN(s lb.Strategy, n int, key string, alive func(*lb.Backend) bool) string {
	names := make([]string, 0, n)
	for i := 0; i < n; i++ {
		b, err := s.Pick(key, alive)
		if err != nil {
			names = append(names, "ERR")
			continue
		}
		names = append(names, b.Name)
	}
	return strings.Join(names, " ")
}

// except is an alive predicate that treats the named backends as dead.
func except(dead ...string) func(*lb.Backend) bool {
	return func(b *lb.Backend) bool {
		for _, d := range dead {
			if b.Name == d {
				return false
			}
		}
		return true
	}
}

func strategies() {
	fmt.Println("== strategies: backends a (weight 5), b (weight 1), c (weight 1)")

	a, b, c := pool()
	rr := lb.NewRoundRobin(a, b, c)
	fmt.Printf("round robin, 6 picks:                      %s\n", pickN(rr, 6, "", nil))
	fmt.Printf("round robin with b dead, 4 picks:          %s\n", pickN(rr, 4, "", except("b")))

	a, b, c = pool()
	swrr := lb.NewSmoothWeightedRoundRobin(a, b, c)
	fmt.Printf("smooth weighted round robin, 7 picks:      %s  (nginx: weights interleaved, not bursted)\n", pickN(swrr, 7, "", nil))

	a, b, c = pool()
	lc := lb.NewLeastConnections(a, b, c)
	a.Acquire()
	a.Acquire()
	b.Acquire()
	first, _ := lc.Pick("", nil)
	fmt.Printf("least connections, active a=2 b=1 c=0:     %s\n", first.Name)
	a.Release()
	a.Release()
	c.Acquire()
	c.Acquire()
	second, _ := lc.Pick("", nil)
	fmt.Printf("least connections, active a=0 b=1 c=2:     %s\n", second.Name)

	a, b, c = pool()
	ch := lb.NewConsistentHash(160, a, b, c)
	keys := []string{"user-1", "user-2", "user-3", "user-4", "user-5", "user-6"}
	before := map[string]string{}
	var line []string
	for _, k := range keys {
		got, _ := ch.Pick(k, nil)
		again, _ := ch.Pick(k, nil)
		before[k] = got.Name
		sticky := ""
		if got != again {
			sticky = "!"
		}
		line = append(line, k+"->"+got.Name+sticky)
	}
	fmt.Printf("consistent hash (160 vnodes), sticky keys: %s\n", strings.Join(line, " "))
	victim := before[keys[0]]
	moved, kept := 0, 0
	line = line[:0]
	for _, k := range keys {
		got, _ := ch.Pick(k, except(victim))
		if got.Name != before[k] {
			moved++
			line = append(line, k+"->"+got.Name)
		} else {
			kept++
		}
	}
	fmt.Printf("consistent hash with %s dead:               %d keys moved (%s), %d stayed put\n",
		victim, moved, strings.Join(line, " "), kept)

	a, b, c = pool()
	p2c := lb.NewPowerOfTwoChoices(rand.New(rand.NewPCG(1, 2)), a, b, c)
	for i := 0; i < 5; i++ {
		a.Acquire() // a is the hot backend
	}
	counts := map[string]int{}
	for i := 0; i < 30; i++ {
		got, _ := p2c.Pick("", nil)
		counts[got.Name]++
	}
	fmt.Printf("power of two choices, a has 5 active, 30 picks: a=%d b=%d c=%d (never the busier of the two sampled)\n",
		counts["a"], counts["b"], counts["c"])
}

// manualClock is the health checker's clock; the demo advances it instead
// of sleeping through the cooldown.
type manualClock struct{ t time.Time }

func (m *manualClock) now() time.Time          { return m.t }
func (m *manualClock) advance(d time.Duration) { m.t = m.t.Add(d) }

func proxyWithHealth() error {
	fmt.Println("== reverse proxy: round robin over httptest backends a, b, c on 127.0.0.1, eject after 2 failures for 30s")

	var cBroken atomic.Bool
	cBroken.Store(true)
	handler := func(name string) http.HandlerFunc {
		return func(w http.ResponseWriter, _ *http.Request) {
			if name == "c" && cBroken.Load() {
				http.Error(w, "c is broken", http.StatusInternalServerError)
				return
			}
			_, _ = io.WriteString(w, "hello from "+name)
		}
	}

	var backends []*lb.Backend
	for _, name := range []string{"a", "b", "c"} {
		srv := httptest.NewServer(handler(name)) // httptest listens on 127.0.0.1 only
		defer srv.Close()
		be, err := lb.NewHTTPBackend(name, 1, srv.URL)
		if err != nil {
			return err
		}
		backends = append(backends, be)
	}

	clock := &manualClock{t: time.Unix(1_700_000_000, 0)}
	proxy, err := lb.NewProxy(lb.ProxyConfig{
		Strategy: lb.NewRoundRobin(backends...),
		Backends: backends,
		Health:   lb.NewPassiveHealth(2, 30*time.Second, clock.now),
	})
	if err != nil {
		return err
	}
	front := httptest.NewServer(proxy)
	defer front.Close()
	client := front.Client()

	step := 0
	servedBy := map[int]string{} // request number -> backend, checked below
	send := func(note string) error {
		step++
		resp, err := client.Get(front.URL + "/")
		if err != nil {
			return err
		}
		body, err := io.ReadAll(resp.Body)
		resp.Body.Close()
		if err != nil {
			return err
		}
		by := resp.Header.Get("X-Served-By")
		if by == "" {
			by = "-"
		}
		servedBy[step] = by
		fmt.Printf("request %2d: %d served-by=%s body=%q%s\n", step, resp.StatusCode, by, strings.TrimSpace(string(body)), note)
		return nil
	}

	notes := []string{"", "", "  (c failure 1)", "", "", "  (c failure 2: c ejected)", "", "", ""}
	for _, n := range notes {
		if err := send(n); err != nil {
			return err
		}
	}

	clock.advance(31 * time.Second)
	cBroken.Store(false)
	fmt.Println("... 31s later (cooldown over) and c has been fixed: c is readmitted on probation")
	for i := 0; i < 3; i++ {
		if err := send(""); err != nil {
			return err
		}
	}

	// The demo doubles as a smoke test (make run-all): fail loudly if the
	// proxy did not behave as the lines above claim.
	for i := 7; i <= 9; i++ {
		if servedBy[i] == "c" {
			return fmt.Errorf("request %d reached c while it was ejected", i)
		}
	}
	if servedBy[11] != "c" {
		return fmt.Errorf("c was not readmitted after the cooldown (request 11 went to %s)", servedBy[11])
	}
	fmt.Println("OK: c was ejected after 2 failures and readmitted after the cooldown")
	return nil
}

func advanced() error {
	fmt.Println("== advanced proxy: round robin, outlier ejection after 3 failures, 2 attempts per request, 20% retry budget, metrics")
	var backends []*lb.Backend
	for _, name := range []string{"a", "b", "c"} {
		name := name
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
			if name == "c" {
				http.Error(w, "c is failing", http.StatusServiceUnavailable)
				return
			}
			_, _ = io.WriteString(w, "hello from "+name)
		}))
		defer srv.Close()
		be, err := lb.NewHTTPBackend(name, 1, srv.URL)
		if err != nil {
			return err
		}
		backends = append(backends, be)
	}
	clock := &manualClock{t: time.Unix(1_700_000_000, 0)}
	oc := lb.DefaultOutlierConfig()
	oc.Consecutive5xx = 3
	oc.MaxEjectionPercent = 34
	metrics := lb.NewProxyMetrics()
	proxy, err := lb.NewProxy(lb.ProxyConfig{
		Strategy: lb.NewRoundRobin(backends...),
		Backends: backends,
		Outlier:  lb.NewOutlierDetector(oc, clock.now, backends...),
		Retry:    &lb.RetryPolicy{MaxAttempts: 2, Budget: lb.NewRetryBudget(0.2, 5, 20, clock.now)},
		Metrics:  metrics,
	})
	if err != nil {
		return err
	}
	front := httptest.NewServer(proxy.Handler())
	defer front.Close()
	client := front.Client()
	var line []string
	for i := 1; i <= 9; i++ {
		resp, err := client.Get(front.URL + "/")
		if err != nil {
			return err
		}
		_, _ = io.Copy(io.Discard, resp.Body)
		resp.Body.Close()
		if resp.StatusCode != http.StatusOK {
			return fmt.Errorf("request %d: status %d, retries should have hidden c", i, resp.StatusCode)
		}
		line = append(line, fmt.Sprintf("%s(%s)", resp.Header.Get("X-Served-By"), resp.Header.Get("X-Attempts")))
	}
	fmt.Printf("9 requests, served-by(attempts): %s\n", strings.Join(line, " "))
	fmt.Printf("every client got 200; c failed %v times, was ejected %v time(s), %v retries were made\n",
		metrics.Requests.Value("c", "503"), metrics.Ejections.Value("c", "consecutive_5xx"), metrics.Retries.Value("retried"))
	resp, err := client.Get(front.URL + "/metrics")
	if err != nil {
		return err
	}
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	for _, l := range strings.Split(string(body), "\n") {
		if strings.HasPrefix(l, "lb_upstream_requests_total") || strings.HasPrefix(l, "lb_ejections_total{") || strings.HasPrefix(l, "lb_backend_up{") {
			fmt.Println("  /metrics:", l)
		}
	}
	if metrics.Ejections.Value("c", "consecutive_5xx") != 1 {
		return fmt.Errorf("c was not ejected")
	}

	pool := lb.NewPool(lb.PoolConfig{SlowStart: 30 * time.Second, SlowStartMinPercent: 10}, clock.now, backends[:2]...)
	d := lb.NewBackend("d", 1)
	pool.Add(d)
	var ramp []string
	for _, s := range []int{0, 6, 15, 24, 30} {
		at := clock.t
		clock.advance(time.Duration(s) * time.Second)
		ramp = append(ramp, fmt.Sprintf("%ds=%.0f%%", s, 100*pool.SlowStartFactor(d)))
		clock.t = at
	}
	fmt.Printf("slow start (30 s window, 10%% minimum), new backend d's weight: %s\n", strings.Join(ramp, " "))

	var zoned []*lb.Backend
	for i, z := range []string{"A", "A", "A", "B", "B", "B"} {
		b := lb.NewBackend(fmt.Sprintf("%s%d", strings.ToLower(z), i%3+1), 1)
		b.Zone = z
		zoned = append(zoned, b)
	}
	za := lb.NewZoneAware("A", 1.4, rand.New(rand.NewPCG(3, 4)), zoned...)
	var shares []string
	for dead := 0; dead <= 3; dead++ {
		alive := func(b *lb.Backend) bool { return !(b.Zone == "A" && int(b.Name[1]-'0') <= dead) }
		shares = append(shares, fmt.Sprintf("%d/3 healthy=%.0f%%", 3-dead, 100*za.LocalShare(alive)))
	}
	fmt.Printf("zone-aware (proxy in zone A, overprovisioning 1.4), share kept in A: %s\n", strings.Join(shares, ", "))
	fmt.Println("OK: retries hid the failing backend, outlier detection ejected it, metrics recorded both")
	return nil
}
