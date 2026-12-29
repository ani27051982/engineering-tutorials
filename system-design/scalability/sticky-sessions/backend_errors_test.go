package sticky

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

// request sends one request to h and returns the recorder.
func request(h http.Handler, method, target, body string, header map[string]string) *httptest.ResponseRecorder {
	req := httptest.NewRequest(method, target, strings.NewReader(body))
	for k, v := range header {
		req.Header.Set(k, v)
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}

func TestBackendRejectsBadRequests(t *testing.T) {
	b := NewBackend(BackendConfig{ID: "b1"})
	defer b.Close()
	h := b.Handler()
	cases := []struct {
		method, target, body string
		header               map[string]string
		code                 int
	}{
		{"POST", "/session/items", "", map[string]string{HeaderSessionID: "s1"}, http.StatusBadRequest},
		{"POST", "/session/items?item=" + strings.Repeat("x", 65), "", map[string]string{HeaderSessionID: "s1"}, http.StatusBadRequest},
		{"GET", "/session", "", nil, http.StatusBadRequest},
		{"GET", "/internal/sessions/missing", "", nil, http.StatusNotFound},
		{"PUT", "/internal/sessions/s1", "not json", nil, http.StatusBadRequest},
		{"PUT", "/internal/sessions/s1", `{"id":"other"}`, nil, http.StatusBadRequest},
		{"POST", "/internal/op", "{}", nil, http.StatusBadRequest},
		{"GET", "/stream", "", nil, http.StatusUpgradeRequired},
		{"GET", "/stream", "", map[string]string{"Connection": "Upgrade", "Upgrade": UpgradeProtocol}, http.StatusBadRequest},
		{"POST", "/push/nobody", "hi", nil, http.StatusNotFound},
		{"GET", "/health", "", nil, http.StatusOK},
	}
	for _, c := range cases {
		if rec := request(h, c.method, c.target, c.body, c.header); rec.Code != c.code {
			t.Errorf("%s %s = %d %q, want %d", c.method, c.target, rec.Code, rec.Body.String(), c.code)
		}
	}
	// The session id may also come from the sid cookie.
	if rec := request(h, "GET", "/session", "", map[string]string{"Cookie": "sid=from-cookie"}); rec.Code != 200 {
		t.Errorf("GET /session with a sid cookie = %d", rec.Code)
	}
	// /stream needs a hijackable connection; a recorder is not one.
	rec := request(h, "GET", "/stream?user=u1", "", map[string]string{"Connection": "keep-alive, Upgrade", "Upgrade": UpgradeProtocol})
	if rec.Code != http.StatusInternalServerError {
		t.Errorf("GET /stream on a recorder = %d, want 500", rec.Code)
	}
}

func TestBackendReportsAnUnreachableOwner(t *testing.T) {
	failing := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "boom", http.StatusInternalServerError)
	}))
	defer failing.Close()
	garbage := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Write([]byte("not json"))
	}))
	defer garbage.Close()
	peers := map[string]string{"failing": failing.URL, "garbage": garbage.URL, "down": "http://127.0.0.1:1"}

	noDirectory := NewBackend(BackendConfig{ID: "b1"})
	defer noDirectory.Close()
	rec := request(noDirectory.Handler(), "GET", "/session", "", map[string]string{HeaderSessionID: "s1", HeaderOwner: "b2"})
	if rec.Code != http.StatusBadGateway || !strings.Contains(rec.Body.String(), "no peer directory") {
		t.Errorf("owner without a peer directory = %d %q", rec.Code, rec.Body.String())
	}

	b := NewBackend(BackendConfig{ID: "b1", Peers: func(id string) string { return peers[id] },
		Client: &http.Client{Timeout: time.Second}})
	defer b.Close()
	for owner, want := range map[string]string{"ghost": "unknown peer", "failing": "500", "garbage": "invalid", "down": "unreachable"} {
		rec := request(b.Handler(), "GET", "/session", "", map[string]string{HeaderSessionID: "s1", HeaderOwner: owner})
		if rec.Code != http.StatusBadGateway || !strings.Contains(rec.Body.String(), want) {
			t.Errorf("owner %s = %d %q, want 502 mentioning %q", owner, rec.Code, rec.Body.String(), want)
		}
	}
}

func TestBackendPullAndReplicationFailures(t *testing.T) {
	failing := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		http.Error(w, "boom", http.StatusInternalServerError)
	}))
	defer failing.Close()
	garbage := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Write([]byte("not json"))
	}))
	defer garbage.Close()
	peers := map[string]string{"failing": failing.URL, "garbage": garbage.URL, "down": "http://127.0.0.1:1"}
	b := NewBackend(BackendConfig{ID: "b1", Peers: func(id string) string { return peers[id] },
		Client: &http.Client{Timeout: time.Second}})
	defer b.Close()

	for _, from := range []string{"ghost", "failing", "garbage", "down"} {
		if _, ok, err := b.pull(from, "s1", 0); err == nil || ok {
			t.Errorf("pull from %s = ok %v, err %v; want an error", from, ok, err)
		}
	}
	// A write whose secondary cannot take the copy is still answered, and
	// the failed copy is counted.
	for i, to := range []string{"ghost", "failing"} {
		rec := request(b.Handler(), "POST", "/session/items?item=pen", "", map[string]string{
			HeaderSessionID: "s" + string(rune('a'+i)), HeaderSecondary: to})
		if rec.Code != 200 {
			t.Fatalf("write with secondary %s = %d %q", to, rec.Code, rec.Body.String())
		}
	}
	if got := b.Metrics().Replication.Value("sync", "failed"); got != 2 {
		t.Errorf("failed sync copies = %v, want 2", got)
	}
}

func TestAsyncReplicationFailsAndIsDroppedOnClose(t *testing.T) {
	b := NewBackend(BackendConfig{ID: "b1", Replication: ReplicateAsync, AsyncDelay: time.Millisecond,
		Peers: func(string) string { return "" }})
	request(b.Handler(), "POST", "/session/items?item=pen", "", map[string]string{HeaderSessionID: "s1", HeaderSecondary: "ghost"})
	deadline := time.Now().Add(5 * time.Second)
	for b.Metrics().Replication.Value("async", "failed") != 1 {
		if time.Now().After(deadline) {
			t.Fatal("the async copy to an unknown peer was not counted as failed")
		}
		time.Sleep(time.Millisecond)
	}
	b.Close()

	slow := NewBackend(BackendConfig{ID: "b1", Replication: ReplicateAsync, AsyncDelay: time.Hour,
		Peers: func(string) string { return "" }})
	request(slow.Handler(), "POST", "/session/items?item=pen", "", map[string]string{HeaderSessionID: "s1", HeaderSecondary: "b2"})
	slow.Close()
	if got := slow.Metrics().Replication.Value("async", "dropped"); got != 1 {
		t.Errorf("async copies dropped on close = %v, want 1", got)
	}
}

func TestHistogramQuantile(t *testing.T) {
	h := NewHistogram("x_seconds", "Test.", []float64{1, 2, 4})
	if h.Quantile(0.5) != 0 {
		t.Error("an empty histogram has a non-zero quantile")
	}
	for _, v := range []float64{0.5, 1.5, 1.5, 3} {
		h.Observe(v)
	}
	if h.Count() != 4 {
		t.Fatalf("Count = %d", h.Count())
	}
	if q := h.Quantile(0.25); q <= 0 || q > 1 {
		t.Errorf("p25 = %v, want in (0, 1]", q)
	}
	if q := h.Quantile(0.5); q <= 1 || q > 2 {
		t.Errorf("p50 = %v, want in (1, 2]", q)
	}
	h.Observe(100) // the +Inf bucket
	if q := h.Quantile(0.99); q != 4 {
		t.Errorf("p99 in the +Inf bucket = %v, want the largest bound 4", q)
	}
}

func TestPercentileEdges(t *testing.T) {
	if Percentile(nil, 50) != 0 {
		t.Error("Percentile of nothing is not 0")
	}
	s := []float64{3, 1, 2}
	if p := Percentile(s, 0); p != 1 {
		t.Errorf("p0 = %v, want the smallest", p)
	}
	if p := Percentile(s, 150); p != 3 {
		t.Errorf("p150 = %v, want the largest", p)
	}
}

func TestCounterVecRejectsMisuse(t *testing.T) {
	c := NewRegistry().NewCounterVec("x_total", "Test.", "a")
	for name, f := range map[string]func(){
		"negative":     func() { c.Add(-1, "v") },
		"wrong labels": func() { c.Inc("v", "w") },
	} {
		func() {
			defer func() {
				if recover() == nil {
					t.Errorf("%s did not panic", name)
				}
			}()
			f()
		}()
	}
	if got := labelString([]string{"a", "b"}, []string{"x\"y\\z\n"}); got != `{a="x\"y\\z\n",b=""}` {
		t.Errorf("labelString = %s", got)
	}
}
