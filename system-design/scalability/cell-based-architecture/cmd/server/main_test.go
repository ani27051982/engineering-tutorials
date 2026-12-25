// Tests of the server from start to Ctrl-C.
//
// Author: Animesh Kumar Dubey

package main

import (
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/scalability/cell-based-architecture/internal/clitest"
)

func freeAddr(t *testing.T) string {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	return ln.Addr().String()
}

func post(t *testing.T, url, login, body string) string {
	t.Helper()
	req, _ := http.NewRequest("POST", url, strings.NewReader(body))
	req.Header.Set("Authorization", "Bearer "+login)
	req.Header.Set("Idempotency-Key", "k")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return string(b)
}

func waitFor(t *testing.T, url string) {
	t.Helper()
	for end := time.Now().Add(20 * time.Second); ; time.Sleep(10 * time.Millisecond) {
		if resp, err := http.Get(url); err == nil {
			resp.Body.Close()
			return
		}
		if time.Now().After(end) {
			t.Fatalf("%s does not answer", url)
		}
	}
}

func TestServer(t *testing.T) {
	t.Setenv("CELLS_LOGIN_KEYS", "k7:"+strings.Repeat("ab", 16))
	addr, dir := freeAddr(t), t.TempDir()
	logins := filepath.Join(dir, "logins.env")
	stop := clitest.Background(t, main, "-addr", addr, "-logins", logins, "-lab", "-dir", dir)
	waitFor(t, "http://"+addr+"/health")
	text, err := os.ReadFile(logins)
	if err != nil {
		t.Fatal(err)
	}
	login := map[string]string{}
	for _, line := range strings.Fields(string(text)) {
		name, token, _ := strings.Cut(line, "=")
		login[name] = token
	}
	info, _ := os.Stat(logins)
	if len(login) != 6 || !strings.HasPrefix(login["ACME"], "k7.") || info.Mode().Perm() != 0o600 {
		t.Fatalf("%q with mode %v", text, info.Mode())
	}
	if got := post(t, "http://"+addr+"/v1/orders", login["ACME"], `{"item":"paper","cents":1200}`); !strings.Contains(got, `"id":"acme-1"`) {
		t.Errorf("%s", got)
	}
	if got := post(t, "http://"+addr+"/ops/move", login["OPERATOR"], `{"customer":"acme","cell":"cell-4"}`); !strings.Contains(got, `"cleaning"`) {
		t.Errorf("%s", got)
	}
	out := stop()
	for _, want := range []string{"cell router on http://" + addr + ": 4 cells, 5 customers", `"msg":"request"`, `"msg":"move"`, "stopped"} {
		if !strings.Contains(out, want) {
			t.Errorf("no %q in\n%s", want, out)
		}
	}
	for name, token := range login {
		if strings.Contains(out, token) || strings.Contains(out, "abab") {
			t.Errorf("a secret of %s was printed", name)
		}
	}
	if _, err := os.Stat(filepath.Join(dir, "router-1.map")); err != nil {
		t.Errorf("no copy of the map: %v", err)
	}
}

func TestQuietServer(t *testing.T) {
	addr := freeAddr(t)
	stop := clitest.Background(t, main, "-addr", addr, "-quiet", "-cells", "2")
	waitFor(t, "http://"+addr+"/health")
	if out := stop(); strings.Contains(out, `"msg"`) || !strings.Contains(out, "2 cells") || !strings.Contains(out, "stopped") {
		t.Errorf("%s", out)
	}
}

func TestStartErrors(t *testing.T) {
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	for name, o := range map[string]options{"busy address": {addr: busy.Addr().String()},
		"no place for logins": {addr: "127.0.0.1:0", logins: "/nowhere/logins"}, "no place for the map": {addr: "127.0.0.1:0", dir: "/nowhere"}} {
		o.quiet = true
		if run(o) == nil {
			t.Errorf("%s: no error", name)
		}
	}
	t.Setenv("CELLS_HOP_KEYS", "short:ab")
	if err := run(options{quiet: true}); err == nil || strings.Contains(err.Error(), ":ab") {
		t.Errorf("bad keys: %v", err)
	}
}
