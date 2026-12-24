package ticket

import (
	"encoding/json"
	"math"
	"strings"
)

// The logical paper: exactly what the preview shows and the printer receives.
// Columns assume 80 mm paper on a TM-T88V (512 dots at 180 dpi). The JSON form
// is what the app's preview reads.

// Font is one of the printer's two built-in fonts.
type Font string

const (
	FontA Font = "A"
	FontB Font = "B"
)

// Columns is the number of characters across the paper at normal width.
func (f Font) Columns() int {
	if f == FontB {
		return 56
	}
	return 42
}

func (f Font) heightDots() int {
	if f == FontB {
		return 17
	}
	return 24
}

// Align is the horizontal placement of a line.
type Align string

const (
	Left   Align = "LEFT"
	Center Align = "CENTER"
)

// Run is text with one style.
type Run struct {
	Text    string `json:"text"`
	Bold    bool   `json:"bold"`
	Inverse bool   `json:"inverse"`
}

const (
	lineType = "line"
	cutType  = "cut"
)

// Element is a printed line or a partial cut.
type Element struct {
	Type string
	// Line fields.
	Runs        []Run
	Font        Font
	WidthScale  int
	HeightScale int
	Align       Align
	// Compact leaves less margin under the customer slip.
	Compact bool
}

type lineJSON struct {
	Type        string `json:"type"`
	Runs        []Run  `json:"runs"`
	Font        Font   `json:"font"`
	WidthScale  int    `json:"widthScale"`
	HeightScale int    `json:"heightScale"`
	Align       Align  `json:"align"`
}

type cutJSON struct {
	Type    string `json:"type"`
	Compact bool   `json:"compact"`
}

// MarshalJSON writes only the fields that belong to the element's type.
func (e Element) MarshalJSON() ([]byte, error) {
	if e.Type == cutType {
		return json.Marshal(cutJSON{Type: cutType, Compact: e.Compact})
	}
	runs := e.Runs
	if runs == nil {
		runs = []Run{}
	}
	return json.Marshal(lineJSON{lineType, runs, e.Font, e.WidthScale, e.HeightScale, e.Align})
}

// UnmarshalJSON reads either element type.
func (e *Element) UnmarshalJSON(data []byte) error {
	var all struct {
		lineJSON
		Compact bool `json:"compact"`
	}
	if err := json.Unmarshal(data, &all); err != nil {
		return err
	}
	*e = Element{
		Type: all.Type, Runs: all.Runs, Font: all.Font, WidthScale: all.WidthScale,
		HeightScale: all.HeightScale, Align: all.Align, Compact: all.Compact,
	}
	if e.Type == lineType && e.Runs == nil {
		e.Runs = []Run{}
	}
	return nil
}

// IsLine reports whether the element is printed text.
func (e Element) IsLine() bool { return e.Type == lineType }

// Text is the line without its styling.
func (e Element) Text() string {
	var out strings.Builder
	for _, run := range e.Runs {
		out.WriteString(run.Text)
	}
	return out.String()
}

const (
	lineSpacingDots = 30
	cutDots         = 150
	dotsPerMM       = 180.0 / 25.4

	// MaxLines and MaxMM bound one job.
	MaxLines = 300
	MaxMM    = 2000
)

// Job is one complete print.
type Job struct {
	Elements []Element `json:"elements"`
}

// Lines counts the printed lines.
func (j Job) Lines() int {
	n := 0
	for _, e := range j.Elements {
		if e.IsLine() {
			n++
		}
	}
	return n
}

// EstimatedMM is the rough paper length, including the feed to the cutter.
func (j Job) EstimatedMM() int {
	dots := 0
	for _, e := range j.Elements {
		if e.IsLine() {
			dots += max(lineSpacingDots, e.Font.heightDots()*e.HeightScale)
		} else {
			dots += cutDots
		}
	}
	return int(math.Ceil(float64(dots) / dotsPerMM))
}
