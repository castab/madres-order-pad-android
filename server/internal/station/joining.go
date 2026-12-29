package station

import (
	"sync"

	"orderpad/internal/auth"
	"orderpad/internal/order"
	"orderpad/internal/printer"
	"orderpad/internal/ticket"
)

// joining is the one code that this station has given out itself. While it can be
// used, one more tablet can join.
type joining struct {
	mu   sync.Mutex
	code string
}

// PrintCode lets one more tablet join, with a code that goes to paper and is
// never returned. It is for a tablet's request, so it doesn't wait for a print.
func (s *Station) PrintCode() error {
	done, ok := s.tryPrinting()
	if !ok {
		return order.Refuse(busyPrinting)
	}
	defer done()
	_, err := s.printCode()
	return err
}

// PrintCodeInTurn is the same for someone at the station itself, who may see the
// code too. It waits for a print in progress.
func (s *Station) PrintCodeInTurn() (string, error) {
	s.printing.Lock()
	defer s.takeDevice()()
	return s.printCode()
}

// printCode must be called with device held. A code whose slip didn't print is void.
func (s *Station) printCode() (string, error) {
	if err := s.ready(); err != nil {
		return "", err
	}
	code, err := s.NewCode()
	if err != nil {
		return "", err
	}
	if result := s.transmit(ticket.CodeSlip(auth.Joined(s.Check, code))); result.Status != printer.Accepted {
		s.Codes.Void(code)
		return "", order.Refuse("The sign-in code didn't print, so it won't work. %s", result.Message)
	}
	return code, nil
}

// NewCode lets one more tablet join for a few minutes. The code before it stops
// working, so an older slip is worth nothing.
func (s *Station) NewCode() (string, error) {
	s.joining.mu.Lock()
	defer s.joining.mu.Unlock()
	s.Codes.Void(s.joining.code)
	s.joining.code = ""
	code, err := s.Codes.Mint()
	if err != nil {
		return "", order.Refuse("No code was made: %s.", err)
	}
	s.joining.code = code
	return code, nil
}

// Joinable reports whether a tablet can join with the code given out last.
func (s *Station) Joinable() bool {
	s.joining.mu.Lock()
	defer s.joining.mu.Unlock()
	return s.joining.code != "" && s.Codes.Unused(s.joining.code)
}
