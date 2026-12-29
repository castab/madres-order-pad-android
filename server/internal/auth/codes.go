// Package auth is how a tablet earns its place on a shared Wi-Fi: one-time
// codes, device tokens, rate limits and the station's certificate. The code
// format follows the web app's access codes.
package auth

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"strings"
	"sync"
	"time"
)

const (
	// Alphabet has no characters that read alike (no 0, 1, I, L, O).
	Alphabet   = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
	codeLength = 10

	// CodeLifetime is how long a code can be redeemed.
	CodeLifetime = 5 * time.Minute
	// OutstandingLimit is the most unused codes at once.
	OutstandingLimit = 10
)

func symbol() byte {
	// Rejection sampling keeps every symbol equally likely.
	limit := byte(256 - 256%len(Alphabet))
	var b [1]byte
	for {
		if _, err := rand.Read(b[:]); err != nil {
			panic(err)
		}
		if b[0] < limit {
			return Alphabet[int(b[0])%len(Alphabet)]
		}
	}
}

// Group splits a code or check in two halves for reading: XXXXX-XXXXX.
func Group(s string) string { return s[:len(s)/2] + "-" + s[len(s)/2:] }

// Joined is what a person types to join: the station check, which the app compares
// with the station's key before it sends anything, then the sign-in code.
func Joined(check, code string) string { return Group(check) + "-" + Group(code) }

// Normalize removes the spacing people type and uppercases.
func Normalize(s string) string {
	return strings.ToUpper(strings.NewReplacer("-", "", " ", "").Replace(s))
}

// Codes are the unused sign-in codes. They live only in memory and are timed by
// the monotonic clock, because the station's wall clock can't be trusted; a
// restart voids them.
type Codes struct {
	// Now defaults to time.Now; its monotonic reading is what expires codes.
	Now func() time.Time

	mu   sync.Mutex
	live map[[sha256.Size]byte]time.Time
}

func (c *Codes) now() time.Time {
	if c.Now != nil {
		return c.Now()
	}
	return time.Now()
}

func (c *Codes) prune(now time.Time) {
	for hash, expires := range c.live {
		if !now.Before(expires) {
			delete(c.live, hash)
		}
	}
}

// Mint creates a code.
func (c *Codes) Mint() (string, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	now := c.now()
	c.prune(now)
	if len(c.live) >= OutstandingLimit {
		return "", errors.New("too many unused codes: use or revoke them first")
	}
	if c.live == nil {
		c.live = map[[sha256.Size]byte]time.Time{}
	}
	raw := make([]byte, codeLength)
	for i := range raw {
		raw[i] = symbol()
	}
	c.live[sha256.Sum256(raw)] = now.Add(CodeLifetime)
	return string(raw), nil
}

// Redeem spends a code. It is true exactly once per code.
func (c *Codes) Redeem(typed string) bool {
	hash := sha256.Sum256([]byte(Normalize(typed)))
	c.mu.Lock()
	defer c.mu.Unlock()
	c.prune(c.now())
	_, ok := c.live[hash]
	delete(c.live, hash)
	return ok
}

// Unused reports whether a code can still be redeemed.
func (c *Codes) Unused(code string) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.prune(c.now())
	_, ok := c.live[sha256.Sum256([]byte(Normalize(code)))]
	return ok
}

// Void forgets one code, for a slip that never printed or a code no longer shown.
func (c *Codes) Void(code string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	delete(c.live, sha256.Sum256([]byte(Normalize(code))))
}

// VoidAll forgets every unused code.
func (c *Codes) VoidAll() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.prune(c.now())
	n := len(c.live)
	clear(c.live)
	return n
}

// Outstanding is how long each unused code has left.
func (c *Codes) Outstanding() []time.Duration {
	c.mu.Lock()
	defer c.mu.Unlock()
	now := c.now()
	c.prune(now)
	left := []time.Duration{}
	for _, expires := range c.live {
		left = append(left, expires.Sub(now))
	}
	return left
}

// NewToken is a device's long-lived credential: 32 random bytes.
func NewToken() string {
	var b [32]byte
	if _, err := rand.Read(b[:]); err != nil {
		panic(err)
	}
	return base64.RawURLEncoding.EncodeToString(b[:])
}

// TokenHash is what the station stores in place of a token.
func TokenHash(token string) []byte {
	sum := sha256.Sum256([]byte(token))
	return sum[:]
}
