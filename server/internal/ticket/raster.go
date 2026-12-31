package ticket

import (
	"image"
	"image/draw"
	"math"
	"sync"

	"golang.org/x/image/font/gofont/gomono"
	"golang.org/x/image/font/gofont/gomonobold"
	"golang.org/x/image/font/sfnt"
	"golang.org/x/image/math/fixed"
	"golang.org/x/image/vector"
)

// Paper as a picture, for a printer that has no letters of its own. Everything has
// the size in millimetres that a TM-T88V gives it, on 203 dots per inch, not 180.

const (
	// RasterWidth is 72 mm, the printable width of 80 mm paper.
	RasterWidth = 576
	rasterRow   = RasterWidth / 8

	// rasterScale turns TM-T88V dots into dots here.
	rasterScale = 203.0 / 180.0
	// The rest of the width stays empty, half on each side.
	rasterMargin = (RasterWidth - 42*12*rasterScale) / 2

	// A letter's place in its cell, as parts of the cell's height: how large it is
	// drawn, and where it stands. Chosen for capitals as tall as a TM-T88V's.
	emHeight     = 1.0
	baseline     = 0.80
	advancePerEm = 1229.0 / 2048

	// ink is the least coverage, of 255, that blackens a dot. Under half, so that
	// thin strokes stay whole.
	ink = 104

	// cutFeedDots is what the TM-T88V feeds before it moves the paper to its cutter.
	cutFeedDots = 16
)

// Bitmap is a black-and-white picture. A set bit is black, and the leftmost dot is
// the highest bit.
type Bitmap struct {
	rows []byte
}

// Height is the number of rows.
func (b *Bitmap) Height() int { return len(b.rows) / rasterRow }

// Row is one row of dots, eight to a byte.
func (b *Bitmap) Row(y int) []byte { return b.rows[y*rasterRow : (y+1)*rasterRow] }

// Black reports whether a dot is black. Outside the picture none is.
func (b *Bitmap) Black(x, y int) bool {
	return x >= 0 && x < RasterWidth && y >= 0 && y < b.Height() && b.Row(y)[x/8]&(0x80>>(x%8)) != 0
}

func (b *Bitmap) set(x, y int, black bool) {
	if x < 0 || x >= RasterWidth || y < 0 || y >= b.Height() {
		return
	}
	if bit := byte(0x80 >> (x % 8)); black {
		b.Row(y)[x/8] |= bit
	} else {
		b.Row(y)[x/8] &^= bit
	}
}

func (f Font) widthDots() int {
	if f == FontB {
		return 9
	}
	return 12
}

// Raster draws a job: one picture for each piece of paper that is cut off.
func Raster(job Job) []*Bitmap {
	var pages []*Bitmap
	var lines []Element
	finish := func(feed float64) {
		pages = append(pages, drawPage(lines, feed))
		lines = nil
	}
	for _, e := range job.Elements {
		switch {
		case e.IsLine():
			lines = append(lines, e)
		case e.Compact:
			finish(cutFeedDots)
		default:
			finish(lineSpacingDots + cutFeedDots)
		}
	}
	if len(lines) > 0 {
		finish(0)
	}
	return pages
}

func drawPage(lines []Element, feed float64) *Bitmap {
	height := feed
	for _, e := range lines {
		height += e.advanceDots()
	}
	page := &Bitmap{rows: make([]byte, rasterRow*int(math.Ceil(height*rasterScale)))}
	// White on black first, so that no box covers part of a letter beside it.
	for _, boxes := range []bool{true, false} {
		top := 0.0
		for _, e := range lines {
			page.line(e, top*rasterScale, boxes)
			top += e.advanceDots()
		}
	}
	return page
}

func (e Element) advanceDots() float64 {
	return float64(max(lineSpacingDots, e.Font.heightDots()*e.HeightScale))
}

// line draws the black boxes of a line, or else its letters.
func (b *Bitmap) line(e Element, top float64, boxes bool) {
	cell := float64(e.Font.widthDots()*e.WidthScale) * rasterScale
	high := float64(e.Font.heightDots()*e.HeightScale) * rasterScale
	columns := 0
	for _, run := range e.Runs {
		columns += len([]rune(run.Text))
	}
	left := rasterMargin
	if e.Align == Center {
		left = (RasterWidth - float64(columns)*cell) / 2
	}
	for _, run := range e.Runs {
		for _, r := range run.Text {
			switch {
			case !boxes:
				b.letter(r, run.Bold, !run.Inverse, left, top, cell, high)
			case run.Inverse:
				for y := round(top); y < round(top+high); y++ {
					for x := round(left); x < round(left+cell); x++ {
						b.set(x, y, true)
					}
				}
			}
			left += cell
		}
	}
}

func round(v float64) int { return int(math.Floor(v + 0.5)) }

// letter draws one character in the cell at left and top.
func (b *Bitmap) letter(r rune, bold, black bool, left, top, cell, high float64) {
	face := typefaces().regular
	if bold {
		face = typefaces().bold
	}
	var buffer sfnt.Buffer
	index, err := face.GlyphIndex(&buffer, r)
	if err != nil || index == 0 {
		return
	}
	const units = 2048
	segments, err := face.LoadGlyph(&buffer, index, fixed.I(units), nil)
	if err != nil || len(segments) == 0 {
		return
	}
	// A little room around the cell.
	x0, y0 := math.Floor(left)-2, math.Floor(top)-2
	width, height := int(cell)+6, int(high)+6
	scaleX, scaleY := cell/advancePerEm/units, high*emHeight/units
	// Accented capitals are pressed together to stay in their own line.
	extent := segments.Bounds()
	rise := squeeze(-float64(extent.Min.Y)/64*scaleY, high*baseline)
	drop := squeeze(float64(extent.Max.Y)/64*scaleY, high*(1-baseline))
	at := func(p fixed.Point26_6) (float32, float32) {
		y := float64(p.Y) / 64 * scaleY
		if y < 0 {
			y *= rise
		} else {
			y *= drop
		}
		return float32(left - x0 + float64(p.X)/64*scaleX), float32(top - y0 + high*baseline + y)
	}
	pen := vector.NewRasterizer(width, height)
	pen.DrawOp = draw.Src
	for _, s := range segments {
		ax, ay := at(s.Args[0])
		switch s.Op {
		case sfnt.SegmentOpMoveTo:
			pen.MoveTo(ax, ay)
		case sfnt.SegmentOpLineTo:
			pen.LineTo(ax, ay)
		case sfnt.SegmentOpQuadTo:
			bx, by := at(s.Args[1])
			pen.QuadTo(ax, ay, bx, by)
		case sfnt.SegmentOpCubeTo:
			bx, by := at(s.Args[1])
			cx, cy := at(s.Args[2])
			pen.CubeTo(ax, ay, bx, by, cx, cy)
		}
	}
	shape := image.NewAlpha(image.Rect(0, 0, width, height))
	pen.Draw(shape, shape.Bounds(), image.Opaque, image.Point{})
	for y := range height {
		for x := range width {
			if shape.Pix[y*shape.Stride+x] >= ink {
				b.set(int(x0)+x, int(y0)+y, black)
			}
		}
	}
}

// squeeze is the factor that brings a length down to the room for it.
func squeeze(length, room float64) float64 {
	if length <= room {
		return 1
	}
	return room / length
}

type faces struct{ regular, bold *sfnt.Font }

// typefaces are read once. They are part of the program, so they can't be broken.
var typefaces = sync.OnceValue(func() faces {
	read := func(data []byte) *sfnt.Font {
		f, err := sfnt.Parse(data)
		if err != nil {
			panic(err)
		}
		return f
	}
	return faces{read(gomono.TTF), read(gomonobold.TTF)}
})
