// Tests of the real network: what is sent once must arrive at most once.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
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

func TestNeverSentMeansNeverSent(t *testing.T) {
	srv := httptest.NewServer(http.NotFoundHandler())
	url := srv.URL
	srv.Close()
	r, _ := http.NewRequest(http.MethodGet, url, nil)
	if _, _, _, err := send(Loopback(), r); !neverSent(err) {
		t.Errorf("%v", err)
	}
}
