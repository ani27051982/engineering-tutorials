// Authentication at the edge: HMAC-SHA256 signed tokens checked locally,
// with a key ring that supports rotation.
//
// A token is three base64url parts joined by dots:
//
//	kid . payload . signature      signature = HMAC-SHA256(key[kid], "kid.payload")
//
// and the payload is JSON {"sub": client id, "exp": unix seconds, "tier": ...}.
// The gateway needs no network call to check one: it looks the key up by
// kid, recomputes the MAC and compares in constant time. That is why every
// gateway instance can authenticate at line rate, and also why revocation is
// not instant (a stolen token works until it expires; keep expiry short).
//
// Rotation is three steps, in this order, because every gateway instance
// must know a key before anyone signs with it:
//
//  1. AddKey(new) on every instance (verify only);
//  2. Activate(new) on the issuer (new tokens use it, old ones still verify);
//  3. Retire(old) once the longest-lived old token has expired.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"sort"
	"strings"
	"sync"
	"time"
)

// Claims are what a token says about its holder.
type Claims struct {
	Subject string `json:"sub"`
	Expiry  int64  `json:"exp"`
	Tier    string `json:"tier,omitempty"`
}

// Token errors. Each maps to 401 with a reason in the
// gateway_rejections_total metric.
var (
	ErrNoToken      = errors.New("missing bearer token")
	ErrMalformed    = errors.New("malformed token")
	ErrUnknownKey   = errors.New("unknown signing key")
	ErrRetiredKey   = errors.New("signing key retired")
	ErrBadSignature = errors.New("bad signature")
	ErrExpired      = errors.New("token expired")
)

// KeyState is where a key is in its life.
type KeyState string

// Key states.
const (
	KeyVerifyOnly KeyState = "verify-only"
	KeyActive     KeyState = "active"
	KeyRetired    KeyState = "retired"
)

type key struct {
	secret   []byte
	state    KeyState
	retireAt time.Time // zero: not scheduled
}

// KeyRing holds the HMAC keys one gateway instance (or the issuer) knows.
type KeyRing struct {
	mu     sync.RWMutex
	keys   map[string]*key
	active string
	clock  Clock
	// Skew tolerates clocks that disagree a little between issuer and gateway.
	Skew time.Duration
}

// NewKeyRing creates an empty ring; nil clock means time.Now.
func NewKeyRing(clock Clock) *KeyRing {
	return &KeyRing{keys: map[string]*key{}, clock: clock.orNow(), Skew: 30 * time.Second}
}

// AddKey adds a key that verifies but does not sign (rotation step 1).
func (k *KeyRing) AddKey(kid string, secret []byte) error {
	if kid == "" || strings.Contains(kid, ".") || len(secret) < 16 {
		return fmt.Errorf("key %q: kid must be non-empty without dots, secret at least 16 bytes", kid)
	}
	k.mu.Lock()
	defer k.mu.Unlock()
	if _, ok := k.keys[kid]; ok {
		return fmt.Errorf("key %q already exists", kid)
	}
	k.keys[kid] = &key{secret: append([]byte(nil), secret...), state: KeyVerifyOnly}
	return nil
}

// Activate makes kid the signing key (rotation step 2). The previous
// active key stays valid for verification. It is also the way back: the old
// key can be made active again until its grace period ends.
func (k *KeyRing) Activate(kid string) error {
	k.mu.Lock()
	defer k.mu.Unlock()
	nk, ok := k.keys[kid]
	if !ok || k.stateAt(nk, k.clock()) == KeyRetired {
		return fmt.Errorf("key %q unknown or retired", kid)
	}
	if old, ok := k.keys[k.active]; ok && k.active != kid {
		old.state = KeyVerifyOnly
	}
	nk.state = KeyActive
	// Going back to the previous key during its grace period: the date it
	// was going to retire on no longer holds.
	nk.retireAt = time.Time{}
	k.active = kid
	return nil
}

// Retire stops kid verifying after grace (rotation step 3). grace 0 retires
// it now. The active key cannot be retired.
func (k *KeyRing) Retire(kid string, grace time.Duration) error {
	k.mu.Lock()
	defer k.mu.Unlock()
	old, ok := k.keys[kid]
	if !ok {
		return fmt.Errorf("key %q unknown", kid)
	}
	if kid == k.active {
		return fmt.Errorf("key %q is active; activate another key first", kid)
	}
	old.retireAt = k.clock().Add(grace)
	if grace <= 0 {
		old.state = KeyRetired
	}
	return nil
}

// Rotate runs all three steps on one ring: add and activate newKid, and
// retire the old active key after grace.
func (k *KeyRing) Rotate(newKid string, secret []byte, grace time.Duration) error {
	k.mu.RLock()
	old := k.active
	k.mu.RUnlock()
	if err := k.AddKey(newKid, secret); err != nil {
		return err
	}
	if err := k.Activate(newKid); err != nil {
		return err
	}
	if old != "" {
		return k.Retire(old, grace)
	}
	return nil
}

// Active returns the signing key id ("" when none).
func (k *KeyRing) Active() string {
	k.mu.RLock()
	defer k.mu.RUnlock()
	return k.active
}

// States returns every key's state at the current time, sorted by kid.
func (k *KeyRing) States() []string {
	k.mu.RLock()
	defer k.mu.RUnlock()
	now := k.clock()
	out := make([]string, 0, len(k.keys))
	for _, kid := range sortedKeys(k.keys) {
		out = append(out, kid+"="+string(k.stateAt(k.keys[kid], now)))
	}
	sort.Strings(out)
	return out
}

func (k *KeyRing) stateAt(ky *key, now time.Time) KeyState {
	if ky.state != KeyRetired && !ky.retireAt.IsZero() && !now.Before(ky.retireAt) {
		return KeyRetired
	}
	return ky.state
}

var b64 = base64.RawURLEncoding

// Sign issues a token for claims with the active key.
func (k *KeyRing) Sign(c Claims) (string, error) {
	k.mu.RLock()
	kid := k.active
	ky := k.keys[kid]
	k.mu.RUnlock()
	if ky == nil {
		return "", errors.New("no active key")
	}
	payload, err := json.Marshal(c)
	if err != nil {
		return "", err
	}
	signed := kid + "." + b64.EncodeToString(payload)
	return signed + "." + b64.EncodeToString(mac(ky.secret, signed)), nil
}

func mac(secret []byte, msg string) []byte {
	m := hmac.New(sha256.New, secret)
	m.Write([]byte(msg))
	return m.Sum(nil)
}

// Verify checks a token and returns its claims. Only the cheap checks
// (format, key lookup) happen before the MAC; the payload is parsed only
// after the signature is proven, so a forged payload is never even decoded.
func (k *KeyRing) Verify(token string) (Claims, error) {
	var c Claims
	parts := strings.Split(token, ".")
	if len(parts) != 3 || parts[0] == "" || parts[1] == "" || parts[2] == "" {
		return c, ErrMalformed
	}
	now := k.clock()
	k.mu.RLock()
	ky := k.keys[parts[0]]
	var secret []byte
	var state KeyState
	if ky != nil { // read both under the lock: a rotation may be changing the key
		secret, state = ky.secret, k.stateAt(ky, now)
	}
	k.mu.RUnlock()
	if ky == nil {
		return c, ErrUnknownKey
	}
	if state == KeyRetired {
		return c, ErrRetiredKey
	}
	sig, err := b64.DecodeString(parts[2])
	if err != nil {
		return c, ErrMalformed
	}
	if !hmac.Equal(sig, mac(secret, parts[0]+"."+parts[1])) {
		return c, ErrBadSignature
	}
	payload, err := b64.DecodeString(parts[1])
	if err != nil || json.Unmarshal(payload, &c) != nil || c.Subject == "" {
		return Claims{}, ErrMalformed
	}
	if now.After(time.Unix(c.Expiry, 0).Add(k.Skew)) {
		return Claims{}, ErrExpired
	}
	return c, nil
}

// authReason is the metric label for a verification error.
func authReason(err error) string {
	switch {
	case errors.Is(err, ErrNoToken):
		return "no_token"
	case errors.Is(err, ErrExpired):
		return "expired"
	case errors.Is(err, ErrBadSignature):
		return "bad_signature"
	case errors.Is(err, ErrUnknownKey):
		return "unknown_key"
	case errors.Is(err, ErrRetiredKey):
		return "retired_key"
	default:
		return "malformed"
	}
}
