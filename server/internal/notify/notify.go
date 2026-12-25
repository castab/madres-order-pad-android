// Package notify tells listeners that something they may show has changed, never
// what.
package notify

import "sync"

// Hub is ready to use. Telling the listeners never waits: one that is busy finds
// a single note when it looks again.
type Hub struct {
	mu   sync.Mutex
	each map[chan struct{}]struct{}
}

// Watch reports later changes until stop is called.
func (h *Hub) Watch() (changes <-chan struct{}, stop func()) {
	c := make(chan struct{}, 1)
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.each == nil {
		h.each = map[chan struct{}]struct{}{}
	}
	h.each[c] = struct{}{}
	return c, func() {
		h.mu.Lock()
		defer h.mu.Unlock()
		delete(h.each, c)
	}
}

// Watched reports whether anyone is listening.
func (h *Hub) Watched() bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	return len(h.each) > 0
}

// Changed leaves every listener a note.
func (h *Hub) Changed() {
	h.mu.Lock()
	defer h.mu.Unlock()
	for c := range h.each {
		select {
		case c <- struct{}{}:
		default:
		}
	}
}
