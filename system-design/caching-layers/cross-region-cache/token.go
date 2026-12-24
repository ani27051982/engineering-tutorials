// The protection modes and the freshness token. The token is the log
// position of the newest thing its user has written or seen; the user
// carries it from request to request (here in the X-Freshness-Token
// header), so it works in whichever region the next request lands.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"fmt"
	"strconv"
)

// The protection modes a request can ask for.
const (
	ModeNone   = "none"   // delete the local cache entry after a write, nothing else
	ModeMarker = "marker" // plus remote markers
	ModeToken  = "token"  // plus the user's freshness token
	ModeBoth   = "both"   // markers and tokens
	ModeMain   = "main"   // no caching question at all: read the main region every time
)

// Modes lists the modes in the order the tables print them.
var Modes = []string{ModeNone, ModeMarker, ModeToken, ModeBoth, ModeMain}

// Protection is what a mode switches on.
type Protection struct {
	Marker     bool
	Token      bool
	AlwaysMain bool
}

// ParseMode turns a mode name into a Protection.
func ParseMode(mode string) (Protection, error) {
	switch mode {
	case ModeNone:
		return Protection{}, nil
	case ModeMarker:
		return Protection{Marker: true}, nil
	case ModeToken:
		return Protection{Token: true}, nil
	case ModeBoth:
		return Protection{Marker: true, Token: true}, nil
	case ModeMain:
		return Protection{AlwaysMain: true}, nil
	}
	return Protection{}, fmt.Errorf("mode must be one of %v", Modes)
}

// ParseToken reads a freshness token. An empty string is a user who has
// written and seen nothing yet.
func ParseToken(s string) (int64, error) {
	if s == "" {
		return 0, nil
	}
	n, err := strconv.ParseInt(s, 10, 64)
	if err != nil || n < 0 {
		return 0, fmt.Errorf("bad freshness token %q", s)
	}
	return n, nil
}

// NextToken returns the token a user carries after seeing row version seen.
// It never goes down on a local answer. Only the main region can say that a
// token is impossible (newer than its last commit, for example after a
// failover lost writes, or because a client made it up); mainPos is then
// the main region's position, and -1 for every local answer.
func NextToken(token, seen, mainPos int64) int64 {
	if mainPos >= 0 {
		token = min(token, mainPos)
	}
	return max(token, seen)
}
