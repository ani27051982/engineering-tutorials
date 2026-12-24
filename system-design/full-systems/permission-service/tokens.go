// The two tokens of the API: the login token that says which app is calling,
// and the freshness token that says how new the permissions must be.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"fmt"
	"time"
)

// FreshnessTokens turns snapshots into opaque strings and back. An app
// stores the string with a piece of content and sends it with every check
// for that content. It cannot make one up: a version it invented could be
// one at which the removed user still had access.
type FreshnessTokens struct {
	ring  *KeyRing
	store string // names the store, so a token from another one is refused
}

// NewFreshnessTokens creates tokens for the store with the given name.
func NewFreshnessTokens(ring *KeyRing, store string) *FreshnessTokens {
	return &FreshnessTokens{ring, store}
}

// Issue returns the token of a snapshot.
func (f *FreshnessTokens) Issue(s Snapshot) string {
	return f.ring.Sign(fmt.Sprintf("%s %d %d", f.store, s.Version, s.AsOf.UnixMilli()))
}

// Open returns the snapshot of a token. No token at all is the zero
// snapshot: any version will do.
func (f *FreshnessTokens) Open(token string) (Snapshot, error) {
	if token == "" {
		return Snapshot{}, nil
	}
	payload, err := f.ring.Open(token)
	if err != nil {
		return Snapshot{}, ErrBadToken
	}
	var store string
	var v Version
	var ms int64
	if n, _ := fmt.Sscanf(payload, "%s %d %d", &store, &v, &ms); n != 3 || store != f.store {
		return Snapshot{}, fmt.Errorf("%w: it belongs to another store", ErrBadToken)
	}
	return Snapshot{v, time.UnixMilli(ms)}, nil
}

// Logins issues and checks the bearer tokens of apps.
type Logins struct {
	ring  *KeyRing
	clock Clock
}

// NewLogins creates login tokens signed by ring.
func NewLogins(ring *KeyRing, clock Clock) *Logins { return &Logins{ring, clock} }

// Issue returns a token for app that is valid for ttl.
func (l *Logins) Issue(app string, ttl time.Duration) string {
	return l.ring.Sign(fmt.Sprintf("%s %d", app, l.clock.Now().Add(ttl).Unix()))
}

// Open returns the app of a valid token. Why a token is refused goes to the
// log, not to the caller.
func (l *Logins) Open(token string) (string, error) {
	payload, err := l.ring.Open(token)
	if err != nil {
		return "", fmt.Errorf("%w: %v", ErrLogin, err)
	}
	var app string
	var end int64
	if n, _ := fmt.Sscanf(payload, "%s %d", &app, &end); n != 2 {
		return "", fmt.Errorf("%w: malformed", ErrLogin)
	}
	if l.clock.Now().Unix() >= end {
		return "", fmt.Errorf("%w: expired", ErrLogin)
	}
	return app, nil
}
