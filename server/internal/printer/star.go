package printer

import (
	"fmt"
	"time"

	"orderpad/internal/ticket"
)

// starExchange is the conversation with a Star TSP143IIIU, which prints pictures. It
// follows Star's published commands. A real one has printed, but not been put
// through every fault. An answer that it doesn't understand means no printing.
type starExchange struct{ exchange }

// starAsk is how often a printing Star is asked how far it is.
const starAsk = 100 * time.Millisecond

func (e starExchange) look() (Link, string, *ticket.HardwareStatus) {
	status, _, problem := e.ask(e.timing.Status)
	if status == nil {
		return LinkUnavailable, problem, nil
	}
	if blocker := status.Blocker(); blocker != "" {
		return LinkReady, blocker, status
	}
	return LinkReady, "Ready.", status
}

// send transfers one job and waits for the printer to say it printed it.
//
// Evidence for "accepted": every byte was written, and the printer's count of marks
// went up by the one at the end of the job, which it only counts once everything
// before it is printed.
func (e starExchange) send(job ticket.Job) Result {
	drain(e.wire)
	if e.write(ticket.StarAskOnly) != nil {
		return Result{Status: Failed, Code: CodePrinterError, Message: silent + " Nothing was sent."}
	}
	status, count, problem := e.ask(e.timing.Status)
	if status == nil {
		return Result{Status: Failed, Code: CodePrinterError, Message: problem + " Nothing was sent."}
	}
	if blocker := status.Blocker(); blocker != "" {
		return Result{Status: Failed, Code: blockedCode(status), Message: blocker + " Nothing was sent."}
	}
	before := startCount(count)
	if !e.countTo(before) {
		return Result{Status: Failed, Code: CodePrinterError,
			Message: "The printer is still busy. If it stays that way, turn it off and on. Nothing was sent."}
	}
	if failure := e.transfer(ticket.Star(job)); failure != nil {
		return *failure
	}
	return e.confirm(job, before+1)
}

// startCount is where the count begins for the next job. An unfinished print from
// before may still raise the count that the printer gave by one, so it is neither.
func startCount(count int) int {
	if count+2 < 30 {
		return count + 2
	}
	return 2
}

// countTo starts the printer's count over and raises it, and reports whether the
// printer got there. It has then dealt with everything it was sent before.
func (e starExchange) countTo(want int) bool {
	command := ticket.StarClearCount
	for range want {
		command = append(command[:len(command):len(command)], ticket.StarMark...)
	}
	if e.write(command) != nil {
		return false
	}
	deadline := time.Now().Add(4 * e.timing.Status)
	for time.Now().Before(deadline) {
		if status, count, _ := e.ask(e.timing.Status); status != nil && count == want {
			return status.Blocker() == ""
		}
		time.Sleep(min(starAsk, e.timing.Status/10))
	}
	return false
}

func (e starExchange) confirm(job ticket.Job, want int) Result {
	wait := e.timing.Confirm + time.Duration(job.EstimatedMM())*10*time.Millisecond
	deadline := time.Now().Add(wait)
	for time.Now().Before(deadline) {
		status, count, _ := e.ask(min(e.timing.Status, time.Until(deadline)))
		switch {
		case status == nil:
		case status.PaperOut:
			return Result{Status: Unknown, Code: CodePaperOut,
				Message: "The printer ran out of paper. The ticket may be incomplete."}
		case count == want:
			return Result{Status: Accepted, Message: "The printer processed the whole job.", Confirmed: true}
		case status.Blocker() != "":
			return Result{Status: Unknown, Code: blockedCode(status),
				Message: status.Blocker() + " The ticket may have printed, fully or partly."}
		}
		time.Sleep(min(starAsk, e.timing.Status/10))
	}
	return notConfirmed
}

// ask returns the printer's status and its count of marks, or what is wrong. It
// prints nothing.
func (e starExchange) ask(timeout time.Duration) (status *ticket.HardwareStatus, count int, problem string) {
	drain(e.wire)
	if e.write(ticket.StarStatus) != nil || e.wire.SetReadDeadline(time.Now().Add(timeout)) != nil {
		return nil, 0, silent
	}
	var received []byte
	buffer := make([]byte, 64)
	for len(received) < 256 {
		n, err := e.wire.Read(buffer)
		received = append(received, buffer[:n]...)
		if status, count = ticket.ParseStarStatus(received); status != nil {
			return status, count, ""
		}
		if err != nil || n == 0 {
			break
		}
	}
	if len(received) == 0 {
		return nil, 0, silent
	}
	return nil, 0, fmt.Sprintf("The printer's answer isn't one this app knows: % X.", received[:min(len(received), 16)])
}
