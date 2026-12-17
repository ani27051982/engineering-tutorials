//go:build integration

// Integration tests for the advanced parts of the lesson over real
// 127.0.0.1 HTTP: storage shards that answer 421 to a client with an old
// ring while a node joins, the router's GET /metrics, and a short real
// load run whose metrics must add up.
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"

	chash "tutorials/system-design/consistent-hashing"
	"tutorials/system-design/consistent-hashing/internal/sim"
)

// httpClient is a smart client: it caches a View and the shard addresses,
// sends its ring version with every request and refreshes on 421.
type httpClient struct {
	c         *chash.Cluster
	urls      map[string]string
	view      *chash.View
	redirects int
}

func (h *httpClient) do(method, node, key string, body []byte) (*http.Response, error) {
	req, _ := http.NewRequest(method, h.urls[node]+"/kv/"+key, bytes.NewReader(body))
	req.Header.Set(chash.RingVersionHeader, strconv.FormatUint(h.view.Version, 10))
	return http.DefaultClient.Do(req)
}

func (h *httpClient) put(t *testing.T, key, value string) {
	t.Helper()
	for attempt := 0; attempt < 3; attempt++ {
		owners, _ := h.view.WriteOwners(key, h.c.RF())
		body, _ := json.Marshal(chash.Item{Value: value, Seq: h.c.NextSeq()})
		redirected := false
		for _, n := range owners {
			resp, err := h.do(http.MethodPut, n, key, body)
			if err != nil {
				t.Fatal(err)
			}
			_, _ = io.Copy(io.Discard, resp.Body)
			resp.Body.Close()
			if resp.StatusCode == http.StatusMisdirectedRequest {
				redirected = true
				break
			}
			if resp.StatusCode != http.StatusNoContent {
				t.Fatalf("put %s on %s: %d", key, n, resp.StatusCode)
			}
		}
		if !redirected {
			return
		}
		h.redirects++
		h.view = h.c.Membership().View() // refresh from the membership service
	}
	t.Fatalf("put %s: too many redirects", key)
}

func (h *httpClient) get(t *testing.T, key string) string {
	t.Helper()
	for attempt := 0; attempt < 3; attempt++ {
		owners, _ := h.view.ReadOwners(key, h.c.RF())
		resp, err := h.do(http.MethodGet, owners[0], key, nil)
		if err != nil {
			t.Fatal(err)
		}
		raw, _ := io.ReadAll(resp.Body)
		resp.Body.Close()
		switch resp.StatusCode {
		case http.StatusOK:
			var it chash.Item
			_ = json.Unmarshal(raw, &it)
			return it.Value
		case http.StatusMisdirectedRequest:
			var m chash.MisdirectedResponse
			_ = json.Unmarshal(raw, &m)
			if m.RingVersion <= h.view.Version {
				t.Fatalf("421 without a newer version: %s", raw)
			}
			h.redirects++
			h.view = h.c.Membership().View()
		default:
			t.Fatalf("get %s from %s: %d %s", key, owners[0], resp.StatusCode, raw)
		}
	}
	t.Fatalf("get %s: too many redirects", key)
	return ""
}

func TestShardsRedirectStaleClientsDuringAJoin(t *testing.T) {
	// Replication factor 1, so the keys e takes over leave their old owner
	// completely and a reader with the old ring must be redirected. (With
	// factor 2 the old primary stays on every list and old-view reads are
	// still served correctly; see TestOldViewReadIsServedWhileTheNodeStillOwnsTheKey.)
	c := chash.NewCluster(chash.NewMembership(100, chash.Nodes("a", "b", "c", "d")...), 1, true)
	urls := map[string]string{}
	for _, n := range []string{"a", "b", "c", "d", "e"} {
		srv := httptest.NewServer(chash.NewShardHandler(c, n))
		t.Cleanup(srv.Close)
		urls[n] = srv.URL
	}
	writer := &httpClient{c: c, urls: urls, view: c.Membership().View()}
	reader := &httpClient{c: c, urls: urls, view: c.Membership().View()}
	want := map[string]string{}
	for i := 0; i < 300; i++ {
		k := fmt.Sprintf("user-%d", i)
		want[k] = "v1"
		writer.put(t, k, "v1")
	}
	_, _ = c.Membership().BeginJoin(chash.Node{Name: "e"})
	for i := 0; i < 300; i += 2 { // writes during the join
		k := fmt.Sprintf("user-%d", i)
		want[k] = "v2"
		writer.put(t, k, "v2")
	}
	c.Stream()
	_, _ = c.Membership().FinishJoin("e")
	for k, v := range want {
		if got := reader.get(t, k); got != v {
			t.Fatalf("%s: %q, want %q", k, got, v)
		}
	}
	if writer.redirects != 1 || reader.redirects != 1 {
		t.Fatalf("redirects: writer %d, reader %d; each should refresh exactly once", writer.redirects, reader.redirects)
	}
}

func TestRouterMetricsOverRealHTTP(t *testing.T) {
	srv := startRouter(t, chash.NewRing(160, "a", "b", "c"), 2)
	for i := 0; i < 25; i++ {
		route(t, srv.URL, fmt.Sprintf("user-%d", i), 2)
	}
	resp, err := http.Get(srv.URL + "/metrics")
	if err != nil {
		t.Fatal(err)
	}
	text, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if ct := resp.Header.Get("Content-Type"); !strings.HasPrefix(ct, "text/plain") {
		t.Fatalf("content type %q", ct)
	}
	if got := sim.SumMetric(string(text), `chash_http_requests_total{handler="route",code="200"}`); got != 25 {
		t.Fatalf("route requests %v\n%s", got, text)
	}
	if got := sim.SumMetric(string(text), "chash_route_lookups_total"); got != 25 {
		t.Fatalf("lookups %v", got)
	}
	if got := sim.SumMetric(string(text), "chash_ring_share_ppm"); got < 999000 || got > 1000000 {
		t.Fatalf("shares add up to %v ppm", got)
	}
}

func TestShortRealLoadRunIsCorrect(t *testing.T) {
	res, err := sim.RunHTTP(8, 1000)
	if err != nil {
		t.Fatal(err)
	}
	if err := res.Check(); err != nil {
		t.Fatal(err)
	}
}
