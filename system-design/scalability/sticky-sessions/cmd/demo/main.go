// Command demo walks through every worked example of the lesson and prints
// what happens, then runs the real proxy in front of 4 real backends on
// loopback and breaks things on purpose.
//
//	go run ./cmd/demo          # or: make demo (make run-all runs it too)
//
// The examples are the same code as the golden files in
// tests/regression/golden, so their output never changes. The HTTP part
// checks itself: it exits with status 1 if the proxy does not behave as
// described.
//
// Author: Animesh Kumar Dubey
package main

import (
	"bufio"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"sort"
	"strings"
	"time"

	sticky "tutorials/system-design/scalability/sticky-sessions"
	"tutorials/system-design/scalability/sticky-sessions/internal/scenarios"
)

func main() {
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, "demo failed:", err)
		os.Exit(1)
	}
}

// view turns a scenario result into generic JSON values for printing.
func view(v any) map[string]any {
	data, _ := json.Marshal(v)
	var out map[string]any
	_ = json.Unmarshal(data, &out)
	return out
}

func list(v any) []map[string]any {
	var out []map[string]any
	for _, x := range v.([]any) {
		out = append(out, x.(map[string]any))
	}
	return out
}

// perNode formats a map of node to count in node order.
func perNode(v any) string {
	m := v.(map[string]any)
	keys := make([]string, 0, len(m))
	for k := range m {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	var parts []string
	for _, k := range keys {
		parts = append(parts, fmt.Sprintf("%s %v", k, m[k]))
	}
	return strings.Join(parts, ", ")
}

func header(n int, title string) {
	fmt.Printf("\n== %d. %s\n", n, title)
}

func run() error {
	loadAndCache()
	cookieHMAC()
	boundedLoads()
	failover()
	drain()
	rebalancing()
	return httpWalkthrough()
}

func loadAndCache() {
	g := view(scenarios.LoadAndCache())
	header(1, "load spread and cache warmth per affinity method")
	fmt.Println("  ", g["setup"])
	for _, m := range list(g["methods"]) {
		sp := m["spread"].(map[string]any)
		fmt.Printf("    %-16s CV %.3f  max/avg %.3f  cache hit %5.1f%%  requests: %s\n", m["method"], sp["cv"], sp["max_over_avg"], m["cache_hit_pct"], perNode(m["requests_per_node"]))
	}
	fmt.Println("    cache size per node: round robin hit % versus consistent hash hit % (database reads saved)")
	for _, r := range list(g["cache_sweep"]) {
		fmt.Printf("      %5.0f users: %5.1f%% vs %5.1f%% (%.1f%% fewer reads)\n", r["cache_users_per_node"], r["round_robin_hit_pct"], r["consistent_hash_hit_pct"], r["database_reads_saved_pct"])
	}
}

func cookieHMAC() {
	g := view(scenarios.CookieHMAC())
	header(2, "the HMAC cookie: "+g["format"].(string))
	for _, s := range list(g["steps"]) {
		fmt.Printf("    t=%6.0fs %-48s -> %-3s %-9s %s\n", s["at_s"], s["action"], s["node"], s["reason"], s["comment"])
	}
}

func boundedLoads() {
	g := view(scenarios.BoundedLoads())
	header(3, "consistent hashing with bounded loads")
	fmt.Printf("   %s; hot user %s sends %v%% of requests, home %s\n", g["setup"], g["hot_user"], g["hot_user_share"], g["hot_user_home"])
	for _, r := range list(g["rows"]) {
		name := fmt.Sprintf("c = %v (cap %v)", r["bound"], r["cap"])
		if r["bound"].(float64) == 0 {
			name = "plain ring"
		}
		fmt.Printf("    %-20s max/avg %.3f  CV %.3f  on home %5.1f%%  users split %3.0f  hot user: %s\n", name, r["max_over_avg"], r["cv"], r["on_home_node_pct"], r["users_on_more_than_one_node"], perNode(r["hot_user_requests_per_node"]))
	}
}

func failover() {
	g := view(scenarios.FailoverAndReplication())
	header(4, "a backend crashes: what the user sees")
	fmt.Println("  ", g["setup"])
	for _, r := range list(g["rows"]) {
		fmt.Printf("    %-34s failover: intact %3.0f stale %3.0f lost %3.0f | switch back: intact %3.0f lost %3.0f\n", r["mode"],
			r["intact_after_failover"], r["stale_after_failover"], r["lost_after_failover"], r["intact_after_switch_back"], r["lost_after_switch_back"])
		for _, line := range r["example_user"].([]any) {
			fmt.Println("        ", line)
		}
	}
	for _, c := range list(g["reordered_copies"]) {
		fmt.Printf("    replica copy %-22s applied: %v\n", c["apply"], c["applied"])
	}
}

func drain() {
	g := view(scenarios.DrainAndConnections())
	header(5, "draining a backend with sessions and long-lived connections")
	fmt.Println("  ", g["setup"])
	for _, r := range list(g["runs"]) {
		e := r["ended"].(map[string]any)
		fmt.Printf("    max drain %4.0f s: ended by %s after %.0f s with %v sessions left; %v migrated on their next request, %v lost; connections reconnected to %s\n",
			r["max_drain_s"], e["reason"], e["after_s"], e["sessions_remaining"], r["sessions_migrated_after"], r["sessions_lost"], perNode(r["connections_reconnected_to"]))
	}
}

func rebalancing() {
	g := view(scenarios.Rebalancing())
	header(6, "adding b5: who moves")
	fmt.Println("  ", g["setup"])
	for _, r := range list(g["rows"]) {
		fmt.Printf("    %-16s moved %5.1f%% (theory %3.0f%%)  b5 gets %4.1f%% of existing, %4.1f%% of new users  lost without migration %v\n",
			r["method"], r["existing_users_moved_pct"], r["theory_pct"], r["new_node_share_of_existing_pct"], r["new_node_share_of_new_users_pct"], r["lost_without_migration"])
	}
	rm := g["remove_b2"].(map[string]any)
	fmt.Printf("    removing b2 instead: ring moves %v%% (exactly b2's users), mod N moves %v%%\n", rm["ring_moved_pct"], rm["mod_n_moved_pct"])
}

// client is one browser: it keeps the sid and lb cookies.
type client struct {
	base    string
	cookies map[string]string
}

type answer struct {
	code   int
	reason string
	view   sticky.SessionView
}

func (c *client) do(method, path string) (answer, error) {
	req, _ := http.NewRequest(method, c.base+path, nil)
	for k, v := range c.cookies {
		req.AddCookie(&http.Cookie{Name: k, Value: v})
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return answer{}, err
	}
	defer resp.Body.Close()
	for _, ck := range resp.Cookies() {
		c.cookies[ck.Name] = ck.Value
	}
	a := answer{code: resp.StatusCode, reason: resp.Header.Get(sticky.HeaderReason)}
	data, _ := io.ReadAll(resp.Body)
	if resp.StatusCode == http.StatusOK {
		_ = json.Unmarshal(data, &a.view)
	}
	return a, nil
}

func (c *client) expect(method, path string, check func(answer) error) (answer, error) {
	a, err := c.do(method, path)
	if err != nil {
		return a, err
	}
	fmt.Printf("    %-4s %-26s %d via %-3s owner %-3s %-9s source %-8s version %d %v\n", method, path, a.code, a.view.Backend, a.view.Owner, a.reason, a.view.Source, a.view.Version, a.view.Items)
	if a.code != http.StatusOK {
		return a, fmt.Errorf("%s %s: status %d", method, path, a.code)
	}
	if check != nil {
		if err := check(a); err != nil {
			return a, fmt.Errorf("%s %s: %w", method, path, err)
		}
	}
	return a, nil
}

// httpWalkthrough runs the real proxy and backends and checks what they answer.
func httpWalkthrough() error {
	header(7, "the real proxy in front of 4 backends (loopback, cookie affinity, sync replica, migration)")
	clock := sticky.NewManualClock(sticky.Epoch)
	seq := 0
	c, err := sticky.StartCluster(sticky.ClusterConfig{Backends: 4, Method: "cookie", Replication: sticky.ReplicateSync, Migrate: true, Clock: clock,
		// Readable, repeatable session ids so the output is the same on every
		// run; the real server uses 128 random bits.
		NewSessionID: func() string { seq++; return fmt.Sprintf("demo-%04d", seq) }})
	if err != nil {
		return err
	}
	defer c.Close()
	front := httptest.NewServer(c.Proxy.Handler())
	defer front.Close()

	alice := &client{base: front.URL, cookies: map[string]string{}}
	first, err := alice.expect("POST", "/session/items?item=book", nil)
	if err != nil {
		return err
	}
	home := first.view.Backend
	for _, item := range []string{"pen", "lamp"} {
		if _, err := alice.expect("POST", "/session/items?item="+item, func(a answer) error {
			if a.view.Backend != home {
				return fmt.Errorf("moved from %s to %s", home, a.view.Backend)
			}
			return nil
		}); err != nil {
			return err
		}
	}
	fmt.Printf("    alice is pinned to %s by the lb cookie (%s)\n", home, alice.cookies[sticky.CookieName])

	good := alice.cookies[sticky.CookieName]
	parts := strings.Split(good, ".")
	forged := strings.Replace(good, "."+parts[2]+".", "."+other(parts[2], parts[3])+".", 1)
	alice.cookies[sticky.CookieName] = forged
	fmt.Println("    alice edits her cookie to name another backend:")
	a, err := alice.expect("GET", "/session", func(a answer) error {
		if a.reason != "tampered" || a.view.Version != 3 {
			return fmt.Errorf("want reason tampered and version 3, got %s and %d", a.reason, a.view.Version)
		}
		return nil
	})
	if err != nil {
		return err
	}
	fmt.Printf("    the MAC failed, the proxy placed her on %s and the backend pulled her cart from %s: nothing lost\n", a.view.Backend, home)
	home = a.view.Backend

	fmt.Printf("    %s crashes (its memory is gone):\n", home)
	if err := c.Kill(home); err != nil {
		return err
	}
	a, err = alice.expect("GET", "/session", func(a answer) error {
		if a.view.Backend == home || a.view.Version != 3 || a.reason != "failover" {
			return fmt.Errorf("want failover with version 3 on another backend, got %s %s v%d", a.reason, a.view.Backend, a.view.Version)
		}
		return nil
	})
	if err != nil {
		return err
	}
	fmt.Printf("    the refused connection took %s out, the request was retried on the replica holder %s, cart intact\n", home, a.view.Backend)
	home = a.view.Backend

	fmt.Println("    alice opens a long-lived connection; the proxy records it in its routing table:")
	conn, rd, err := openStream(front.URL, alice)
	if err != nil {
		return err
	}
	defer conn.Close()
	fmt.Fprintln(conn, "hello")
	line, err := rd.ReadString('\n')
	if err != nil || strings.TrimSpace(line) != home+": hello" {
		return fmt.Errorf("echo: got %q (%v), want %q", line, err, home+": hello")
	}
	fmt.Printf("      sent hello, got %q\n", strings.TrimSpace(line))
	resp, err := http.Post(front.URL+"/push/alice", "text/plain", strings.NewReader("your order shipped"))
	if err != nil {
		return err
	}
	resp.Body.Close()
	line, err = rd.ReadString('\n')
	if err != nil || strings.TrimSpace(line) != "push: your order shipped" {
		return fmt.Errorf("push: got %q (%v)", line, err)
	}
	fmt.Printf("      POST /push/alice found her connection on %s: got %q\n", home, strings.TrimSpace(line))

	fmt.Printf("    %s starts draining (max 60 s):\n", home)
	resp, err = http.Post(front.URL+"/admin/drain?node="+home+"&max=60s", "", nil)
	if err != nil {
		return err
	}
	resp.Body.Close()
	before := c.Proxy.Metrics().Requests.SumWhere(0, home)
	for i := 0; i < 6; i++ {
		visitor := &client{base: front.URL, cookies: map[string]string{}}
		if _, err := visitor.do("GET", "/session"); err != nil {
			return err
		}
	}
	if after := c.Proxy.Metrics().Requests.SumWhere(0, home); after != before {
		return fmt.Errorf("%v new visitors landed on the draining backend", after-before)
	}
	if _, err := alice.expect("POST", "/session/items?item=mug", func(a answer) error {
		if a.view.Backend != home {
			return fmt.Errorf("an existing session left its draining backend")
		}
		return nil
	}); err != nil {
		return err
	}
	clock.Advance(61 * time.Second)
	events := c.CheckHealth()
	if len(events) != 1 || events[0].Reason != "deadline" {
		return fmt.Errorf("want one drain ended by the deadline, got %+v", events)
	}
	_ = conn.SetReadDeadline(time.Now().Add(5 * time.Second))
	line, err = rd.ReadString('\n')
	if strings.TrimSpace(line) != "bye: draining" {
		return fmt.Errorf("want the connection closed with a goodbye, got %q (%v)", line, err)
	}
	fmt.Printf("      61 s later the deadline ends the drain; the connection gets %q and closes\n", strings.TrimSpace(line))
	if _, err := alice.expect("GET", "/session", func(a answer) error {
		if a.view.Backend == home || a.view.Version != 4 {
			return fmt.Errorf("want version 4 on another backend, got v%d on %s", a.view.Version, a.view.Backend)
		}
		return nil
	}); err != nil {
		return err
	}
	fmt.Println("    alice's next request moves her cart off the drained backend; 6 new visitors during the drain never landed on it")

	m := c.Proxy.Metrics()
	fmt.Printf("    proxy metrics: requests %v, cookie rejected (tampered) %v, retries %v, drains %v\n",
		m.Requests.SumWhere(1, "200"), m.Rejected.SumWhere(0, "tampered"), m.Retries.SumWhere(0, "retried"), m.Drains.SumWhere(0, "deadline"))
	fmt.Println("  OK")
	return nil
}

// other returns a backend name different from both arguments.
func other(a, b string) string {
	for _, n := range []string{"b1", "b2", "b3", "b4"} {
		if n != a && n != b {
			return n
		}
	}
	return "b1"
}

// openStream opens GET /stream?user=alice with Upgrade through the proxy.
func openStream(base string, c *client) (net.Conn, *bufio.Reader, error) {
	conn, err := net.Dial("tcp", strings.TrimPrefix(base, "http://"))
	if err != nil {
		return nil, nil, err
	}
	var cookies []string
	for k, v := range c.cookies {
		cookies = append(cookies, k+"="+v)
	}
	sort.Strings(cookies)
	fmt.Fprintf(conn, "GET /stream?user=alice HTTP/1.1\r\nHost: demo\r\nConnection: Upgrade\r\nUpgrade: %s\r\nCookie: %s\r\n\r\n", sticky.UpgradeProtocol, strings.Join(cookies, "; "))
	rd := bufio.NewReader(conn)
	resp, err := http.ReadResponse(rd, nil)
	if err != nil {
		conn.Close()
		return nil, nil, err
	}
	if resp.StatusCode != http.StatusSwitchingProtocols {
		conn.Close()
		return nil, nil, fmt.Errorf("stream: status %d", resp.StatusCode)
	}
	fmt.Printf("      101 Switching Protocols from %s\n", resp.Header.Get(sticky.HeaderBackend))
	return conn, rd, nil
}
