// Tests of the real network: what is sent once must arrive at most once.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// The server breaks every POST in the middle and stays up. Go's client sends
// such a request again by itself, on a reused connection, if a header called
// Idempotency-Key tells it that this does no harm. The calls to the cells
// must not look like that: the request may be the reason for the break.
func TestBrokenRequestIsNotRepeatedBehindOurBack(t *testing.T) {
	var posts atomic.Int64
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodPost {
			posts.Add(1)
			panic(http.ErrAbortHandler)
		}
	}))
	defer srv.Close()
	for header, want := range map[string]int64{"Idempotency-Key": 2, headerClientKey: 1} {
		network := Loopback()
		request := func(method string) error {
			r, err := http.NewRequest(method, srv.URL, strings.NewReader("{}"))
			if err != nil {
				t.Fatal(err)
			}
			r.Header.Set(header, "k")
			_, _, _, err = send(network, r)
			return err
		}
		if err := request(http.MethodGet); err != nil { // opens the connection
			t.Fatal(err)
		}
		posts.Store(0)
		if err := request(http.MethodPost); err == nil || neverSent(err) {
			t.Errorf("%s: %v", header, err)
		}
		// How often the public name is repeated is up to the Go version.
		if n := posts.Load(); n < 1 || n > want {
			t.Errorf("%s: the server saw it %d times, want %d", header, n, want)
		}
	}
}

// Half a request, and a connection on which nothing comes, must not stay for
// ever. Each of them costs a socket and a goroutine. The test shortens the
// limits; that there are some is its first line.
func TestServerClosesSilentConnections(t *testing.T) {
	srv := NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { _, _ = io.Copy(io.Discard, r.Body) }))
	if srv.ReadHeaderTimeout <= 0 || srv.ReadTimeout < 10*time.Second || srv.ReadTimeout > time.Minute || srv.IdleTimeout < time.Minute || srv.IdleTimeout > 5*time.Minute {
		t.Fatalf("%v, %v, %v", srv.ReadHeaderTimeout, srv.ReadTimeout, srv.IdleTimeout)
	}
	srv.ReadTimeout, srv.IdleTimeout = 50*time.Millisecond, 50*time.Millisecond
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer srv.Close()
	go func() { _ = srv.Serve(ln) }()
	for what, text := range map[string]string{"half a body": "POST / HTTP/1.1\r\nHost: x\r\nContent-Length: 100\r\n\r\nx", "nothing more": "GET / HTTP/1.1\r\nHost: x\r\n\r\n"} {
		c, err := net.Dial("tcp", ln.Addr().String())
		if err != nil {
			t.Fatal(err)
		}
		_, _ = io.WriteString(c, text)
		_ = c.SetReadDeadline(time.Now().Add(30 * time.Second))
		if _, err := io.Copy(io.Discard, c); errors.Is(err, os.ErrDeadlineExceeded) {
			t.Errorf("%s: still open after 30 seconds", what)
		}
		c.Close()
	}
}

// The address of a request goes into the log, whoever sends it. So it has a
// limit, and a stranger cannot fill the disk with a few requests.
func TestLongAddressIsNotLogged(t *testing.T) {
	calls := 0
	srv := NewServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) { calls++ }))
	front := httptest.NewUnstartedServer(srv.Handler)
	front.Config = srv
	front.Start()
	defer front.Close()
	for size, want := range map[int]int{1 << 10: 200, 64 << 10: http.StatusRequestHeaderFieldsTooLarge} {
		resp, err := http.Get(front.URL + "/" + strings.Repeat("x", size))
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		if resp.StatusCode != want {
			t.Errorf("%d bytes: %d", size, resp.StatusCode)
		}
	}
	if calls != 1 {
		t.Errorf("%d requests reached the handler", calls)
	}
}

func TestNeverSentMeansNeverSent(t *testing.T) {
	srv := httptest.NewServer(http.NotFoundHandler())
	url := srv.URL
	srv.Close()
	r, _ := http.NewRequest(http.MethodGet, url, nil)
	if _, _, _, err := send(Loopback(), r); !neverSent(err) {
		t.Errorf("%v", err)
	}
}
