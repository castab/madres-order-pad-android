package order

import (
	"cmp"
	"slices"
	"time"
)

func checkSize(plates []Plate) error {
	if len(plates) > MaxPlates {
		return Refuse("An order can contain at most %d plates.", MaxPlates)
	}
	if TotalLines(plates) > MaxLines {
		return Refuse("An order can contain at most %d taco lines.", MaxLines)
	}
	if TotalTacos(plates) > MaxTacos {
		return Refuse("An order can contain at most %d tacos.", MaxTacos)
	}
	return nil
}

// OrderPlate puts a plate in menu order, retired names last. Within a protein
// the standard taco leads, then fewer omissions, then the exception label.
func OrderPlate(plate Plate, menu Menu) Plate {
	proteins := menu.names(Protein)
	sides := menu.names(Side)
	// Retired proteins keep their relative order, and each stays grouped.
	var retired []string
	for _, l := range plate.Lines {
		if !slices.Contains(proteins, l.Protein) && !slices.Contains(retired, l.Protein) {
			retired = append(retired, l.Protein)
		}
	}
	rank := func(name string) int {
		if i := slices.Index(proteins, name); i >= 0 {
			return i
		}
		return len(proteins) + slices.Index(retired, name)
	}
	sideRank := func(name string) int {
		if i := slices.Index(sides, name); i >= 0 {
			return i
		}
		return len(sides)
	}
	out := Plate{Lines: slices.Clone(plate.Lines), Sides: slices.Clone(plate.Sides), ID: plate.ID}
	slices.SortStableFunc(out.Lines, func(a, b TacoLine) int {
		return cmp.Or(
			cmp.Compare(rank(a.Protein), rank(b.Protein)),
			cmp.Compare(len(a.Without), len(b.Without)),
			cmp.Compare(ToppingNote(a.Without), ToppingNote(b.Without)),
		)
	})
	slices.SortStableFunc(out.Sides, func(a, b string) int { return cmp.Compare(sideRank(a), sideRank(b)) })
	return out
}

// PrintablePlates is what a ticket would carry: empty plates dropped, menu
// ordered, limits checked.
func PrintablePlates(plates []Plate, menu Menu) ([]Plate, error) {
	var filled []Plate
	for _, p := range plates {
		if len(p.Lines) > 0 {
			filled = append(filled, p)
		}
	}
	if len(filled) == 0 {
		return nil, Refuse("Tap a protein to start your order.")
	}
	if err := checkSize(filled); err != nil {
		return nil, err
	}
	for _, p := range filled {
		for i, l := range p.Lines {
			if l.Quantity < 1 || l.Quantity > MaxPerLine {
				return nil, Refuse("Taco quantities must be from 1 to %d.", MaxPerLine)
			}
			for _, earlier := range p.Lines[:i] {
				if earlier.SameAs(l) {
					return nil, Refuse("A plate lists the same taco twice.")
				}
			}
		}
	}
	out := make([]Plate, len(filled))
	for i, p := range filled {
		out[i] = OrderPlate(p, menu)
		out[i].ID = 0
	}
	return out, nil
}

// BusinessDayHour is the local hour when "Today" starts over.
const BusinessDayHour = 4

// BusinessDayStart is the most recent 04:00 in now's zone, so an event that
// runs past midnight keeps one tally.
func BusinessDayStart(now time.Time, zone *time.Location) time.Time {
	local := now.In(zone)
	year, month, day := local.Date()
	start := time.Date(year, month, day, BusinessDayHour, 0, 0, 0, zone)
	if start.After(now) {
		start = time.Date(year, month, day-1, BusinessDayHour, 0, 0, 0, zone)
	}
	return start
}

// Tally is the tacos ordered since the business day started.
type Tally struct {
	Tacos     int            `json:"tacos"`
	ByProtein []ProteinCount `json:"byProtein"`
}

// TallyOf counts tickets: largest count first, then by name.
func TallyOf(tickets []Ticket) Tally {
	var plates []Plate
	for _, t := range tickets {
		plates = append(plates, t.Plates...)
	}
	counts := TacosByProtein(plates)
	slices.SortStableFunc(counts, func(a, b ProteinCount) int {
		return cmp.Or(cmp.Compare(b.Count, a.Count), cmp.Compare(a.Protein, b.Protein))
	})
	total := 0
	for _, c := range counts {
		total += c.Count
	}
	return Tally{Tacos: total, ByProtein: counts}
}
