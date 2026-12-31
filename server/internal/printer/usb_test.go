package printer

import (
	"bytes"
	"encoding/json"
	"testing"
	"time"

	"orderpad/internal/ticket"
)

// cable is a USB printer. Replies come in packets, and transfers can be short.
type cable struct {
	problem string
	// takes is the most bytes one transfer moves; 0 for all of them.
	takes int
	// unplugAfter ends every transfer once this many bytes arrived.
	unplugAfter    int
	noDone, silent bool
	coverOpen      bool

	open     bool
	opened   int
	received bytes.Buffer
	reply    []byte
}

func (c *cable) Open() string {
	if c.problem == "" {
		c.open = true
		c.opened++
	}
	return c.problem
}
func (c *cable) Device() string { return "TM-T88V" }
func (c *cable) Star() bool     { return false }
func (c *cable) Close()         { c.open = false }

func (c *cable) unplugged() bool {
	return !c.open || c.unplugAfter > 0 && c.received.Len() >= c.unplugAfter
}

func (c *cable) Write(data []byte, timeoutMs int) int {
	if c.unplugged() {
		return -1
	}
	if c.takes > 0 && len(data) > c.takes {
		data = data[:c.takes]
	}
	c.received.Write(data)
	all := c.received.Bytes()
	first := byte(0x16)
	if c.coverOpen {
		first = 0x1E
	}
	for query, answer := range map[byte]byte{1: first, 2: 0x12, 4: 0x12} {
		if c.coverOpen && query == 2 {
			answer = 0x16
		}
		if !c.silent && bytes.HasSuffix(all, ticket.RealtimeStatus(query)) {
			c.reply = append(c.reply, answer)
		}
	}
	if !c.noDone && bytes.HasSuffix(all, ticket.TransmitPaperStatus) {
		// A stale status byte in the same packet must not be taken for the answer.
		c.reply = append(c.reply, 0x12, 0x00)
	}
	return len(data)
}

func (c *cable) Read(timeoutMs int) []byte {
	reply := c.reply
	c.reply = nil
	if len(reply) == 0 && !c.unplugged() {
		time.Sleep(time.Duration(timeoutMs) * time.Millisecond)
	}
	return reply
}

func (c *cable) printer() *USB {
	u := NewUSB(c)
	u.Timing.Status = 60 * time.Millisecond
	u.Timing.Confirm = 60 * time.Millisecond
	return u
}

func (c *cable) printed() bool { return bytes.Contains(c.received.Bytes(), []byte("PRINTER CHECK")) }

func TestUSBCarriesTheSameJobAsTheNetwork(t *testing.T) {
	// Seven at a time, so the transfers are short.
	c := &cable{takes: 7}
	if result := c.printer().Send(slip); result.Status != Accepted || !result.Confirmed {
		t.Fatalf("got %+v", result)
	}
	want := append(append([]byte{}, ticket.ESCPOS(slip)...), ticket.TransmitPaperStatus...)
	if !bytes.HasSuffix(c.received.Bytes(), want) {
		t.Fatal("the printer didn't receive exactly the job followed by the confirmation query")
	}
	if c.open || c.opened != 1 {
		t.Errorf("open %v after %d opens", c.open, c.opened)
	}
}

func TestUSBUnpluggedMidJobIsUnknown(t *testing.T) {
	c := &cable{takes: 64, unplugAfter: 200}
	if result := c.printer().Send(slip); result.Status != Unknown || result.Code != CodeTransport {
		t.Fatalf("got %+v", result)
	}
}

func TestUSBWithoutConfirmationIsUnknown(t *testing.T) {
	c := &cable{noDone: true}
	if result := c.printer().Send(slip); result.Status != Unknown || result.Code != CodeTimeout {
		t.Fatalf("got %+v", result)
	}
}

func TestNothingIsSentToABlockedUSBPrinter(t *testing.T) {
	for name, c := range map[string]*cable{
		"missing":    {problem: "No printer found."},
		"silent":     {silent: true},
		"cover open": {coverOpen: true},
	} {
		t.Run(name, func(t *testing.T) {
			if result := c.printer().Send(slip); result.Status != Failed || c.printed() {
				t.Errorf("got %+v, printed %v", result, c.printed())
			}
			if state := c.printer().Check(); state.Blocker() == "" || state.Device != "TM-T88V" {
				t.Errorf("got %+v", state)
			}
			if c.open {
				t.Error("left open")
			}
		})
	}
}

// The first apps can't read an answer that names another kind of printer.
func TestOnlyFamiliarKindsAreNamed(t *testing.T) {
	for p, want := range map[Printer]string{
		NewNetwork("x:1"): `"NETWORK"`, NewSimulated(): `"SIMULATED"`, None{}: "null", (&cable{}).printer(): "null",
	} {
		data, err := json.Marshal(p.Check())
		if err != nil || !bytes.Contains(data, []byte(`"kind":`+want+`,`)) {
			t.Errorf("%s: %s %v, want kind %s", p.Kind(), data, err, want)
		}
	}
}
