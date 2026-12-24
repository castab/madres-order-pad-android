package auth

import (
	"sync"
	"time"
)

const (
	window        = 15 * time.Minute
	perAddressMax = 5
	overallMax    = 100
)

// Limiter bounds code guessing, per address and across the whole station. An
// attempt is reserved before the code is looked at; success gives it back.
type Limiter struct {
	Now func() time.Time

	mu       sync.Mutex
	attempts []attempt
}

type attempt struct {
	address string
	at      time.Time
}

func (l *Limiter) now() time.Time {
	if l.Now != nil {
		return l.Now()
	}
	return time.Now()
}

// Reserve records an attempt. When refused, wait says how long until one is
// allowed again.
func (l *Limiter) Reserve(address string) (ok bool, wait time.Duration) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	kept := l.attempts[:0]
	for _, a := range l.attempts {
		if now.Sub(a.at) < window {
			kept = append(kept, a)
		}
	}
	l.attempts = kept

	mine := 0
	var oldestMine time.Time
	for _, a := range l.attempts {
		if a.address == address {
			if mine == 0 {
				oldestMine = a.at
			}
			mine++
		}
	}
	switch {
	case mine >= perAddressMax:
		return false, window - now.Sub(oldestMine)
	case len(l.attempts) >= overallMax:
		return false, window - now.Sub(l.attempts[0].at)
	}
	l.attempts = append(l.attempts, attempt{address, now})
	return true, 0
}

// Succeeded forgets an address's attempts.
func (l *Limiter) Succeeded(address string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	kept := l.attempts[:0]
	for _, a := range l.attempts {
		if a.address != address {
			kept = append(kept, a)
		}
	}
	l.attempts = kept
}
