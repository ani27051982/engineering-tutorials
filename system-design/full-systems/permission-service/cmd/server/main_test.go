// Tests for the server from start to Ctrl-C.
//
// Author: Animesh Kumar Dubey

package main

import (
	"encoding/json"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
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

// login starts a server and returns the docs app's login token.
func login(t *testing.T, addr string, args ...string) (token string, stop func() string) {
	t.Helper()
	path := filepath.Join(t.TempDir(), "logins.env")
	// Somebody may have made the file before, readable by all.
	if err := os.WriteFile(path, nil, 0o644); err != nil {
		t.Fatal(err)
	}
	stop = clitest.Background(t, main, append([]string{"-addr", addr, "-logins", path, "-quiet"}, args...)...)
	waitFor(t, "http://"+addr+"/health")
	text, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if info, _ := os.Stat(path); info.Mode().Perm() != 0o600 {
		t.Errorf("the logins have mode %v", info.Mode())
	}
	return strings.TrimPrefix(strings.Split(string(text), "\n")[0], "DOCS="), stop
}

// Bug: with fixed token keys, a token from before a restart was accepted by
// the new, empty store, whose versions begin at 1 again.
func TestTokensOfTheOldStoreAreRefusedAfterARestart(t *testing.T) {
	t.Setenv("PERMISSION_TOKEN_KEYS", "k1:"+strings.Repeat("cd", 16))
	addr := freeAddr(t)
	docs, stop := login(t, addr)
	var content struct{ Token string }
	body := post(t, "http://"+addr+"/v1/content-check", docs, `{"object":"doc:roadmap","relation":"editor","user":"user:alice"}`)
	if err := json.Unmarshal([]byte(body), &content); err != nil || content.Token == "" {
		t.Fatalf("%v %s", err, body)
	}
	stop()
	http.DefaultClient.CloseIdleConnections()
	addr = freeAddr(t)
	docs, stop = login(t, addr)
	defer stop()
	got := post(t, "http://"+addr+"/v1/check", docs, `{"object":"doc:roadmap","relation":"viewer","user":"user:bob","token":"`+content.Token+`"}`)
	if !strings.Contains(got, `"allowed":false,"reason":"bad_token"`) {
		t.Errorf("%s", got)
	}
}

// Bug: Ctrl-C waited five seconds for a watch that may take ten, then cut it
// off and ended with an error.
func TestCtrlCEndsWaitingWatches(t *testing.T) {
	addr := freeAddr(t)
	docs, stop := login(t, addr)
	answer := make(chan string, 1)
	go func() { answer <- post(t, "http://"+addr+"/v1/watch", docs, `{"wait_ms":10000}`) }()
	for end := time.Now().Add(20 * time.Second); ; time.Sleep(time.Millisecond) {
		stacks := make([]byte, 1<<20)
		if strings.Contains(string(stacks[:runtime.Stack(stacks, true)]), "(*WriteServer).Watch(") {
			break
		}
		if time.Now().After(end) {
			t.Fatal("the watch has not begun")
		}
	}
	if out := stop(); !strings.Contains(out, "stopped") {
		t.Errorf("%s", out)
	}
	if got := <-answer; !strings.HasPrefix(got, `{"events":[],"token":"`) {
		t.Errorf("%s", got)
	}
}

// Bug: a connection on which nothing was sent yet, as browsers and connection
// pools open them ahead of time, made the stop end after five seconds with an
// error: Shutdown itself waits a little longer than that for a first request.
func TestCtrlCWithAConnectionThatHasNotSpoken(t *testing.T) {
	addr := freeAddr(t)
	_, stop := login(t, addr)
	conn, err := net.Dial("tcp", addr)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	if out := stop(); !strings.Contains(out, "stopped") {
		t.Errorf("%s", out)
	}
}
