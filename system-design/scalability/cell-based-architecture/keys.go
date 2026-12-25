// Signed strings: the login of a customer, the calls between servers and the
// map of the cells are signed with HMAC-SHA256. Each purpose has a key ring
// of its own, and the purpose is part of what is signed, so a string made
// for one can never be used for another.
//
//	key id . payload . signature       (payload and signature in base64url)
//
// The payload can be read by anybody. Do not put secrets into it.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"fmt"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

const minSecret = 16 // bytes

// KeyRing holds the secrets of one purpose. One key signs, all of them
// verify. To rotate: Add the new key everywhere, Use it, and Remove the old
// one when nothing signed with it is valid any more.
type KeyRing struct {
	purpose string
	mu      sync.RWMutex
	keys    map[string][]byte
	active  string
}

// ParseKeys builds a ring from "id:hex,id:hex"; the first key signs. An
// empty text gives one random key that ends with the process.
func ParseKeys(purpose, text string) (*KeyRing, error) {
	r := &KeyRing{purpose: purpose, keys: map[string][]byte{}}
	if text == "" {
		text = "dev:" + hex.EncodeToString(randomBytes(32))
	}
	for i, part := range strings.Split(text, ",") {
		id, value, _ := strings.Cut(part, ":")
		secret, err := hex.DecodeString(value)
		if err == nil {
			err = r.Add(id, secret)
		}
		if err != nil {
			// The text holds secrets, so the message must not repeat it.
			return nil, fmt.Errorf("%s keys: want id:hex,id:hex with at least %d bytes each", purpose, minSecret)
		}
		if i == 0 {
			r.active = id
		}
	}
	return r, nil
}

// randomKeys is a ring with one random key.
func randomKeys(purpose string) *KeyRing {
	r, _ := ParseKeys(purpose, "") // an empty text cannot be wrong
	return r
}

func randomBytes(n int) []byte {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		panic(err) // without randomness nothing this process signs could be trusted
	}
	return b
}

var name = regexp.MustCompile(`^[a-z0-9][a-z0-9_-]{0,39}$`)

// Add adds a key that verifies but does not sign yet.
func (r *KeyRing) Add(id string, secret []byte) error {
	if !name.MatchString(id) || len(secret) < minSecret {
		return fmt.Errorf("%s key: the id must be a simple name and the secret at least %d bytes", r.purpose, minSecret)
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	r.keys[id] = append([]byte(nil), secret...)
	return nil
}

// Use makes a known key the signing key.
func (r *KeyRing) Use(id string) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.keys[id] == nil {
		return fmt.Errorf("%s key %q is unknown", r.purpose, id)
	}
	r.active = id
	return nil
}

// Remove forgets a key. Everything signed with it is invalid at once.
func (r *KeyRing) Remove(id string) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	if id == r.active {
		return fmt.Errorf("%s key %q still signs", r.purpose, id)
	}
	delete(r.keys, id)
	return nil
}

func (r *KeyRing) mac(secret []byte, signed string) []byte {
	m := hmac.New(sha256.New, secret)
	m.Write([]byte(r.purpose + "\n" + signed))
	return m.Sum(nil)
}

var b64 = base64.RawURLEncoding.Strict()

// Sign returns the signed form of payload.
func (r *KeyRing) Sign(payload string) string {
	r.mu.RLock()
	defer r.mu.RUnlock()
	signed := r.active + "." + b64.EncodeToString([]byte(payload))
	return signed + "." + b64.EncodeToString(r.mac(r.keys[r.active], signed))
}

// Open returns the payload of a string made by Sign.
func (r *KeyRing) Open(s string) (string, error) {
	cut := strings.LastIndexByte(s, '.')
	id, body, _ := strings.Cut(s[:max(cut, 0)], ".")
	sum, err := b64.DecodeString(s[cut+1:])
	r.mu.RLock()
	secret := r.keys[id]
	r.mu.RUnlock()
	if err != nil || secret == nil || !hmac.Equal(sum, r.mac(secret, s[:cut])) {
		return "", fmt.Errorf("not signed by a known %s key", r.purpose)
	}
	payload, err := b64.DecodeString(body)
	return string(payload), err
}

// Logins issues and checks the bearer tokens of customers.
type Logins struct {
	ring  *KeyRing
	clock Clock
}

// NewLogins creates login tokens signed by ring.
func NewLogins(ring *KeyRing, clock Clock) *Logins { return &Logins{ring, clock} }

// Issue returns a token for customer that is valid for ttl.
func (l *Logins) Issue(customer string, ttl time.Duration) string {
	return l.ring.Sign(customer + " " + strconv.FormatInt(l.clock.Now().Add(ttl).Unix(), 10))
}

// Open returns the customer of a valid token. Why a token is refused goes to
// the log and not to the caller.
func (l *Logins) Open(token string) (string, error) {
	payload, err := l.ring.Open(token)
	if err != nil {
		return "", fmt.Errorf("%w: %v", ErrLogin, err)
	}
	customer, end, _ := strings.Cut(payload, " ")
	at, err := strconv.ParseInt(end, 10, 64)
	if err != nil || !name.MatchString(customer) {
		return "", fmt.Errorf("%w: malformed", ErrLogin)
	}
	if l.clock.Now().Unix() >= at {
		return "", fmt.Errorf("%w: expired", ErrLogin)
	}
	return customer, nil
}
