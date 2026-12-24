// Unit tests for token.go: modes and freshness tokens.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"strings"
	"testing"
)

func TestParseMode(t *testing.T) {
	want := map[string]Protection{ModeNone: {}, ModeMarker: {Marker: true}, ModeToken: {Token: true},
		ModeBoth: {Marker: true, Token: true}, ModeMain: {AlwaysMain: true}}
	for _, m := range Modes {
		if p, err := ParseMode(m); err != nil || p != want[m] {
			t.Errorf("%s: %+v %v", m, p, err)
		}
	}
	if _, err := ParseMode("maybe"); err == nil || !strings.Contains(err.Error(), "none marker token both main") {
		t.Errorf("unknown mode: %v", err)
	}
}

func TestParseToken(t *testing.T) {
	for in, want := range map[string]int64{"": 0, "0": 0, "42": 42} {
		if n, err := ParseToken(in); err != nil || n != want {
			t.Errorf("%q: %d %v", in, n, err)
		}
	}
	for _, in := range []string{"-1", "x", "1.5", "99999999999999999999"} {
		if _, err := ParseToken(in); err == nil {
			t.Errorf("%q accepted", in)
		}
	}
}

func TestNextToken(t *testing.T) {
	for _, c := range []struct{ token, seen, mainPos, want int64 }{
		{5, 3, -1, 5},     // a local answer never lowers it
		{5, 8, -1, 8},     // seeing something newer raises it: no going back in time
		{5, 3, 9, 5},      // the main region confirms it
		{999, 3, 9, 9},    // the main region has never committed 999
		{999, 3, -1, 999}, // a region cannot know that
	} {
		if got := NextToken(c.token, c.seen, c.mainPos); got != c.want {
			t.Errorf("NextToken(%d, %d, %d) = %d, want %d", c.token, c.seen, c.mainPos, got, c.want)
		}
	}
}
