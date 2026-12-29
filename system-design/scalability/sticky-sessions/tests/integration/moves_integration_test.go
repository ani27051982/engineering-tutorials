//go:build integration

package integration

// What happens to a cart while its session moves, and around crashes: an
// acknowledged write must survive parallel requests, broken uploads, slow
// backends, idle users and the loss of any one backend.
//
// Author: Animesh Kumar Dubey

import (
	"fmt"
	"io"
	"math/rand"
	"net"
	"net/http"
	"net/http/httptest"
	"net/http/httputil"
	"net/url"
	"strings"
	"sync"
	"testing"
	"time"

	sticky "tutorials/system-design/scalability/sticky-sessions"
)

func syncCluster(method string) sticky.ClusterConfig {
	return sticky.ClusterConfig{Method: method, Replication: sticky.ReplicateSync, Migrate: true}
}

func (b *browser) read() reply { b.t.Helper(); return b.do("GET", "/session") }

func secondary(b *browser) string { return strings.Split(b.cookies[sticky.CookieName], ".")[3] }

func wantItems(t *testing.T, r reply, what string, items ...string) {
	t.Helper()
	have := map[string]bool{}
	for _, i := range r.view.Items {
		have[i] = true
	}
	for _, i := range items {
		if !have[i] {
			t.Fatalf("%s: %q is missing from %+v (status %d)", what, i, r.view, r.code)
		}
	}
}

// Bug: the stick table named the new owner before that owner had the cart.
// The second of two parallel requests then found nothing, started an empty
// cart, and its acknowledged write was overwritten a moment later.
func TestParallelRequestsDuringAMoveKeepEveryWrite(t *testing.T) {
	e := newEnv(t, syncCluster("consistent-hash"))
	var users []*browser
	for i := 0; i < 80; i++ {
		b := e.browser(t)
		b.write("a")
		users = append(users, b)
	}
	e.c.AddBackend()
	moved := 0
	for _, b := range users {
		var wg sync.WaitGroup
		codes := make([]int, 4)
		for k := range codes {
			wg.Add(1)
			go func() {
				defer wg.Done()
				req, _ := http.NewRequest("POST", fmt.Sprintf("%s/session/items?item=p%d", e.url, k), nil)
				req.AddCookie(&http.Cookie{Name: "sid", Value: b.cookies["sid"]})
				resp, err := http.DefaultClient.Do(req)
				if err != nil {
					t.Error(err)
					return
				}
				resp.Body.Close()
				codes[k] = resp.StatusCode
			}()
		}
		wg.Wait()
		r := b.read()
		if r.view.Backend == "b5" {
			moved++
		}
		for k, code := range codes {
			if code == http.StatusOK {
				wantItems(t, r, "after four parallel writes", "a", fmt.Sprint("p", k))
			}
		}
	}
	if moved == 0 {
		t.Fatal("setup: nobody moved to the new backend")
	}
}

// Bug: a request whose body broke off had already moved its session in the
// stick table, without the cart.
func TestBrokenUploadDoesNotMoveTheSession(t *testing.T) {
	e := newEnv(t, syncCluster("consistent-hash"))
	var users []*browser
	for i := 0; i < 40; i++ {
		b := e.browser(t)
		b.write("a")
		users = append(users, b)
	}
	e.c.AddBackend()
	for _, b := range users {
		conn, err := net.Dial("tcp", strings.TrimPrefix(e.url, "http://"))
		if err != nil {
			t.Fatal(err)
		}
		fmt.Fprintf(conn, "POST /session/items?item=x HTTP/1.1\r\nHost: t\r\nCookie: sid=%s\r\nContent-Length: 10\r\n\r\nabc", b.cookies["sid"])
		_ = conn.(*net.TCPConn).CloseWrite()
		_, _ = io.ReadAll(conn)
		conn.Close()
		wantItems(t, b.read(), "after a broken upload", "a")
	}
}

// Bug: opening a long-lived connection on the new backend marked the session
// as moved, although the connection does not touch the cart.
func TestOpeningAConnectionDoesNotMoveTheCart(t *testing.T) {
	e := newEnv(t, syncCluster("consistent-hash"))
	var users []*browser
	for i := 0; i < 40; i++ {
		b := e.browser(t)
		b.write("a")
		users = append(users, b)
	}
	e.c.AddBackend()
	for i, b := range users {
		conn, _ := openStream(t, e, b, fmt.Sprint("u", i))
		wantItems(t, b.read(), "after opening a connection", "a")
		conn.Close()
	}
}

// Bug: a request that asks for an upgrade (curl --http2 does) and gets an
// ordinary answer went past the rules for a move. The new owner started an
// empty cart, and the acknowledged item was gone after the next request.
func TestIgnoredUpgradeIsAnOrdinaryRequest(t *testing.T) {
	e := newEnv(t, syncCluster("consistent-hash"))
	var users []*browser
	for i := 0; i < 40; i++ {
		b := e.browser(t)
		b.write("a")
		users = append(users, b)
	}
	e.c.AddBackend()
	moved := 0
	for _, b := range users {
		b.header = http.Header{"Connection": {"Upgrade, HTTP2-Settings"}, "Upgrade": {"h2c"}, "Http2-Settings": {"AAMAAABkAAQAoAAAAAIAAAAA"}}
		r := b.write("b")
		b.header = nil
		if r.view.Backend == "b5" {
			moved++
		}
		wantItems(t, r, "answer to the write", "a", "b")
		wantItems(t, b.read(), "after the write", "a", "b")
	}
	if moved == 0 {
		t.Fatal("no session moved, so this test shows nothing")
	}
}

// Bug: when the secondary went away, the cart had a single copy until the
// next write, however often the user came back to read it.
func TestLostSecondaryIsReplacedOnTheNextRead(t *testing.T) {
	for name, lose := range map[string]func(e *env, node string){
		"crash":   func(e *env, node string) { _ = e.c.Kill(node); e.c.CheckHealth() },
		"restart": func(e *env, node string) { _ = e.c.Kill(node); _ = e.c.Restart(node); e.c.CheckHealth() },
		"drain and stop": func(e *env, node string) {
			_ = e.c.Pool.Drain(node, time.Minute)
			e.c.CheckHealth()
			_ = e.c.Kill(node)
		},
	} {
		t.Run(name, func(t *testing.T) {
			e := newEnv(t, syncCluster("cookie"))
			b := e.browser(t)
			home := b.write("a").view.Backend
			lose(e, secondary(b))
			wantItems(t, b.read(), "after the secondary went away", "a")
			_ = e.c.Kill(home)
			wantItems(t, b.read(), "after the owner went away too", "a")
		})
	}
}

// Bug: a home that crashed and came back empty before the user's next request
// answered with an empty cart, although the secondary had a copy.
func TestRestartedHomeAsksTheSecondary(t *testing.T) {
	for _, method := range []string{"cookie", "consistent-hash"} {
		e := newEnv(t, syncCluster(method))
		b := e.browser(t)
		home := b.write("a").view.Backend
		_ = e.c.Kill(home)
		_ = e.c.Restart(home)
		e.c.CheckHealth()
		r := b.read()
		wantItems(t, r, method+" after a quick restart", "a")
		if r.view.Backend != home {
			t.Fatalf("%s: served by %s, want the home %s", method, r.view.Backend, home)
		}
	}
}

// Bug: the proxy forgot where a session lived as soon as it was idle (30 min
// here), so a pool change in the pause, or an expired cookie, cost the cart.
func TestIdleUserFindsTheCartAgain(t *testing.T) {
	for _, c := range []struct {
		method string
		idle   time.Duration
	}{{"consistent-hash", 31 * time.Minute}, {"session-hash", 20 * time.Hour}, {"cookie", 9 * time.Hour}} {
		e := newEnv(t, syncCluster(c.method))
		var users []*browser
		for i := 0; i < 20; i++ {
			b := e.browser(t)
			b.write("a")
			users = append(users, b)
		}
		e.c.AddBackend()
		e.clock.Advance(c.idle)
		for _, b := range users {
			wantItems(t, b.read(), fmt.Sprintf("%s, idle for %s", c.method, c.idle), "a")
		}
	}
}

// Bug: sessions were never removed, and every visitor got one, also those
// who never put anything into it.
func TestBackendsForgetOldSessions(t *testing.T) {
	e := newEnv(t, syncCluster("consistent-hash"))
	held := func() (n int) {
		for _, id := range e.c.Running() {
			owned, replicas := e.c.Backend(id).Store().Counts()
			n += owned + replicas
		}
		return n
	}
	for i := 0; i < 50; i++ {
		e.browser(t).read()
	}
	if n := held(); n != 0 {
		t.Fatalf("50 visitors who only read left %d sessions", n)
	}
	b := e.browser(t)
	b.write("a")
	if n := held(); n != 2 {
		t.Fatalf("one cart takes %d places, want owner and secondary", n)
	}
	e.clock.Advance(20 * time.Hour)
	b.read() // still used: the owner keeps it and refreshes the copy
	e.clock.Advance(20 * time.Hour)
	if n := held(); n != 2 {
		t.Fatalf("a cart read 20 hours ago has %d copies, want 2", n)
	}
	e.clock.Advance(5 * time.Hour)
	if n := held(); n != 0 {
		t.Fatalf("%d sessions a day after the last request", n)
	}
}

// front puts a reverse proxy that can misbehave before a running backend.
func (e *env) front(t *testing.T, node string, before func(w http.ResponseWriter, r *http.Request) bool) {
	t.Helper()
	target, _ := url.Parse(e.c.Pool.URL(node))
	rp := httputil.NewSingleHostReverseProxy(target)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !before(w, r) {
			rp.ServeHTTP(w, r)
		}
	}))
	t.Cleanup(srv.Close)
	e.c.Pool.Add(node, srv.URL)
}

// Bug: when the previous owner answered an error, the new owner started an
// empty cart, and the full one at the previous owner was never asked again.
func TestFailedHandOverIsTriedAgain(t *testing.T) {
	cfg := syncCluster("cookie")
	cfg.Replication = sticky.ReplicateNone
	e := newEnv(t, cfg)
	b := e.browser(t)
	home := b.write("a").view.Backend
	var mu sync.Mutex
	failing := true
	e.front(t, home, func(w http.ResponseWriter, r *http.Request) bool {
		mu.Lock()
		defer mu.Unlock()
		if failing && strings.HasPrefix(r.URL.Path, "/internal/sessions/") {
			http.Error(w, "too busy", http.StatusInternalServerError)
			return true
		}
		return false
	})
	delete(b.cookies, sticky.CookieName) // placed again: the session has to move
	r := b.read()
	if r.view.Backend == home {
		delete(b.cookies, sticky.CookieName)
		r = b.read()
	}
	if r.code != http.StatusServiceUnavailable || r.header.Get("Retry-After") == "" {
		t.Fatalf("the hand-over failed and the answer was %d %+v", r.code, r.view)
	}
	mu.Lock()
	failing = false
	mu.Unlock()
	wantItems(t, b.read(), "after the second try", "a")
}

// Bug: a cart that started again at version 1 could not be copied over an
// older one on the secondary, and the copy was counted as made all the same.
func TestOldCopyDoesNotBlockTheNewOne(t *testing.T) {
	e := newEnv(t, syncCluster("consistent-hash"))
	b := e.browser(t)
	home := b.write("old1").view.Backend
	b.write("old2")
	_ = e.c.Kill(home)
	b.read()
	e.clock.Advance(31 * time.Minute)
	_ = e.c.Restart(home)
	e.c.CheckHealth()
	b.write("new")
	_ = e.c.Kill(home)
	wantItems(t, b.read(), "after the second crash", "new")
}

// Bug: a spilled request whose owner had crashed answered 502 until the next
// health check, although the secondary had the cart.
func TestSpillWithADeadOwnerFailsOver(t *testing.T) {
	e := newEnv(t, syncCluster("bounded"))
	b := e.browser(t)
	owner := b.write("a").view.Backend
	for i := 0; i < 20; i++ {
		e.c.Pool.Acquire(owner) // so its requests spill
	}
	_ = e.c.Kill(owner)
	r := b.write("b")
	if r.view.Owner == owner {
		t.Fatalf("still owned by the dead %s", owner)
	}
	wantItems(t, r, "after the failover", "a", "b")
	if !strings.Contains(e.metrics(t), fmt.Sprintf(`sticky_backend_down_total{backend=%q,cause="refused"} 1`, owner)) {
		t.Error("the dead owner was not taken out")
	}
}

// Bug: opening a long-lived connection after a crash answered 502. It is
// often the first request a client sends then.
func TestConnectionOpensElsewhereAfterACrash(t *testing.T) {
	e := newEnv(t, syncCluster("cookie"))
	b := e.browser(t)
	home := b.write("a").view.Backend
	_ = e.c.Kill(home)
	conn, rd := openStream(t, e, b, "alice")
	fmt.Fprintln(conn, "ping")
	if line, _ := rd.ReadString('\n'); !strings.HasSuffix(strings.TrimSpace(line), ": ping") || strings.HasPrefix(line, home+":") {
		t.Fatalf("echo %q", line)
	}
	wantItems(t, b.read(), "after the failover", "a")
}

// Two carts per method go through a hundred rounds of parallel requests, with
// a crash, a restart, a drain, a new backend or a false alarm in each. Before
// a crash every cart has been read once, so it has its two copies. Whatever
// the timing, no acknowledged item may be missing.
func TestNoAcknowledgedWriteIsLostInRandomRounds(t *testing.T) {
	for i, method := range []string{"cookie", "consistent-hash", "session-hash", "bounded"} {
		t.Run(method, func(t *testing.T) {
			rng := rand.New(rand.NewSource(int64(i + 1)))
			e := newEnv(t, syncCluster(method))
			users := []*browser{e.browser(t), e.browser(t)}
			acked := make([][]string, len(users))
			for _, b := range users {
				b.write("first")
			}
			for round := 0; round < 25; round++ {
				running := e.c.Running()
				victim := running[rng.Intn(len(running))]
				crash := false
				switch rng.Intn(5) {
				case 0, 1:
					crash = len(running) > 2
				case 2:
					e.c.AddBackend()
				case 3:
					e.c.Pool.MarkDown(victim) // a false alarm: the backend is fine
				case 4:
					if len(running) > 3 {
						_ = e.c.Pool.Drain(victim, time.Second)
					}
				}
				var wg sync.WaitGroup
				var mu sync.Mutex
				for u, b := range users {
					for k := 0; k < 3; k++ {
						item := fmt.Sprintf("r%d-%d", round, k)
						cookies := []*http.Cookie{{Name: "sid", Value: b.cookies["sid"]}, {Name: sticky.CookieName, Value: b.cookies[sticky.CookieName]}}
						wg.Add(1)
						go func() {
							defer wg.Done()
							req, _ := http.NewRequest("POST", e.url+"/session/items?item="+item, nil)
							for _, c := range cookies {
								req.AddCookie(c)
							}
							resp, err := http.DefaultClient.Do(req)
							if err != nil {
								t.Error(err)
								return
							}
							resp.Body.Close()
							if resp.StatusCode == http.StatusOK {
								mu.Lock()
								acked[u] = append(acked[u], item)
								mu.Unlock()
							}
						}()
					}
				}
				if crash {
					_ = e.c.Kill(victim)
				}
				wg.Wait()
				if crash {
					_ = e.c.Restart(victim)
				}
				e.clock.Advance(2 * time.Second)
				e.c.CheckHealth()
				for u, b := range users {
					r := b.read()
					if r.code != http.StatusOK {
						r = b.read()
					}
					// A session keeps its newest items only.
					newest := acked[u][max(0, len(acked[u])-10):]
					wantItems(t, r, fmt.Sprintf("round %d, crash of %s: %v", round, victim, crash), newest...)
				}
			}
		})
	}
}

// Two proxies in front of the same backends, each with a stick table of its
// own. The cookie carries the decision, so a user may come through either.
// Each proxy counts epochs for itself: one that is behind has to catch up, not
// to turn the user away.
func TestUsersMaySwitchBetweenTwoProxies(t *testing.T) {
	cfg := syncCluster("cookie")
	cfg.Secret = []byte("shared by both proxies")
	e := newEnv(t, cfg)
	pool := sticky.NewPool(e.clock, sticky.NewStickTable(30*time.Minute, 0))
	for _, id := range e.c.Running() {
		pool.Add(id, e.c.Pool.URL(id))
	}
	m, _ := sticky.NewMethod("cookie", 0, sticky.NewCookieCodec("k1", cfg.Secret))
	second, err := sticky.NewProxy(sticky.ProxyConfig{Method: m, Pool: pool, Clock: e.clock, Migrate: true})
	if err != nil {
		t.Fatal(err)
	}
	front := httptest.NewServer(second.PublicHandler())
	defer front.Close()
	b := e.browser(t)
	urls := []string{b.base, front.URL}
	var want []string
	for i := 0; i < 9; i++ {
		b.base = urls[i%2]
		switch i {
		case 2, 6: // moves that the other proxy does not see
			for k := 0; k < 3; k++ {
				delete(b.cookies, sticky.CookieName)
				b.read()
			}
		case 4:
			_ = e.c.Kill(b.read().view.Backend)
			second.CloseIdle()
		}
		item := fmt.Sprint("i", i)
		r := b.write(item)
		want = append(want, item)
		wantItems(t, r, "through either proxy", want...)
	}
}
