// Signed strings. Login tokens, freshness tokens and the calls between
// servers are all signed with HMAC-SHA256, each with a key ring of its own,
// so that one kind can never be passed off as another.
//
//	key id . payload . signature       (payload and signature in base64url)
//
// The payload is signed, not encrypted: do not put secrets into it.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"strings"
	"sync"
)

// minSecret is the shortest secret accepted, in bytes.
const minSecret = 16

// ErrSignature is returned for anything that no key of the ring has signed.
var ErrSignature = errors.New("not signed by a known key")

// KeyRing holds the secrets for one purpose. One key signs; all of them
// verify. To rotate: Add the new key everywhere, then Use it, and Remove the
// old one when nothing signed with it is in use any more.
type KeyRing struct {
	purpose string
	mu      sync.RWMutex
	keys    map[string][]byte
	active  string
}

// NewKeyRing creates a ring with one key.
func NewKeyRing(purpose, id string, secret []byte) (*KeyRing, error) {
	r := &KeyRing{purpose: purpose, keys: map[string][]byte{}, active: id}
	return r, r.Add(id, secret)
}

// ParseKeys builds a ring from "id:hex,id:hex"; the first key signs. An
// empty text gives a ring with one random key, which is all a server on a
// laptop needs: its tokens end with the process.
func ParseKeys(purpose, text string) (*KeyRing, error) {
	if text == "" {
		return NewKeyRing(purpose, "dev", RandomSecret())
	}
	var ring *KeyRing
	for _, part := range strings.Split(text, ",") {
		id, value, _ := strings.Cut(part, ":")
		secret, err := hex.DecodeString(value)
		if err == nil && ring == nil {
			ring, err = NewKeyRing(purpose, id, secret)
		} else if err == nil {
			err = ring.Add(id, secret)
		}
		if err != nil {
			// The text holds secrets, so the message must not repeat it.
			return nil, fmt.Errorf("%s keys: want id:hex,id:hex with at least %d bytes each", purpose, minSecret)
		}
	}
	return ring, nil
}

// RandomSecret returns 32 random bytes.
func RandomSecret() []byte {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		panic(err) // no randomness: nothing this process signs could be trusted
	}
	return b
}

// Add adds a key that verifies but does not sign yet.
func (r *KeyRing) Add(id string, secret []byte) error {
	if !validName(id) || strings.Contains(id, ".") || len(secret) < minSecret {
		return fmt.Errorf("%s key %q: the id must be a simple name and the secret at least %d bytes", r.purpose, id, minSecret)
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.keys[id] != nil {
		// Replacing it would make everything signed with the old one invalid.
		return fmt.Errorf("%s key %q is listed twice", r.purpose, id)
	}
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

// Remove forgets a key: everything signed with it becomes invalid at once.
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

// Open returns the payload of a string made by Sign, or ErrSignature.
func (r *KeyRing) Open(s string) (string, error) {
	cut := strings.LastIndexByte(s, '.')
	if cut < 0 {
		return "", ErrSignature
	}
	id, body, _ := strings.Cut(s[:cut], ".")
	sum, err := b64.DecodeString(s[cut+1:])
	r.mu.RLock()
	secret := r.keys[id]
	r.mu.RUnlock()
	if err != nil || secret == nil || !hmac.Equal(sum, r.mac(secret, s[:cut])) {
		return "", ErrSignature
	}
	payload, err := b64.DecodeString(body)
	if err != nil {
		return "", ErrSignature
	}
	return string(payload), nil
}
