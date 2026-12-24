package printer

import (
	"bytes"
	"net"
	"sync"
	"testing"
	"time"

	"orderpad/internal/ticket"
)

// fake is a port 9100 printer: it answers status queries and remembers what it
// was sent.
type fake struct {
	// Status replies to DLE EOT 1, 2 and 4.
	status [3]byte
	// done answers GS r 1.
	done           byte
	silent, noDone bool
	// dropAfter closes the connection once this many bytes of a job arrived.
	dropAfter int

	mu       sync.Mutex
	received bytes.Buffer
}

func healthy() *fake { return &fake{status: [3]byte{0x16, 0x12, 0x12}} }

func (f *fake) start(t *testing.T) *Network {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { listener.Close() })
	go func() {
		for {
			conn, err := listener.Accept()
			if err != nil {
				return
			}
			go f.serve(conn)
		}
	}()
	n := NewNetwork(listener.Addr().String())
	n.Timing.Status = 150 * time.Millisecond
	n.Timing.Confirm = 200 * time.Millisecond
	n.Timing.ChunkBytes = 64
	return n
}

func (f *fake) serve(conn net.Conn) {
	defer conn.Close()
	var window []byte
	buffer := make([]byte, 1)
	job := 0
	for {
		if _, err := conn.Read(buffer); err != nil {
			return
		}
		f.mu.Lock()
		f.received.WriteByte(buffer[0])
		f.mu.Unlock()
		if window = append(window, buffer[0]); len(window) > 3 {
			window = window[1:]
		}
		switch {
		case len(window) == 3 && window[0] == 0x10 && window[1] == 0x04:
			index := map[byte]int{1: 0, 2: 1, 4: 2}[window[2]]
			if !f.silent {
				conn.Write([]byte{f.status[index]})
			}
			window = nil
		case len(window) == 3 && window[0] == 0x1D && window[1] == 0x72:
			if !f.noDone {
				conn.Write([]byte{f.done})
			}
			window = nil
		default:
			if job++; f.dropAfter > 0 && job > f.dropAfter {
				return
			}
		}
	}
}

func (f *fake) got() []byte {
	f.mu.Lock()
	defer f.mu.Unlock()
	return bytes.Clone(f.received.Bytes())
}

var slip = ticket.TestSlip(1_797_805_500_000, -6*3600)

// printed reports whether any of the job reached the printer.
func (f *fake) printed() bool { return bytes.Contains(f.got(), []byte("PRINTER CHECK")) }

func TestAcceptedOnlyAfterThePrinterConfirms(t *testing.T) {
	f := healthy()
	result := f.start(t).Send(slip)
	if result.Status != Accepted || !result.Confirmed || result.Simulated {
		t.Fatalf("got %+v", result)
	}
	want := append(append([]byte{}, ticket.ESCPOS(slip)...), ticket.TransmitPaperStatus...)
	if !bytes.HasSuffix(f.got(), want) {
		t.Fatal("the printer didn't receive exactly the job followed by the confirmation query")
	}
}

func TestNothingIsSentToABlockedPrinter(t *testing.T) {
	for name, c := range map[string]struct {
		status  [3]byte
		silent  bool
		code    string
		message string
	}{
		"cover open": {status: [3]byte{0x1E, 0x16, 0x12}, code: CodeCoverOpen, message: "The printer cover is open. Nothing was sent."},
		"paper out":  {status: [3]byte{0x1E, 0x32, 0x72}, code: CodePaperOut, message: "The printer is out of paper. Nothing was sent."},
		"offline":    {status: [3]byte{0x1E, 0x12, 0x12}, code: CodePrinterError, message: "The printer is offline. Nothing was sent."},
		"silent":     {silent: true, code: CodePrinterError, message: "The printer didn't answer. Check that its cover is closed and it has paper. Nothing was sent."},
	} {
		t.Run(name, func(t *testing.T) {
			f := &fake{status: c.status, silent: c.silent}
			n := f.start(t)
			result := n.Send(slip)
			if result.Status != Failed || result.Code != c.code || result.Message != c.message {
				t.Errorf("got %+v", result)
			}
			if f.printed() {
				t.Error("job bytes reached the printer")
			}
			if n.Check().Blocker() == "" {
				t.Error("the status check doesn't report a blocker")
			}
		})
	}
}

func TestLowPaperDoesNotBlock(t *testing.T) {
	f := &fake{status: [3]byte{0x16, 0x12, 0x1E}}
	state := f.start(t).Check()
	if state.Blocker() != "" || !state.Hardware.PaperNearEnd || state.Message != "Ready. Paper is low." {
		t.Fatalf("got %+v", state)
	}
}

func TestNoConfirmationIsUnknown(t *testing.T) {
	f := healthy()
	f.noDone = true
	if result := f.start(t).Send(slip); result.Status != Unknown || result.Code != CodeTimeout {
		t.Fatalf("got %+v", result)
	}
}

func TestRunningOutDuringTheJobIsUnknown(t *testing.T) {
	f := healthy()
	f.done = 0x0C
	if result := f.start(t).Send(slip); result.Status != Unknown || result.Code != CodePaperOut {
		t.Fatalf("got %+v", result)
	}
}

func TestADroppedConnectionIsUnknown(t *testing.T) {
	f := healthy()
	f.dropAfter = 100
	if result := f.start(t).Send(slip); result.Status != Unknown {
		t.Fatalf("got %+v", result)
	}
}

func TestAnUnreachablePrinterFailsCleanly(t *testing.T) {
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	address := listener.Addr().String()
	listener.Close()
	n := NewNetwork(address)
	if state := n.Check(); state.Link != LinkNotConnected || state.Blocker() == "" {
		t.Errorf("check: %+v", state)
	}
	if result := n.Send(slip); result.Status != Failed || result.Code != CodeDisconnected {
		t.Errorf("send: %+v", result)
	}
}
