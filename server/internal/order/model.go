// Package order holds the order and menu rules. It is a port of the Android
// app's domain package and is held to it by the fixtures in testdata/golden.
package order

import (
	"encoding/json"
	"fmt"
	"slices"
	"strconv"
	"strings"
)

// Limits shared by drafts, tickets and the menu.
const (
	MaxPlates       = 20
	MaxLines        = 30
	MaxTacos        = 100
	MaxPerLine      = 50
	MaxCustomerName = 80
	MaxChoiceName   = 40
	MaxChoices      = 50
)

// RuleViolation is a change the rules refuse. The message is shown to staff
// word for word.
type RuleViolation struct{ Message string }

func (e *RuleViolation) Error() string { return e.Message }

// Refuse builds a RuleViolation.
func Refuse(format string, args ...any) error {
	return &RuleViolation{Message: fmt.Sprintf(format, args...)}
}

// Topping is something every taco comes with unless its line leaves it off.
type Topping string

const (
	Cilantro Topping = "CILANTRO"
	Cabbage  Topping = "CABBAGE"
	Onion    Topping = "ONION"
)

// AllToppings lists the toppings in their fixed order.
var AllToppings = []Topping{Cilantro, Cabbage, Onion}

var toppingLabels = map[Topping]string{Cilantro: "cilantro", Cabbage: "cabbage", Onion: "onion"}

// Valid reports whether t is one of the fixed toppings.
func (t Topping) Valid() bool { return slices.Contains(AllToppings, t) }

// CanonicalToppings returns the toppings once each, in fixed order.
func CanonicalToppings(without []Topping) []Topping {
	out := []Topping{}
	for _, t := range AllToppings {
		if slices.Contains(without, t) {
			out = append(out, t)
		}
	}
	return out
}

// ToppingNote is "" for every topping, "Plain" for none, otherwise
// "No cilantro, no onion".
func ToppingNote(without []Topping) string {
	if len(without) == 0 {
		return ""
	}
	if len(CanonicalToppings(without)) == len(AllToppings) {
		return "Plain"
	}
	sorted := slices.Clone(without)
	slices.SortStableFunc(sorted, func(a, b Topping) int {
		return slices.Index(AllToppings, a) - slices.Index(AllToppings, b)
	})
	parts := make([]string, len(sorted))
	for i, t := range sorted {
		parts[i] = "no " + toppingLabels[t]
	}
	note := strings.Join(parts, ", ")
	return strings.ToUpper(note[:1]) + note[1:]
}

// TacoLine is tacos of one protein with the same toppings left off.
type TacoLine struct {
	Protein  string    `json:"protein"`
	Quantity int       `json:"quantity"`
	Without  []Topping `json:"without"`
}

// MarshalJSON writes empty lists as [], which the app requires.
func (l TacoLine) MarshalJSON() ([]byte, error) {
	type plain TacoLine
	if l.Without == nil {
		l.Without = []Topping{}
	}
	return json.Marshal(plain(l))
}

// SameAs reports whether two lines are the same tacos.
func (l TacoLine) SameAs(other TacoLine) bool {
	return l.Protein == other.Protein && slices.Equal(l.Without, other.Without)
}

// Plate is tacos served together. Sides belong to the whole plate.
type Plate struct {
	Lines []TacoLine `json:"lines"`
	Sides []string   `json:"sides"`
	// ID identifies the plate in the builder only; tickets store 0.
	ID int `json:"id"`
}

// MarshalJSON writes empty lists as [], which the app requires.
func (p Plate) MarshalJSON() ([]byte, error) {
	type plain Plate
	if p.Lines == nil {
		p.Lines = []TacoLine{}
	}
	if p.Sides == nil {
		p.Sides = []string{}
	}
	return json.Marshal(plain(p))
}

// TacoCount is the number of tacos on the plate.
func (p Plate) TacoCount() int {
	n := 0
	for _, l := range p.Lines {
		n += l.Quantity
	}
	return n
}

// TotalTacos counts the tacos on all plates.
func TotalTacos(plates []Plate) int {
	n := 0
	for _, p := range plates {
		n += p.TacoCount()
	}
	return n
}

// TotalLines counts the taco lines on all plates.
func TotalLines(plates []Plate) int {
	n := 0
	for _, p := range plates {
		n += len(p.Lines)
	}
	return n
}

// ProteinCount is a number of tacos of one protein.
type ProteinCount struct {
	Protein string `json:"protein"`
	Count   int    `json:"count"`
}

// TacosByProtein counts per protein, in first-seen order across plates.
func TacosByProtein(plates []Plate) []ProteinCount {
	counts := []ProteinCount{}
	at := map[string]int{}
	for _, p := range plates {
		for _, l := range p.Lines {
			i, seen := at[l.Protein]
			if !seen {
				i = len(counts)
				at[l.Protein] = i
				counts = append(counts, ProteinCount{Protein: l.Protein})
			}
			counts[i].Count += l.Quantity
		}
	}
	return counts
}

// TicketSchema is the version of the stored ticket format.
const TicketSchema = 1

// Ticket is an immutable submitted order. Display numbers repeat after a manual
// reset, so ID is the identity. The instant plus offset reproduces the printed
// local time.
type Ticket struct {
	Schema           int     `json:"schema"`
	ID               string  `json:"id"`
	Number           int64   `json:"number"`
	CreatedAtMillis  int64   `json:"createdAtMillis"`
	ZoneID           string  `json:"zoneId"`
	UTCOffsetSeconds int     `json:"utcOffsetSeconds"`
	CustomerName     *string `json:"customerName"`
	Plates           []Plate `json:"plates"`
}

// Reference is the display number, at least four digits.
func (t Ticket) Reference() string {
	s := strconv.FormatInt(t.Number, 10)
	if len(s) < 4 {
		s = strings.Repeat("0", 4-len(s)) + s
	}
	return s
}
