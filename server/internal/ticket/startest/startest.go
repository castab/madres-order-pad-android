// Package startest is a pretend Star TSP143IIIU for tests. It is written from Star's
// command specification alone, not from the code that it checks. Nobody has compared
// it with a real one yet.
package startest

import (
	"bytes"
	"fmt"
	"strconv"
)

// Width is the bytes in a row of dots.
const Width = 72

// Row is one row of dots.
type Row [Width]byte

// Printer reads commands and prints pictures.
type Printer struct {
	// Pages are the pieces of paper that it cut off.
	Pages [][]Row
	// Count is how many marks it counted since it was last told to start over, up to 31.
	Count int
	// Cover, Paper and Fault stop it from printing.
	CoverOpen, PaperOut, Fault bool
	// Problem is the first command that a real one wouldn't take.
	Problem string

	document bool
	discards bool
	pending  []byte
	raster   bool
	picture  []Row
	replies  []byte
	marked   bool
	settings map[byte]int
}

// Blocked reports whether it can't print now.
func (p *Printer) Blocked() bool { return p.CoverOpen || p.PaperOut || p.Fault }

// Status is its answer when asked.
func (p *Printer) Status() []byte {
	reply := []byte{0x23, 0x06, 0, 0, 0, 0, 0, byte(p.Count&0x07<<1 | p.Count&0x18<<2), 0}
	if p.Blocked() {
		reply[2] |= 0x08
	}
	if p.CoverOpen {
		reply[2] |= 0x20
	}
	if p.Fault {
		reply[3] |= 0x20
	}
	if p.PaperOut {
		reply[5] |= 0x08
	}
	if p.marked {
		reply[2] |= 0x02
		p.marked = false
	}
	return reply
}

// Replies takes what it sent since the last time.
func (p *Printer) Replies() []byte {
	out := p.replies
	p.replies = nil
	return out
}

// Receive takes bytes, whole commands or not. Asking for the status is answered even
// while it can't print; the rest waits until it can.
func (p *Printer) Receive(data []byte) {
	p.pending = append(p.pending, data...)
	p.Continue()
}

// Continue carries on with what is waiting.
func (p *Printer) Continue() {
	ask := []byte{0x1B, 0x06, 0x01}
	for p.Problem == "" && len(p.pending) > 0 {
		if p.Blocked() {
			p.discards = p.discards || p.document
			// At once, whatever is ahead of it.
			if at := bytes.Index(p.pending, ask); at >= 0 {
				p.pending = append(p.pending[:at:at], p.pending[at+len(ask):]...)
				p.replies = append(p.replies, p.Status()...)
				continue
			}
			return
		}
		if p.discards {
			// What is left of the document never prints.
			end := []byte{0x1B, 0x1D, 0x03, 4, 0, 0}
			at := bytes.Index(p.pending, end)
			if at < 0 {
				return
			}
			p.pending = p.pending[at+len(end):]
			p.discards, p.document, p.raster, p.picture = false, false, false, nil
			continue
		}
		n := p.command(p.pending)
		if n == 0 {
			return
		}
		p.pending = p.pending[n:]
	}
}

// command runs the first command, and returns its length or 0 if more is to come.
func (p *Printer) command(in []byte) int {
	starts := func(prefix ...byte) bool { return bytes.HasPrefix(in, prefix) }
	switch {
	case starts(0x17):
		if len(p.picture) > 0 {
			p.Problem = "a mark with an unfinished picture"
		}
		p.Count = (p.Count + 1) % 32
		p.marked = true
		return 1
	case starts(0x1B, 0x06, 0x01):
		p.replies = append(p.replies, p.Status()...)
		return 3
	case starts(0x1B, 0x1E, 0x61, 0):
		return 4
	case starts(0x1B, 0x1E, 0x45, 0):
		p.Count, p.marked = 0, false
		return 4
	case starts(0x1B, 0x1D, 0x03, 3, 0, 0):
		p.document = true
		return 6
	case starts(0x1B, 0x1D, 0x03, 4, 0, 0):
		p.document = false
		return 6
	case starts(0x1B, 0x0C, 0x04):
		p.endPage()
		return 3
	case starts(0x1B, 0x2A, 0x72):
		return p.rasterCommand(in)
	case starts('b') && p.raster:
		if len(in) < 3 {
			return 0
		}
		n := int(in[1]) + int(in[2])<<8
		if n < 1 || n > Width {
			p.Problem = fmt.Sprintf("a row of %d bytes", n)
			return 0
		}
		if len(in) < 3+n {
			return 0
		}
		var row Row
		copy(row[:], in[3:3+n])
		p.picture = append(p.picture, row)
		return 3 + n
	case len(in) < 6 && in[0] == 0x1B && (len(in) < 4 || in[1] == 0x1D):
		return 0
	}
	p.Problem = fmt.Sprintf("unknown command % X", in[:min(len(in), 8)])
	return 0
}

func (p *Printer) rasterCommand(in []byte) int {
	if len(in) < 4 {
		return 0
	}
	switch in[3] {
	case 'A':
		if !p.raster {
			p.raster, p.picture, p.settings = true, nil, map[byte]int{'E': 13}
		}
		return 4
	case 'B':
		if len(p.picture) > 0 {
			p.endPage()
		}
		p.raster = false
		return 4
	case 'C':
		p.picture = nil
		return 4
	}
	end := bytes.IndexByte(in[4:], 0)
	if end < 0 {
		return 0
	}
	value, err := strconv.Atoi(string(in[4 : 4+end]))
	if err != nil || !p.raster {
		p.Problem = fmt.Sprintf("bad setting % X", in[:4+end+1])
		return 0
	}
	switch in[3] {
	case 'Y':
		p.picture = append(p.picture, make([]Row, value)...)
	case 'P', 'Q', 'E':
		// Ignored while there is a picture.
		if len(p.picture) == 0 {
			p.settings[in[3]] = value
		}
	default:
		p.Problem = fmt.Sprintf("unknown setting %q", in[3])
		return 0
	}
	return 4 + end + 1
}

func (p *Printer) endPage() {
	if len(p.picture) == 0 {
		return
	}
	if p.settings['E'] != 13 || p.settings['P'] != 0 {
		p.Problem = fmt.Sprintf("cut with settings %v", p.settings)
	}
	p.Pages = append(p.Pages, p.picture)
	p.picture = nil
}
