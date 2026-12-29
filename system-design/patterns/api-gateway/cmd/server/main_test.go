package main

import (
	"encoding/json"
	"net/http"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/patterns/api-gateway/internal/clitest"
	"tutorials/system-design/patterns/api-gateway/internal/services"
)

// TestServerIssuesTokensAndRoutes is the run-all smoke check: an admin
// token issues a token, which then reads a user; the catalog needs none.
func TestServerIssuesTokensAndRoutes(t *testing.T) {
	addr := clitest.FreeAddr(t)
	base := "http://" + addr
	stop := clitest.Background(t, main, "-addr", addr, "-admin-token", "smoke-admin", "-slow", "orders=1ms", "-fail-every", "users=1000")
	clitest.WaitHTTP(t, base+"/metrics", 20*time.Second)
	req, _ := http.NewRequest(http.MethodPost, base+"/admin/tokens?sub=smoke", nil)
	req.Header.Set("X-Admin-Token", "smoke-admin")
	resp, body := clitest.Do(t, req)
	var tok struct{ Token string }
	if err := json.Unmarshal([]byte(body), &tok); resp.StatusCode != 200 || err != nil || tok.Token == "" {
		t.Fatalf("POST /admin/tokens = %d %q (%v)", resp.StatusCode, body, err)
	}
	user, _ := http.NewRequest(http.MethodGet, base+"/api/v1/users/7", nil)
	user.Header.Set("Authorization", "Bearer "+tok.Token)
	if resp, body := clitest.Do(t, user); resp.StatusCode != 200 || !strings.Contains(body, `"id":"7"`) {
		t.Fatalf("GET /api/v1/users/7 = %d %q", resp.StatusCode, body)
	}
	if code, body := clitest.Get(t, base+"/api/v1/catalog/sku-1"); code != 200 {
		t.Fatalf("GET /api/v1/catalog/sku-1 = %d %q", code, body)
	}
	out := stop()
	if !strings.Contains(out, "API gateway on http://"+addr) || !strings.Contains(out, `"msg"`) {
		t.Errorf("output:\n%s", out)
	}
}

func TestApplyFaults(t *testing.T) {
	svc := services.NewSet()
	if err := applyFaults(svc, "orders=800ms, users=5ms", "users=3"); err != nil {
		t.Fatalf("valid faults: %v", err)
	}
	for _, c := range []struct{ slow, fail string }{
		{"orders=soon", ""},
		{"nobody=1s", ""},
		{"", "users=often"},
		{"", "nobody=2"},
		{"orders", ""}, // no "=": must not start as if nothing was asked for
		{"", "users=3,orders"},
	} {
		if err := applyFaults(svc, c.slow, c.fail); err == nil {
			t.Errorf("applyFaults(%q, %q) accepted bad input", c.slow, c.fail)
		}
	}
}

func TestSplitPairsRefusesEntriesWithoutEquals(t *testing.T) {
	got, err := splitPairs(" a=1 ,, c=2=3,")
	want := [][2]string{{"a", "1"}, {"c", "2=3"}}
	if err != nil || len(got) != len(want) || got[0] != want[0] || got[1] != want[1] {
		t.Errorf("splitPairs = %v, %v, want %v", got, err, want)
	}
	if got, err := splitPairs("a=1,b"); err == nil {
		t.Errorf("splitPairs accepted a part without = and returned %v", got)
	}
	if got, err := splitPairs(""); got != nil || err != nil {
		t.Errorf("splitPairs(\"\") = %v, %v", got, err)
	}
}
