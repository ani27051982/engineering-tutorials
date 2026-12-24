// Tests for the server from start to Ctrl-C.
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

	"tutorials/system-design/full-systems/permission-service/internal/clitest"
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

// The smoke check of make run-all: a login from the file works, bob may see
// the example document, and nothing secret is printed.
func TestServer(t *testing.T) {
	t.Setenv("PERMISSION_LOGIN_KEYS", "k7:"+strings.Repeat("ab", 16))
	addr, logins := freeAddr(t), filepath.Join(t.TempDir(), "logins.env")
	stop := clitest.Background(t, main, "-addr", addr, "-logins", logins, "-lab")
	waitFor(t, "http://"+addr+"/health")
	text, err := os.ReadFile(logins)
	if err != nil {
		t.Fatal(err)
	}
	info, _ := os.Stat(logins)
	docs, ok := strings.CutPrefix(strings.Split(string(text), "\n")[0], "DOCS=")
	if !ok || !strings.HasPrefix(docs, "k7.") || info.Mode().Perm() != 0o600 {
		t.Fatalf("%q with mode %v", text, info.Mode())
	}
	if got := post(t, "http://"+addr+"/v1/check", docs, `{"object":"doc:roadmap","relation":"viewer","user":"user:bob"}`); got != "{\"allowed\":true}\n" {
		t.Errorf("%s", got)
	}
	out := stop()
	for _, want := range []string{"permission service on http://" + addr, `"kind":"check"`, `"msg":"request"`, "stopped"} {
		if !strings.Contains(out, want) {
			t.Errorf("no %q in\n%s", want, out)
		}
	}
	if strings.Contains(out, docs) || strings.Contains(out, "abab") {
		t.Error("a secret was printed")
	}
}

func TestQuietServerWithAnotherSchema(t *testing.T) {
	addr, schema := freeAddr(t), filepath.Join(t.TempDir(), "schema")
	if err := os.WriteFile(schema, []byte("type user type group { member: user } type folder type doc { viewer: user }"), 0o600); err != nil {
		t.Fatal(err)
	}
	stop := clitest.Background(t, main, "-addr", addr, "-quiet", "-empty", "-schema", schema)
	waitFor(t, "http://"+addr+"/health")
	if out := stop(); strings.Contains(out, `"msg"`) || !strings.Contains(out, "stopped") {
		t.Errorf("%s", out)
	}
}

func TestStartErrors(t *testing.T) {
	busy, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	bad := filepath.Join(t.TempDir(), "bad")
	if err := os.WriteFile(bad, []byte("nonsense"), 0o600); err != nil {
		t.Fatal(err)
	}
	few := filepath.Join(t.TempDir(), "few")
	if err := os.WriteFile(few, []byte("type user"), 0o600); err != nil {
		t.Fatal(err)
	}
	half := filepath.Join(t.TempDir(), "half")
	if err := os.WriteFile(half, []byte("type user type group type folder type doc"), 0o600); err != nil {
		t.Fatal(err)
	}
	for name, o := range map[string]options{
		"busy address": {addr: busy.Addr().String()}, "no such schema": {schema: "/nowhere/schema"}, "bad schema": {schema: bad},
		"apps without their types": {schema: few}, "example does not fit": {addr: "127.0.0.1:0", schema: half},
		"no place for logins": {addr: "127.0.0.1:0", logins: "/nowhere/logins"},
	} {
		o.quiet = true
		if run(o) == nil {
			t.Errorf("%s: no error", name)
		}
	}
	t.Setenv("PERMISSION_HOP_KEYS", "short:ab")
	if err := run(options{quiet: true}); err == nil || strings.Contains(err.Error(), ":ab") {
		t.Errorf("bad keys: %v", err)
	}
}
