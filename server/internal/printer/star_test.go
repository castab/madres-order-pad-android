package printer

import (
	"strings"
	"testing"
	"time"

	"orderpad/internal/ticket/startest"
)

// starCable is a pretend Star on a cable. Transfers can be short.
type starCable struct {
	startest.Printer
	takes       int
	unplugAfter int
	// during happens once this many bytes arrived.
	during func(*starCable)
	after  int
	// answers changes what the printer replies.
	answers func([]byte) []byte

	open     bool
	received int
	reply    []byte
}

func (c *starCable) Open() string   { c.open = true; return "" }
func (c *starCable) Device() string { return "TSP143IIIU" }
func (c *starCable) Star() bool     { return true }
func (c *starCable) Close()         { c.open = false }

func (c *starCable) unplugged() bool {
	return !c.open || c.unplugAfter > 0 && c.received >= c.unplugAfter
}

func (c *starCable) Write(data []byte, timeoutMs int) int {
	if c.unplugged() {
		return -1
	}
	if c.takes > 0 && len(data) > c.takes {
		data = data[:c.takes]
	}
	c.received += len(data)
	if c.during != nil && c.received >= c.after {
		c.during(c)
		c.during = nil
	}
	c.Receive(data)
	reply := c.Replies()
	if c.answers != nil {
		reply = c.answers(reply)
	}
	c.reply = append(c.reply, reply...)
	return len(data)
}

// Read hands over a few bytes at a time, so that answers come in parts.
func (c *starCable) Read(timeoutMs int) []byte {
	if len(c.reply) == 0 {
		if !c.unplugged() {
			time.Sleep(time.Duration(timeoutMs) * time.Millisecond)
		}
		return nil
	}
	n := min(4, len(c.reply))
	out := c.reply[:n:n]
	c.reply = c.reply[n:]
	return out
}

func (c *starCable) printer() *USB {
	u := NewUSB(c)
	u.Timing.Status = 60 * time.Millisecond
	u.Timing.Confirm = 60 * time.Millisecond
	return u
}

func (c *starCable) check(t *testing.T) {
	t.Helper()
	if c.Problem != "" {
		t.Error(c.Problem)
	}
	if c.open {
		t.Error("left open")
	}
}

func TestStarPrintsOnceEach(t *testing.T) {
	c := &starCable{takes: 61}
	// Often enough for the printer's count to start over.
	for i := 1; i <= 24; i++ {
		if result := c.printer().Send(slip); result.Status != Accepted || !result.Confirmed {
			t.Fatalf("job %d: %+v", i, result)
		}
		if len(c.Pages) != i {
			t.Fatalf("%d pieces of paper after %d jobs", len(c.Pages), i)
		}
	}
	c.check(t)
}

func TestStarSaysWhatStopsIt(t *testing.T) {
	for name, c := range map[string]struct {
		cable *starCable
		link  Link
		says  string
	}{
		"ready":   {&starCable{}, LinkReady, "Ready."},
		"cover":   {&starCable{Printer: startest.Printer{CoverOpen: true}}, LinkReady, "cover is open"},
		"paper":   {&starCable{Printer: startest.Printer{PaperOut: true}}, LinkReady, "out of paper"},
		"fault":   {&starCable{Printer: startest.Printer{Fault: true}}, LinkReady, "reports an error"},
		"silent":  {&starCable{answers: func([]byte) []byte { return nil }}, LinkUnavailable, "didn't answer"},
		"unknown": {&starCable{answers: func([]byte) []byte { return []byte{0x12, 0x34} }}, LinkUnavailable, "knows: 12 34"},
	} {
		t.Run(name, func(t *testing.T) {
			state := c.cable.printer().Check()
			if state.Link != c.link || !strings.Contains(state.Message, c.says) || state.Device != "TSP143IIIU" {
				t.Errorf("got %+v", state)
			}
			if name == "ready" {
				return
			}
			if state.Blocker() == "" {
				t.Error("doesn't block")
			}
			result := c.cable.printer().Send(slip)
			if result.Status != Failed || !strings.Contains(result.Message, "Nothing was sent.") {
				t.Errorf("got %+v", result)
			}
			// Nothing comes out later either.
			c.cable.CoverOpen, c.cable.PaperOut, c.cable.Fault = false, false, false
			c.cable.Continue()
			if len(c.cable.Pages) != 0 {
				t.Error("printed")
			}
			c.cable.check(t)
		})
	}
}

// Whatever stops a print, the rest of it must not come out once that is put right.
func TestStarStoppedMidPrintIsUnknownAndStaysStopped(t *testing.T) {
	for name, c := range map[string]struct {
		stop func(*starCable)
		code string
	}{
		"cover": {func(c *starCable) { c.CoverOpen = true }, ""},
		"paper": {func(c *starCable) { c.PaperOut = true }, CodePaperOut},
	} {
		t.Run(name, func(t *testing.T) {
			cable := &starCable{during: c.stop, after: 9000}
			result := cable.printer().Send(slip)
			if result.Status != Unknown || result.Confirmed || c.code != "" && result.Code != c.code {
				t.Fatalf("got %+v", result)
			}
			cable.CoverOpen, cable.PaperOut = false, false
			cable.Continue()
			if len(cable.Pages) != 0 {
				t.Error("the rest printed by itself")
			}
			if result := cable.printer().Send(slip); result.Status != Accepted || len(cable.Pages) != 1 {
				t.Errorf("the next job: %+v, %d pieces of paper", result, len(cable.Pages))
			}
			cable.check(t)
		})
	}
}

func TestStarUnpluggedMidPrintIsUnknown(t *testing.T) {
	c := &starCable{takes: 64, unplugAfter: 9000}
	if result := c.printer().Send(slip); result.Status != Unknown || result.Code != CodeTransport {
		t.Fatalf("got %+v", result)
	}
}

func TestStarThatNeverCountsTheJobIsUnknown(t *testing.T) {
	stuck := false
	c := &starCable{during: func(*starCable) { stuck = true }, after: 9000}
	c.answers = func(reply []byte) []byte {
		if stuck && len(reply) == 9 {
			// Still at the count before the job.
			reply[7] = 2 << 1
		}
		return reply
	}
	if result := c.printer().Send(slip); result.Status != Unknown || result.Code != CodeTimeout {
		t.Fatalf("got %+v", result)
	}
}

// An earlier print that ends late raises the count too, and must not pass for the
// next one.
func TestStarStillBusyIsSentNothing(t *testing.T) {
	asked := 0
	c := &starCable{}
	c.answers = func(reply []byte) []byte {
		if len(reply) == 9 {
			// It ends the earlier print, and doesn't get to the new commands.
			asked++
			reply[7] = byte(min(asked, 2)) << 1
		}
		return reply
	}
	result := c.printer().Send(slip)
	if result.Status != Failed || !strings.Contains(result.Message, "busy") || len(c.Pages) != 0 {
		t.Fatalf("got %+v, %d pieces of paper", result, len(c.Pages))
	}
	c.check(t)
}

func TestStartCountAvoidsWhatAnEarlierPrintCanShow(t *testing.T) {
	for count := range 32 {
		start := startCount(count)
		if start == count || start == (count+1)%32 || start < 1 || start+1 > 31 {
			t.Errorf("%d leads to %d", count, start)
		}
	}
}
