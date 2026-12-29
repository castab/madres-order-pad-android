package ticket

import (
	"fmt"
	"strings"
	"time"
	"unicode/utf8"

	"orderpad/internal/order"
)

const (
	shop           = "MADRES TACO SHOP"
	reprintWarning = "Check for the first copy before building"
	pickupLine     = "Keep this slip to pick up your order"
	allToppings    = "con todo"
	testBanner     = "TEST — DO NOT PREPARE"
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
func CodeSlip(code string) Job {
	var w writer
	w.line("ORDER PAD SIGN-IN CODE", style{bold: true, align: Center})
	w.blank()
	w.line(code, style{bold: true, width: 2, height: 2, align: Center})
	w.blank()
	w.line("On the tablet: Join a station. Pick this station or type", style{font: FontB, align: Center})
	w.line("its address, then type this code.", style{font: FontB, align: Center})
	w.blank()
	w.line("Works once, on one tablet, within 5 minutes.", style{font: FontB, align: Center})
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
	w.split(shop, LocalTime(t.CreatedAtMillis, t.UTCOffsetSeconds), style{font: FontB, bold: true})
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

// prepTicket is what the kitchen builds from. In the order itself, white on black
// only ever means a topping is left off, so a ticket with none is all con todo.
func (w *writer) prepTicket(t order.Ticket, reprint bool) {
	if reprint {
		w.inverseBanner("REPRINT", FontA, 2, 2)
		w.inverseBanner(reprintWarning, FontB, 1, 1)
		w.blank()
	}
	multi := len(t.Plates) > 1
	total := tacos(order.TotalTacos(t.Plates))
	if multi {
		total += " · " + plateCount(len(t.Plates))
	}
	w.split(total, LocalTime(t.CreatedAtMillis, t.UTCOffsetSeconds), style{bold: true})
	w.who(t)
	if multi || order.TotalLines(t.Plates) > len(order.TacosByProtein(t.Plates)) {
		w.cookTotals(t.Plates)
	}
	for i, plate := range t.Plates {
		if i > 0 {
			w.blank()
		}
		w.rule('=', true)
		if multi {
			w.split(fmt.Sprintf("PLATE %d OF %d", i+1, len(t.Plates)), tacos(plate.TacoCount()), style{bold: true, height: 2})
			w.rule('-', false)
		}
		w.plateBody(plate)
	}
	w.rule('=', true)
	// The number and count again, so a ticket cut short is noticed.
	w.line("END OF #"+t.Reference()+" · "+total, style{bold: true, align: Center})
	w.line("Ticket ID: "+t.ID, style{font: FontB, align: Center})
	w.cut(false)
}

// who is the order number and name. A name is as large as fits on one row, but one
// that would fill more than two turns narrow, so it can't outweigh the order.
func (w *writer) who(t order.Ticket) {
	reference := "#" + t.Reference()
	name := printableName(t.CustomerName)
	if both := reference + " " + name; name != "" && utf8.RuneCountInString(both) <= FontA.Columns()/3 {
		w.line(both, style{bold: true, width: 3, height: 3})
		return
	}
	scale := min(max(FontA.Columns()/utf8.RuneCountInString(reference), 1), 3)
	w.line(reference, style{bold: true, width: scale, height: scale})
	switch {
	case name == "":
	case utf8.RuneCountInString(name) <= FontA.Columns()/3:
		w.line(name, style{bold: true, width: 3, height: 3})
	case len(Wrap(name, FontA.Columns()/2)) <= 2:
		w.line(name, style{bold: true, width: 2, height: 2})
	default:
		w.line(name, style{bold: true, height: 2})
	}
}

// cookTotals is everything to cook for the order, sides included. Its narrow type
// keeps it from looking like tacos to build.
func (w *writer) cookTotals(plates []order.Plate) {
	var proteins, names, sides []string
	for _, c := range order.TacosByProtein(plates) {
		proteins = append(proteins, fmt.Sprintf("%d %s", c.Count, order.Upper(c.Protein)))
	}
	platesWith := map[string]int{}
	for _, plate := range plates {
		for _, side := range plate.Sides {
			if platesWith[side] == 0 {
				names = append(names, side)
			}
			platesWith[side]++
		}
	}
	for _, name := range names {
		sides = append(sides, fmt.Sprintf("%d %s", platesWith[name], order.Upper(name)))
	}
	w.rule('-', false)
	w.packed("COOK  ", proteins, style{bold: true, height: 2})
	if len(sides) > 0 {
		w.packed("    + ", sides, style{bold: true, height: 2})
	}
}

func (w *writer) plateBody(plate order.Plate) {
	for i, taco := range plate.Lines {
		// Rows of "con todo" sit together; anything with a change stands apart.
		if i > 0 && len(taco.Without)+len(plate.Lines[i-1].Without) > 0 {
			w.blank()
		}
		w.tacoLine(taco)
	}
	if len(plate.Sides) > 0 {
		w.blank()
	}
	for _, side := range plate.Sides {
		w.item(" + ", order.Upper(side), "")
	}
}

// tacoLine is how many of what, then a black tag for each topping to leave off.
func (w *writer) tacoLine(taco order.TacoLine) {
	quantity := fmt.Sprintf("%2d ", taco.Quantity)
	protein := order.Upper(taco.Protein)
	without := order.CanonicalToppings(taco.Without)
	switch len(without) {
	case 0:
		w.item(quantity, protein, allToppings)
	case len(order.AllToppings):
		w.item(quantity, protein, "")
		w.tag("PLAIN")
		// "Plain" alone could be taken for "regular".
		w.hanging("      ", strings.ToLower(strings.Join(leaveOff(without), ", ")), style{})
	default:
		w.item(quantity, protein, "")
		for _, topping := range leaveOff(without) {
			w.tag(topping)
		}
	}
}

func leaveOff(without []order.Topping) []string {
	out := make([]string, len(without))
	for i, topping := range without {
		out[i] = "NO " + string(topping)
	}
	return out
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

// packed joins items across rows without parting a count from its name.
func (w *writer) packed(prefix string, items []string, s style) {
	s = s.filled()
	const separator = " · "
	columns := s.font.Columns()/s.width - len(prefix)
	row := ""
	flush := func() {
		w.hanging(prefix, row, s)
		prefix = strings.Repeat(" ", len(prefix))
	}
	for _, item := range items {
		item = Sanitize(item)
		switch {
		case row == "":
			row = item
		case utf8.RuneCountInString(row+separator+item) <= columns:
			row += separator + item
		default:
			flush()
			row = item
		}
	}
	flush()
}

var large = style{width: 2, height: 2}

// item is a large lead and name, with a lighter note beside it, or below when
// there is no room.
func (w *writer) item(lead, name, note string) {
	columns := FontA.Columns() / large.width
	indent := strings.Repeat(" ", len(lead))
	rows := Wrap(Sanitize(name), columns-len(lead))
	if len(rows) == 0 {
		rows = []string{"?"} // Never lose the quantity to a name that can't print.
	}
	for i, row := range rows {
		if i > 0 {
			lead = indent
		}
		runs := []Run{{Text: lead + row, Bold: true}}
		if i == len(rows)-1 && note != "" && utf8.RuneCountInString(lead+row+" "+note) <= columns {
			runs = append(runs, Run{Text: " " + note})
			note = ""
		}
		w.add(large, runs...)
	}
	if note != "" {
		w.add(large, Run{Text: indent + note})
	}
}

// tag is white on black under an item's name: something to leave off.
func (w *writer) tag(value string) {
	w.add(large, Run{Text: "   "}, Run{Text: " " + value + " ", Bold: true, Inverse: true})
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
func (w *writer) split(left, right string, s style) {
	s = s.filled()
	gap := s.font.Columns()/s.width - utf8.RuneCountInString(left) - utf8.RuneCountInString(right)
	if gap >= 1 {
		w.add(s, Run{Text: left + strings.Repeat(" ", gap) + right, Bold: s.bold})
		return
	}
	w.line(left, s)
	w.line(right, s)
}
