package ticket_test

import (
	"fmt"
	"slices"
	"strings"
	"testing"
	"unicode/utf8"

	"orderpad/internal/order"
	"orderpad/internal/ticket"
)

const (
	cilantro = order.Cilantro
	cabbage  = order.Cabbage
	onion    = order.Onion
)

func line(quantity int, protein string, without ...order.Topping) order.TacoLine {
	return order.TacoLine{Quantity: quantity, Protein: protein, Without: without}
}

func plate(sides []string, lines ...order.TacoLine) order.Plate {
	return order.Plate{Lines: lines, Sides: sides}
}

// rows is the kitchen ticket as text, with white on black in [brackets].
func rows(t *testing.T, plates ...order.Plate) []string {
	t.Helper()
	job := ticket.Order(order.Ticket{ID: "test", Number: 7, Plates: plates}, false, false)
	var out []string
	for _, e := range job.Elements {
		if !e.IsLine() {
			continue
		}
		if utf8.RuneCountInString(e.Text())*e.WidthScale > e.Font.Columns() {
			t.Errorf("too wide for the paper: %q", e.Text())
		}
		var row strings.Builder
		for _, run := range e.Runs {
			if run.Inverse {
				row.WriteString("[" + strings.TrimSpace(run.Text) + "]")
			} else {
				row.WriteString(run.Text)
			}
		}
		out = append(out, strings.TrimSpace(row.String()))
	}
	return out
}

func expectInOrder(t *testing.T, got []string, want ...string) {
	t.Helper()
	at := 0
	for _, w := range want {
		i := slices.Index(got[at:], w)
		if i < 0 {
			t.Fatalf("missing %q after row %d:\n%s", w, at, strings.Join(got, "\n"))
		}
		at += i + 1
	}
}

func TestOnlyToppingsLeftOffAreWhiteOnBlack(t *testing.T) {
	got := rows(t,
		plate([]string{"Grilled onions"}, line(2, "Asada"), line(1, "Asada", cilantro, onion)),
		plate(nil, line(3, "Chicken")))
	expectInOrder(t, got, "2 ASADA con todo", "1 ASADA", "[NO CILANTRO]", "[NO ONION]", "+ GRILLED ONIONS", "3 CHICKEN con todo")
	black := 0
	for _, row := range got {
		black += strings.Count(row, "[")
	}
	if black != 2 {
		t.Errorf("%d white-on-black tags, want 2:\n%s", black, strings.Join(got, "\n"))
	}
}

func TestPlainIsSpelledOut(t *testing.T) {
	got := rows(t, plate(nil, line(2, "Chicken", cilantro, cabbage, onion)))
	expectInOrder(t, got, "2 CHICKEN", "[PLAIN]", "no cilantro, no cabbage, no onion")
}

func TestCookTotalsCountSidesAndKeepCountsWithNames(t *testing.T) {
	onions, both := []string{"Grilled onions"}, []string{"Grilled onions", "Grilled peppers"}
	got := rows(t,
		plate(both, line(2, "Asada"), line(1, "Asada", onion), line(1, "Chorizo")),
		plate(onions, line(3, "Adobada")),
		plate(nil, line(2, "Chicken")))
	expectInOrder(t, got, "COOK  3 ASADA · 1 CHORIZO · 3 ADOBADA", "2 CHICKEN", "+ 2 GRILLED ONIONS · 1 GRILLED PEPPERS")
}

func TestCookTotalsAppearOnlyWhenTheyAddSomething(t *testing.T) {
	cooks := func(plates ...order.Plate) bool {
		return slices.ContainsFunc(rows(t, plates...), func(r string) bool { return strings.HasPrefix(r, "COOK") })
	}
	if cooks(plate([]string{"Grilled onions"}, line(3, "Asada"), line(1, "Chicken", onion))) {
		t.Error("one plate with each protein once repeats itself in totals")
	}
	if !cooks(plate(nil, line(2, "Asada"), line(1, "Asada", onion))) {
		t.Error("a protein on two rows has no total")
	}
	if !cooks(plate(nil, line(1, "Asada")), plate(nil, line(1, "Chicken"))) {
		t.Error("two plates have no total")
	}
}

func TestLongNamesKeepQuantityAndConTodo(t *testing.T) {
	expectInOrder(t, rows(t, plate(nil, line(12, "Slow roasted barbacoa"))), "12 SLOW ROASTED", "BARBACOA con todo")
	expectInOrder(t, rows(t, plate(nil, line(12, "Barbacoa de res"))), "12 BARBACOA DE RES", "con todo")
	// A name of only invisible characters still shows how many.
	expectInOrder(t, rows(t, plate(nil, line(4, "\u200b"))), "4 ? con todo")
}

func TestCustomerNameSizes(t *testing.T) {
	type row struct {
		text          string
		width, height int
	}
	for name, want := range map[string][]row{
		"Marisol":                  {{"#0007 MARISOL", 3, 3}},
		"Marisola":                 {{"#0007 MARISOLA", 3, 3}},
		"Christopher":              {{"#0007", 3, 3}, {"CHRISTOPHER", 3, 3}},
		"Maria Fernanda":           {{"#0007", 3, 3}, {"MARIA FERNANDA", 3, 3}},
		"Maria Fernandez":          {{"#0007", 3, 3}, {"MARIA FERNANDEZ", 2, 2}},
		"Maria Fernanda Gutierrez": {{"#0007", 3, 3}, {"MARIA FERNANDA", 2, 2}, {"GUTIERREZ", 2, 2}},
		"Maria Fernanda Gutierrez de la Torre, two orders, picking up for the soccer team": {
			{"#0007", 3, 3}, {"MARIA FERNANDA GUTIERREZ DE LA TORRE, TWO", 1, 2}, {"ORDERS, PICKING UP FOR THE SOCCER TEAM", 1, 2}},
	} {
		job := ticket.Order(order.Ticket{ID: "test", Number: 7, CustomerName: &name, Plates: []order.Plate{plate(nil, line(1, "Asada"))}}, false, false)
		var got []row
		// The rows between the count and time, and the rule above the order.
		for _, e := range job.Elements[1:] {
			if strings.HasPrefix(e.Text(), "=") {
				break
			}
			got = append(got, row{e.Text(), e.WidthScale, e.HeightScale})
		}
		if !slices.Equal(got, want) {
			t.Errorf("%s: got %v, want %v", name, got, want)
		}
	}
}

// The biggest order the rules allow, from the menu a station starts with.
func TestBiggestOrderFits(t *testing.T) {
	pairs := [][]order.Topping{{cilantro, cabbage}, {cilantro, onion}, {cabbage, onion}}
	plates := make([]order.Plate, order.MaxPlates)
	for i := range order.MaxLines {
		p := &plates[i%order.MaxPlates]
		p.Sides = order.SeedSides
		p.Lines = append(p.Lines, line(3, order.SeedProteins[i/order.MaxPlates], pairs[i%len(pairs)]...))
	}
	name := strings.Repeat("Fernanda ", 8)
	big := order.Ticket{ID: "test", Number: 7, CustomerName: &name, Plates: plates}
	if err := ticket.RequirePrintable(big); err != nil {
		job := ticket.Order(big, true, true)
		t.Fatal(err, fmt.Sprintf("(%d lines, %d mm)", job.Lines(), job.EstimatedMM()))
	}
}
