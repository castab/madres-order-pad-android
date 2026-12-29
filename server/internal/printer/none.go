package printer

import "orderpad/internal/ticket"

const noneChosen = "No printer is chosen. Choose one in Order tools."

// None is a station whose printer hasn't been chosen yet. It refuses everything,
// so no order gets a number that was never going to print.
type None struct{}

// Kind is always KindNone.
func (None) Kind() Kind { return KindNone }

// Check says that there is no printer.
func (None) Check() State {
	return State{Kind: KindNone, Link: LinkNotConnected, Message: noneChosen}
}

// Send sends nothing.
func (None) Send(ticket.Job) Result {
	return Result{Status: Failed, Code: CodeDisconnected, Message: noneChosen + " Nothing was sent."}
}
