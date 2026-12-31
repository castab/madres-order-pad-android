package ticket

import "bytes"

// ESC/POS encoding for the Epson TM-T88V.

const (
	esc = 0x1B
	gs  = 0x1D
	dle = 0x10
	eot = 0x04
	lf  = 0x0A
)

var (
	// Initialize is ESC @, then WPC1252 (table 16) for English and Spanish accents,
	// then GS b 1, which smooths the edges of enlarged characters.
	initialize = []byte{esc, 0x40, esc, 0x74, 0x10, gs, 0x62, 0x01}

	// DisableAutoStatus is GS a 0: no unsolicited status, so replies always
	// answer our own question.
	DisableAutoStatus = []byte{gs, 0x61, 0x00}

	// TransmitPaperStatus is GS r 1: answered only after everything sent before
	// it has been processed.
	TransmitPaperStatus = []byte{gs, 0x72, 0x01}

	partialCut = []byte{lf, gs, 0x56, 0x42, 0x10}
	compactCut = []byte{gs, 0x56, 0x42, 0x10}
)

// RealtimeStatus is DLE EOT n: 1 (printer), 2 (offline cause) or 4 (paper).
func RealtimeStatus(n byte) []byte { return []byte{dle, eot, n} }

func flag(on bool) byte {
	if on {
		return 1
	}
	return 0
}

// ESCPOS is the byte stream for a job.
func ESCPOS(job Job) []byte {
	var out bytes.Buffer
	out.Write(initialize)
	for _, e := range job.Elements {
		if !e.IsLine() {
			if e.Compact {
				out.Write(compactCut)
			} else {
				out.Write(partialCut)
			}
			out.Write(initialize)
			continue
		}
		out.Write([]byte{esc, 0x61, flag(e.Align == Center)})
		out.Write([]byte{esc, 0x4D, flag(e.Font == FontB)})
		out.Write([]byte{gs, 0x21, byte((e.WidthScale-1)<<4 | (e.HeightScale - 1))})
		for _, run := range e.Runs {
			out.Write([]byte{esc, 0x45, flag(run.Bold)})
			if run.Inverse {
				out.Write([]byte{gs, 0x42, 1})
			}
			out.Write(Encode(run.Text))
			if run.Inverse {
				out.Write([]byte{gs, 0x42, 0})
			}
		}
		out.WriteByte(lf)
	}
	return out.Bytes()
}

// HardwareStatus is what the printer says about itself.
type HardwareStatus struct {
	Online       bool `json:"online"`
	CoverOpen    bool `json:"coverOpen"`
	PaperOut     bool `json:"paperOut"`
	PaperNearEnd bool `json:"paperNearEnd"`
	Error        bool `json:"error"`
	// LowUnknown means that this printer never says when paper is low.
	LowUnknown bool `json:"lowUnknown,omitempty"`
}

// Blocker is the first thing stopping a print, or "". Low paper never blocks.
func (s HardwareStatus) Blocker() string {
	switch {
	case s.CoverOpen:
		return "The printer cover is open."
	case s.PaperOut:
		return "The printer is out of paper."
	case s.Error:
		return "The printer reports an error. Turn it off and on, then check it."
	case !s.Online:
		return "The printer is offline."
	}
	return ""
}

// ParseStatus reads the replies to DLE EOT 1, 2 and 4; nil when they aren't
// status bytes.
func ParseStatus(printer, offline, paper byte) *HardwareStatus {
	// Every status byte has bit 1 and bit 4 set, bits 0 and 7 clear.
	for _, b := range []byte{printer, offline, paper} {
		if b&0x93 != 0x12 {
			return nil
		}
	}
	return &HardwareStatus{
		Online:       printer&0x08 == 0,
		CoverOpen:    offline&0x04 != 0,
		PaperOut:     paper&0x60 == 0x60 || offline&0x20 != 0,
		PaperNearEnd: paper&0x0C == 0x0C,
		Error:        offline&0x40 != 0,
	}
}
