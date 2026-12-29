package ticket_test

import (
	"bytes"
	"fmt"
	"image"
	"image/color"
	"image/png"
	"os"
	"path/filepath"
	"testing"

	"orderpad/internal/order"
	"orderpad/internal/ticket"
	"orderpad/internal/ticket/startest"
)

type drawn struct {
	name string
	job  ticket.Job
}

func goldenJobs(t *testing.T) []drawn {
	t.Helper()
	var fixtures struct {
		Orders []struct {
			Name         string       `json:"name"`
			Ticket       order.Ticket `json:"ticket"`
			Reprint      bool         `json:"reprint"`
			CustomerCopy bool         `json:"customerCopy"`
		} `json:"orders"`
	}
	load(t, "tickets.json", &fixtures)
	jobs := []drawn{
		{"test slip", ticket.TestSlip(1_797_805_500_000, -6*3600)},
		{"code slip", ticket.CodeSlip("ABCDE-FGHJK")},
	}
	for _, o := range fixtures.Orders {
		jobs = append(jobs, drawn{o.Name, ticket.Order(o.Ticket, o.Reprint, o.CustomerCopy)})
	}
	return jobs
}

// The printer must see exactly the pictures that were drawn, each with its cut.
func TestStarReceivesThePictures(t *testing.T) {
	for _, c := range goldenJobs(t) {
		t.Run(c.name, func(t *testing.T) {
			var printer startest.Printer
			printer.Receive(ticket.Star(c.job))
			if printer.Problem != "" {
				t.Fatal(printer.Problem)
			}
			if printer.Count != 1 {
				t.Errorf("%d marks, want 1", printer.Count)
			}
			pages := ticket.Raster(c.job)
			if len(printer.Pages) != len(pages) {
				t.Fatalf("%d pieces of paper, want %d", len(printer.Pages), len(pages))
			}
			for i, page := range pages {
				got := printer.Pages[i]
				if len(got) != page.Height() {
					t.Fatalf("piece %d has %d rows, want %d", i, len(got), page.Height())
				}
				for y, row := range got {
					if !bytes.Equal(row[:], page.Row(y)) {
						t.Fatalf("piece %d differs in row %d", i, y)
					}
				}
			}
			// For a look at them: set the variable to a folder.
			if dir := os.Getenv("ORDERPAD_PICTURES"); dir != "" {
				for i, page := range pages {
					save(t, filepath.Join(dir, fmt.Sprintf("%s-%d.png", c.name, i+1)), page)
				}
			}
		})
	}
}

func save(t *testing.T, path string, page *ticket.Bitmap) {
	t.Helper()
	picture := image.NewGray(image.Rect(0, 0, ticket.RasterWidth, page.Height()))
	for y := range page.Height() {
		for x := range ticket.RasterWidth {
			if !page.Black(x, y) {
				picture.SetGray(x, y, color.Gray{Y: 255})
			}
		}
	}
	file, err := os.Create(path)
	if err != nil {
		t.Fatal(err)
	}
	defer file.Close()
	if err := png.Encode(file, picture); err != nil {
		t.Fatal(err)
	}
}

func inked(page *ticket.Bitmap) (left, right, dots int) {
	left, right = ticket.RasterWidth, -1
	for y := range page.Height() {
		for x := range ticket.RasterWidth {
			if page.Black(x, y) {
				left, right, dots = min(left, x), max(right, x), dots+1
			}
		}
	}
	return
}

func oneLine(font ticket.Font, scale int, runs ...ticket.Run) *ticket.Bitmap {
	return ticket.Raster(ticket.Job{Elements: []ticket.Element{
		{Type: "line", Font: font, WidthScale: scale, HeightScale: scale, Align: ticket.Left, Runs: runs},
	}})[0]
}

// A letter the font lacks would leave a hole in a name without anyone noticing.
func TestEveryPrintableCharacterIsDrawn(t *testing.T) {
	for r := rune(0x21); r < 0x2200; r++ {
		if r == 0xAD || ticket.Sanitize(string(r)) != string(r) {
			continue
		}
		for _, bold := range []bool{false, true} {
			if _, _, dots := inked(oneLine(ticket.FontB, 1, ticket.Run{Text: string(r), Bold: bold})); dots == 0 {
				t.Errorf("%q (%U), bold %v, is blank", r, r, bold)
			}
		}
	}
}

func TestAFullLineFitsThePaper(t *testing.T) {
	for _, font := range []ticket.Font{ticket.FontA, ticket.FontB} {
		text := string(bytes.Repeat([]byte("W"), font.Columns()))
		left, right, _ := inked(oneLine(font, 1, ticket.Run{Text: text, Inverse: true}))
		if left < 1 || right > ticket.RasterWidth-2 || right-left < 560 {
			t.Errorf("font %s runs from %d to %d", font, left, right)
		}
	}
}

func TestWhiteOnBlackKeepsItsLetters(t *testing.T) {
	_, _, box := inked(oneLine(ticket.FontA, 2, ticket.Run{Text: "    ", Inverse: true}))
	_, _, tag := inked(oneLine(ticket.FontA, 2, ticket.Run{Text: "MILD", Inverse: true}))
	if tag >= box || tag < box/2 {
		t.Errorf("%d black dots with letters, %d without", tag, box)
	}
}

// Tall letters must not run into the line above, nor tails into the one below.
func TestLettersStayInTheirLine(t *testing.T) {
	for r := rune(0x21); r < 0x2200; r++ {
		if r == 0xAD || ticket.Sanitize(string(r)) != string(r) {
			continue
		}
		page := ticket.Raster(ticket.Job{Elements: []ticket.Element{
			{Type: "line", WidthScale: 1, HeightScale: 1, Font: ticket.FontA, Align: ticket.Left},
			{Type: "line", WidthScale: 2, HeightScale: 2, Font: ticket.FontA, Align: ticket.Left,
				Runs: []ticket.Run{{Text: string(r), Bold: true}}},
			{Type: "line", WidthScale: 1, HeightScale: 1, Font: ticket.FontA, Align: ticket.Left},
		}})[0]
		for y := range page.Height() {
			if (y < 33 || y > 89) && !bytes.Equal(page.Row(y), make([]byte, 72)) {
				t.Errorf("%q reaches row %d", r, y)
				break
			}
		}
	}
}

func TestStarStatus(t *testing.T) {
	for name, c := range map[string]struct {
		reply []byte
		want  ticket.HardwareStatus
		count int
	}{
		"ready":       {[]byte{0x23, 0x06, 0, 0, 0, 0, 0, 0, 0}, ticket.HardwareStatus{Online: true}, 0},
		"cover open":  {[]byte{0x23, 0x06, 0x28, 0, 0, 0, 0, 0x04, 0}, ticket.HardwareStatus{CoverOpen: true}, 2},
		"out":         {[]byte{0x23, 0x06, 0x08, 0, 0, 0x08, 0, 0x04, 0}, ticket.HardwareStatus{PaperOut: true}, 2},
		"cutter":      {[]byte{0x23, 0x06, 0x08, 0x08, 0, 0, 0, 0, 0}, ticket.HardwareStatus{Error: true}, 0},
		"counted 24":  {[]byte{0x23, 0x06, 0x02, 0, 0, 0, 0, 0x60, 0}, ticket.HardwareStatus{Online: true}, 24},
		"longer":      {[]byte{0x27, 0x06, 0, 0, 0, 0, 0, 0x02, 0, 0, 0}, ticket.HardwareStatus{Online: true}, 1},
		"after rest":  {[]byte{0x02, 0, 0x23, 0x06, 0, 0, 0, 0, 0, 0x02, 0}, ticket.HardwareStatus{Online: true}, 1},
		"after start": {[]byte{0x23, 0x06, 0, 0x23, 0x06, 0, 0, 0, 0, 0, 0x02, 0}, ticket.HardwareStatus{Online: true}, 1},
		"last of two": {[]byte{0x23, 0x06, 0x28, 0, 0, 0, 0, 0, 0, 0x23, 0x06, 0, 0, 0, 0, 0, 0x02, 0}, ticket.HardwareStatus{Online: true}, 1},
	} {
		status, count := ticket.ParseStarStatus(c.reply)
		c.want.LowUnknown = true
		if status == nil || *status != c.want || count != c.count {
			t.Errorf("%s: got %+v, count %d", name, status, count)
		}
	}
	for _, reply := range [][]byte{nil, {0x23, 0x06, 0, 0, 0}, {0x12, 0x12, 0x12}, bytes.Repeat([]byte{0xFF}, 20), make([]byte, 20)} {
		if status, _ := ticket.ParseStarStatus(reply); status != nil {
			t.Errorf("% X was taken for a status: %+v", reply, status)
		}
	}
}
