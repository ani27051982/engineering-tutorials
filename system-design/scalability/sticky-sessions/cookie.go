// The proxy's sticky cookie: which backend holds the session (and which
// one holds its replica), when the pin expires, and an HMAC over all of it
// so a client cannot forge, edit or extend a pin. (It can still ask without a
// cookie until it is placed where it wants: the MAC protects the pin, not the
// placement.)
//
//	v1.<key id>.<primary>.<secondary>.<expiry unix>.<mac>
//	v1.k1.b2.b3.1767268800.Qm9-4gk2X0Jd1u7n1aWb5A
//
// The MAC is HMAC-SHA256 over every other field, base64url, cut to 22
// characters (132 bits). Several keys can be active at once so the signing
// key can be rotated without unpinning everyone: new cookies are signed with
// the first key, cookies signed with any listed key are accepted.
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"strconv"
	"strings"
	"time"
)

// CookieName is the name of the proxy's cookie.
const CookieName = "lb"

// Cookie errors. Each is counted in sticky_cookie_rejected_total{reason}.
var (
	ErrCookieMalformed  = errors.New("sticky cookie malformed")
	ErrCookieTampered   = errors.New("sticky cookie MAC does not match")
	ErrCookieUnknownKey = errors.New("sticky cookie signed with an unknown key")
	ErrCookieExpired    = errors.New("sticky cookie expired")
)

// CookieKey is one signing key.
type CookieKey struct {
	ID     string
	Secret []byte
}

// CookieCodec signs and checks sticky cookies.
type CookieCodec struct {
	Keys []CookieKey   // Keys[0] signs; all verify
	TTL  time.Duration // how long a pin is valid (default 8 h)
}

// NewCookieCodec returns a codec with one key and the default TTL.
func NewCookieCodec(id string, secret []byte) *CookieCodec {
	return &CookieCodec{Keys: []CookieKey{{ID: id, Secret: secret}}, TTL: 8 * time.Hour}
}

// Pin is what a cookie says.
type Pin struct {
	Primary   string    `json:"primary"`
	Secondary string    `json:"secondary,omitempty"`
	Expires   time.Time `json:"expires"`
	KeyID     string    `json:"key_id"`
}

func (c *CookieCodec) ttl() time.Duration {
	if c.TTL <= 0 {
		return 8 * time.Hour
	}
	return c.TTL
}

func mac(secret []byte, payload string) string {
	h := hmac.New(sha256.New, secret)
	h.Write([]byte(payload))
	return base64.RawURLEncoding.EncodeToString(h.Sum(nil))[:22]
}

// Encode signs a pin that expires TTL after now (p.Expires is ignored).
func (c *CookieCodec) Encode(p Pin, now time.Time) string {
	k := c.Keys[0]
	payload := strings.Join([]string{"v1", k.ID, p.Primary, p.Secondary, strconv.FormatInt(now.Add(c.ttl()).Unix(), 10)}, ".")
	return payload + "." + mac(k.Secret, payload)
}

// Decode checks a cookie value and returns its pin. The MAC is checked
// before the expiry, so an edited expiry is reported as tampering, and in
// constant time (hmac.Equal), so a client cannot find the MAC byte by byte.
func (c *CookieCodec) Decode(v string, now time.Time) (Pin, error) {
	parts := strings.Split(v, ".")
	if len(parts) != 6 || parts[0] != "v1" || parts[2] == "" {
		return Pin{}, ErrCookieMalformed
	}
	exp, err := strconv.ParseInt(parts[4], 10, 64)
	if err != nil {
		return Pin{}, ErrCookieMalformed
	}
	payload := strings.Join(parts[:5], ".")
	for _, k := range c.Keys {
		if k.ID != parts[1] {
			continue
		}
		if !hmac.Equal([]byte(mac(k.Secret, payload)), []byte(parts[5])) {
			return Pin{}, ErrCookieTampered
		}
		p := Pin{Primary: parts[2], Secondary: parts[3], Expires: time.Unix(exp, 0).UTC(), KeyID: k.ID}
		if !now.Before(p.Expires) {
			return p, ErrCookieExpired
		}
		return p, nil
	}
	return Pin{}, ErrCookieUnknownKey
}
