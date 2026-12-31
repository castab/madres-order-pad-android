package ticket

import (
	"bytes"
	"strconv"
)

// Commands of the Star TSP143IIIU, which prints only pictures: "STAR Graphic Mode
// Command Specifications", Rev. 2.32.

var (
	// StarAskOnly is ESC RS a 0: no unsolicited status.
	StarAskOnly = []byte{esc, 0x1E, 0x61, 0}

	// StarStatus is ESC ACK SOH: asks for the status, which is answered at once.
	StarStatus = []byte{esc, 0x06, 0x01}

	// StarClearCount is ESC RS E 0: sets the count of StarMark to zero.
	StarClearCount = []byte{esc, 0x1E, 0x45, 0}

	// StarMark is ETB: raises the count, only once everything sent before it is
	// printed.
	StarMark = []byte{0x17}

	// starBegin is ESC GS ETX 3: starts a document. After an error, such as an open
	// cover, the printer discards what is left of it instead of printing it later.
	starBegin = []byte{esc, 0x1D, 0x03, 3, 0, 0}
	// starEnd is ESC GS ETX 4: ends the document.
	starEnd = []byte{esc, 0x1D, 0x03, 4, 0, 0}

	starEnterRaster = []byte{esc, 0x2A, 0x72, 0x41}
	starQuitRaster  = []byte{esc, 0x2A, 0x72, 0x42}
	starClearRaster = []byte{esc, 0x2A, 0x72, 0x43}
	// starEndPage prints the picture, feeds it to the cutter and cuts.
	starEndPage = []byte{esc, 0x0C, 0x04}
)

const (
	starPageLength = 0x50 // 0: as long as the picture
	starQuality    = 0x51 // 1: normal
	starEndMode    = 0x45 // 13: feed and cut partially
	starMoveDown   = 0x59
)

// starSet is ESC * r, a setting, its value in digits, and NUL.
func starSet(setting byte, value int) []byte {
	return append(strconv.AppendInt([]byte{esc, 0x2A, 0x72, setting}, int64(value), 10), 0)
}

// Star is the byte stream for a job, with a StarMark once it is printed. The mark is
// inside the document: a discarded job doesn't count.
func Star(job Job) []byte {
	var out bytes.Buffer
	out.Write(starBegin)
	out.Write(starEnterRaster)
	// What a broken-off print left behind isn't printed, nor in the way of the settings.
	out.Write(starClearRaster)
	out.Write(starSet(starPageLength, 0))
	out.Write(starSet(starQuality, 1))
	out.Write(starSet(starEndMode, 13))
	for _, page := range Raster(job) {
		blank := 0
		for y := range page.Height() {
			row := bytes.TrimRight(page.Row(y), "\x00")
			if len(row) == 0 {
				blank++
				continue
			}
			if blank > 0 {
				out.Write(starSet(starMoveDown, blank))
				blank = 0
			}
			out.Write([]byte{'b', byte(len(row)), 0})
			out.Write(withoutEnd(row))
		}
		if blank > 0 {
			out.Write(starSet(starMoveDown, blank))
		}
		out.Write(starEndPage)
	}
	out.Write(starQuitRaster)
	out.Write(StarMark)
	out.Write(starEnd)
	return out.Bytes()
}

// withoutEnd changes one dot of a row that happens to hold the command that ends a
// document, which the printer may look for in pictures too.
func withoutEnd(row []byte) []byte {
	end := starEnd[:4]
	if !bytes.Contains(row, end) {
		return row
	}
	return bytes.ReplaceAll(row, end, append(bytes.Clone(end[:3]), end[3]|1))
}

// starReply is the length of a status answer that begins with this byte, or 0 if
// none does.
func starReply(first byte) int {
	// Only the first byte of an answer has bit 0.
	if first&0x91 != 0x01 {
		return 0
	}
	if n := int(first>>1&0x07 | first>>2&0x08); n >= 9 {
		return n
	}
	return 0
}

// ParseStarStatus finds the last whole status answer in what a Star sent, and how
// many StarMarks it had counted, up to 31. The status is nil when there is none.
func ParseStarStatus(received []byte) (status *HardwareStatus, count int) {
	for i := 0; i < len(received); i++ {
		n := starReply(received[i])
		if n == 0 || i+n > len(received) {
			continue
		}
		reply := received[i : i+n]
		whole := true
		for _, b := range reply[1:] {
			whole = whole && b&0x91 == 0
		}
		if !whole {
			continue
		}
		status = &HardwareStatus{
			Online:    reply[2]&0x08 == 0,
			CoverOpen: reply[2]&0x20 != 0,
			// Stopped by a hot head, a fault that stays, or the cutter.
			Error:      reply[3]&0x68 != 0,
			PaperOut:   reply[5]&0x08 != 0,
			LowUnknown: true,
		}
		count = int(reply[7]>>1&0x07 | reply[7]>>2&0x18)
		i += n - 1
	}
	return status, count
}
