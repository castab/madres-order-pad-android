package ticket

import (
	"fmt"
	"strings"
	"time"
	"unicode/utf8"

	"orderpad/internal/order"
)

const (
	shop            = "MADRES TACO SHOP"
	reprintWarning  = "Check for the first copy before building"
	pickupLine      = "Keep this slip to pick up your order"
	defaultToppings = "CON TODO"
	noSides         = "NO SIDES"
	testBanner      = "TEST — DO NOT PREPARE"
)

// LocalTime is the time on the tablet's clock, e.g. "THU 12/23 3:05 PM".
func LocalTime(millis int64, utcOffsetSeconds int) string {
	zone := time.FixedZone("", utcOffsetSeconds)
	return strings.ToUpper(time.UnixMilli(millis).In(zone).Format("Mon 01/02 3:04 PM"))
}

// Order is the whole job for a ticket: the optional pickup slip first, then the
// prep ticket.
func Order(t order.Ticket, reprint, customerCopy bool) Job {
	var w writer
	if customerCopy {
		w.customerSlip(t)
	}
	w.prepTicket(t, reprint)
	return w.job()
}

// RequirePrintable refuses a ticket whose longest form would exceed the paper
// limits. Cooking instructions are never truncated.
func RequirePrintable(t order.Ticket) error {
	worst := Order(t, true, true)
	if worst.Lines() > MaxLines {
		return order.Refuse("Ticket exceeds the %d-line length limit. Remove a taco line or plate before printing.", MaxLines)
	}
	if worst.EstimatedMM() > MaxMM {
		return order.Refuse("Ticket exceeds the %d mm receipt length limit. Remove a taco line or plate before printing.", MaxMM)
	}
	return nil
}

// TestSlip is a clearly marked slip that is not an order.
func TestSlip(millis int64, utcOffsetSeconds int) Job {
	var w writer
	w.inverseBanner(testBanner, FontA, 1, 2)
	w.line("PRINTER CHECK - NOT AN ORDER", style{bold: true, align: Center})
	w.line(LocalTime(millis, utcOffsetSeconds), style{align: Center})
	w.rule('-', false)
	w.line("Accents: José Muñoz Peña ¿Qué? ¡Sí!", style{})
	w.line("Font A, 42 columns:", style{})
	w.line("123456789012345678901234567890123456789012", style{})
	w.line("Font B, 56 columns:", style{font: FontB})
	w.line("12345678901234567890123456789012345678901234567890123456", style{font: FontB})
	w.line("2 ASADA", style{bold: true, width: 2, height: 2})
	w.line("NO ONION", style{bold: true, height: 2})
	w.rule('=', false)
	w.inverseBanner(testBanner, FontA, 1, 1)
	w.cut(false)
	return w.job()
}

// CodeSlip prints a one-time sign-in code and the station check the tablet
// verifies before it sends the code.
func CodeSlip(code, stationCheck string) Job {
	var w writer
	w.line("ORDER PAD SIGN-IN CODE", style{bold: true, align: Center})
	w.blank()
	w.line(code, style{bold: true, width: 2, height: 2, align: Center})
	w.blank()
	w.line("Station check", style{align: Center})
	w.line(stationCheck, style{bold: true, height: 2, align: Center})
	w.blank()
	w.line("Works once, on one tablet, within 1 hour.", style{font: FontB, align: Center})
	w.line("Keep this slip private, then throw it away.", style{font: FontB, align: Center})
	w.cut(false)
	return w.job()
}

func tacos(n int) string {
	if n == 1 {
		return "1 TACO"
	}
	return fmt.Sprintf("%d TACOS", n)
}

func plateCount(n int) string {
	if n == 1 {
		return "1 PLATE"
	}
	return fmt.Sprintf("%d PLATES", n)
}

// printableName is the customer name as it prints, or "" when nothing shows.
func printableName(name *string) string {
	if name == nil {
		return ""
	}
	printed := order.Upper(Sanitize(*name))
	if order.Trim(printed) == "" {
		return ""
	}
	return printed
}

// Who and which order, never the build.
func (w *writer) customerSlip(t order.Ticket) {
	w.split(shop, LocalTime(t.CreatedAtMillis, t.UTCOffsetSeconds), FontB, true)
	reference := "#" + t.Reference()
	name := printableName(t.CustomerName)
	combined := reference
	if name != "" {
		combined = reference + " " + name
	}
	big := style{bold: true, width: 2, height: 2, align: Center}
	if utf8.RuneCountInString(combined) <= FontA.Columns()/2 {
		w.line(combined, big)
	} else {
		w.line(reference, big)
		if name != "" {
			w.line(name, style{bold: true, height: 2, align: Center})
		}
	}
	summary := tacos(order.TotalTacos(t.Plates))
	if len(t.Plates) > 1 {
		summary += " · " + plateCount(len(t.Plates))
	}
	w.line(summary, style{bold: true, align: Center})
	w.line(pickupLine, style{font: FontB, align: Center})
	w.cut(true)
}

func (w *writer) prepTicket(t order.Ticket, reprint bool) {
	if reprint {
		w.inverseBanner("REPRINT", FontA, 2, 2)
		w.inverseBanner(reprintWarning, FontB, 1, 1)
		w.blank()
	}
	w.split("PREP TICKET", LocalTime(t.CreatedAtMillis, t.UTCOffsetSeconds), FontA, true)

	reference := "#" + t.Reference()
	scale := min(max(FontA.Columns()/utf8.RuneCountInString(reference), 1), 3)
	w.line(reference, style{bold: true, width: scale, height: scale})
	if t.CustomerName != nil {
		if name := printableName(t.CustomerName); name != "" {
			w.line(name, style{bold: true, width: 2, height: 2})
		}
	}

	multi := len(t.Plates) > 1
	total := tacos(order.TotalTacos(t.Plates))
	w.rule('-', true)
	if multi {
		total += " | " + plateCount(len(t.Plates))
	}
	w.line(total, style{bold: true, height: 2})
	w.rule('-', true)
	var counts []string
	for _, c := range order.TacosByProtein(t.Plates) {
		counts = append(counts, fmt.Sprintf("%d %s", c.Count, order.Upper(c.Protein)))
	}
	w.line(strings.Join(counts, " · "), style{bold: true})
	w.rule('=', true)

	for i, plate := range t.Plates {
		if multi {
			banner := fmt.Sprintf("PLATE %d OF %d · %s", i+1, len(t.Plates), tacos(plate.TacoCount()))
			w.inverseBanner(banner, FontA, 1, 1)
		}
		w.plateBody(plate)
		if i == len(t.Plates)-1 {
			w.rule('=', true)
		} else {
			w.line(strings.TrimSpace(strings.Repeat("- ", 21)), style{})
		}
	}

	w.line("END OF TICKET", style{bold: true, align: Center})
	w.line("Ticket ID: "+t.ID, style{font: FontB, align: Center})
	w.cut(false)
}

func (w *writer) plateBody(plate order.Plate) {
	if len(plate.Sides) == 0 {
		w.line(noSides, style{})
	} else {
		sides := make([]string, len(plate.Sides))
		for i, side := range plate.Sides {
			sides[i] = order.Upper(side)
		}
		w.hanging("SIDES: ", strings.Join(sides, " + "), style{bold: true})
	}
	w.rule('-', false)
	for _, taco := range plate.Lines {
		w.quantityLine(taco.Quantity, order.Upper(taco.Protein))
		note := strings.ToUpper(order.ToppingNote(taco.Without))
		if note == "" {
			w.hanging("        ", defaultToppings, style{font: FontB})
		} else {
			// Exceptions print bold and double-height so they stand out on the grill.
			w.hanging("      ", note, style{bold: true, height: 2})
		}
		w.blank()
	}
}

// style describes a line; zero values mean font A, normal size, left aligned.
type style struct {
	font   Font
	bold   bool
	width  int
	height int
	align  Align
}

func (s style) filled() style {
	if s.font == "" {
		s.font = FontA
	}
	if s.width == 0 {
		s.width = 1
	}
	if s.height == 0 {
		s.height = 1
	}
	if s.align == "" {
		s.align = Left
	}
	return s
}

// writer collects printable lines, wrapping each to the columns its size allows.
type writer struct{ elements []Element }

func (w *writer) job() Job { return Job{Elements: w.elements} }

func (w *writer) add(s style, runs ...Run) {
	s = s.filled()
	if runs == nil {
		runs = []Run{}
	}
	w.elements = append(w.elements, Element{
		Type: lineType, Runs: runs, Font: s.font, WidthScale: s.width, HeightScale: s.height, Align: s.align,
	})
}

func (w *writer) blank() { w.add(style{}) }

func (w *writer) cut(compact bool) {
	w.elements = append(w.elements, Element{Type: cutType, Compact: compact})
}

func (w *writer) rule(char rune, bold bool) {
	w.add(style{}, Run{Text: strings.Repeat(string(char), FontA.Columns()), Bold: bold})
}

func (w *writer) line(value string, s style) {
	s = s.filled()
	for _, row := range Wrap(Sanitize(value), s.font.Columns()/s.width) {
		w.add(s, Run{Text: row, Bold: s.bold})
	}
}

// hanging wraps value beside prefix, with later rows indented under it.
func (w *writer) hanging(prefix, value string, s style) {
	s = s.filled()
	for i, row := range Wrap(Sanitize(value), s.font.Columns()-len(prefix)) {
		lead := prefix
		if i > 0 {
			lead = strings.Repeat(" ", len(prefix))
		}
		w.add(s, Run{Text: lead + row, Bold: s.bold})
	}
}

// quantityLine is an inverse quantity tag followed by a large protein name.
func (w *writer) quantityLine(quantity int, protein string) {
	tag := fmt.Sprintf(" %d ", quantity)
	columns := FontA.Columns() / 2
	large := style{width: 2, height: 2}
	for i, row := range Wrap(Sanitize(protein), columns-len(tag)-1) {
		if i == 0 {
			w.add(large, Run{Text: tag, Bold: true, Inverse: true}, Run{Text: " " + row, Bold: true})
		} else {
			w.add(large, Run{Text: strings.Repeat(" ", len(tag)+1) + row, Bold: true})
		}
	}
}

// inverseBanner is a full-width white-on-black band.
func (w *writer) inverseBanner(value string, font Font, width, height int) {
	columns := font.Columns() / width
	for _, row := range Wrap(Sanitize(value), columns) {
		space := columns - utf8.RuneCountInString(row)
		padded := strings.Repeat(" ", space/2) + row + strings.Repeat(" ", space-space/2)
		w.add(style{font: font, width: width, height: height, align: Center}, Run{Text: padded, Bold: true, Inverse: true})
	}
}

// split puts left and right on one row when they fit, else on their own rows.
func (w *writer) split(left, right string, font Font, bold bool) {
	gap := font.Columns() - utf8.RuneCountInString(left) - utf8.RuneCountInString(right)
	if gap >= 1 {
		w.add(style{font: font}, Run{Text: left + strings.Repeat(" ", gap) + right, Bold: bold})
		return
	}
	w.line(left, style{font: font, bold: bold})
	w.line(right, style{font: font, bold: bold})
}
