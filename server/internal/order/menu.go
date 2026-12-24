package order

import (
	"encoding/json"
	"slices"
)

// Category says whether a menu choice is a protein or a side.
type Category string

const (
	Protein Category = "PROTEIN"
	Side    Category = "SIDE"
)

func (c Category) one() string {
	if c == Protein {
		return "protein"
	}
	return "side"
}

func (c Category) many() string {
	if c == Protein {
		return "proteins"
	}
	return "sides"
}

// Valid reports whether c is a known category.
func (c Category) Valid() bool { return c == Protein || c == Side }

// Choice is one entry on the menu.
type Choice struct {
	ID       string   `json:"id"`
	Category Category `json:"category"`
	Name     string   `json:"name"`
}

// Menu holds proteins and sides in builder and print order. Toppings are fixed
// and not listed. Every change returns a new menu or an error.
type Menu struct {
	Proteins []Choice `json:"proteins"`
	Sides    []Choice `json:"sides"`
}

// MarshalJSON writes empty lists as [], which the app requires.
func (m Menu) MarshalJSON() ([]byte, error) {
	type plain Menu
	if m.Proteins == nil {
		m.Proteins = []Choice{}
	}
	if m.Sides == nil {
		m.Sides = []Choice{}
	}
	return json.Marshal(plain(m))
}

// SeedProteins and SeedSides fill a new station.
var (
	SeedProteins = []string{"Asada", "Chicken", "Chorizo", "Adobada"}
	SeedSides    = []string{"Grilled onions", "Grilled peppers"}
)

// NameKey is what uniqueness compares: names differ by more than case.
func NameKey(name string) string { return Lower(name) }

// Choices lists one category.
func (m Menu) Choices(c Category) []Choice {
	if c == Protein {
		return m.Proteins
	}
	return m.Sides
}

func (m Menu) names(c Category) []string {
	list := m.Choices(c)
	names := make([]string, len(list))
	for i, choice := range list {
		names[i] = choice.Name
	}
	return names
}

func (m Menu) with(c Category, list []Choice) Menu {
	if c == Protein {
		m.Proteins = list
	} else {
		m.Sides = list
	}
	return m
}

func (m Menu) find(id string) (Choice, error) {
	for _, choice := range slices.Concat(m.Proteins, m.Sides) {
		if choice.ID == id {
			return choice, nil
		}
	}
	return Choice{}, Refuse("That choice is no longer on the menu. Nothing changed.")
}

func (m Menu) checkUnique(c Category, name, exceptID string) error {
	for _, choice := range m.Choices(c) {
		if choice.ID != exceptID && NameKey(choice.Name) == NameKey(name) {
			return Refuse("“%s” is already a %s. Nothing changed.", name, c.one())
		}
	}
	return nil
}

// Add appends a choice with the given ID.
func (m Menu) Add(c Category, name, id string) (Menu, error) {
	if !c.Valid() {
		return m, Refuse("Unknown menu section. Nothing changed.")
	}
	clean, err := ParseChoiceName(name)
	if err != nil {
		return m, err
	}
	list := m.Choices(c)
	if len(list) >= MaxChoices {
		return m, Refuse("The menu already has %d %s. Remove one first. Nothing changed.", MaxChoices, c.many())
	}
	if err := m.checkUnique(c, clean, ""); err != nil {
		return m, err
	}
	return m.with(c, append(slices.Clone(list), Choice{ID: id, Category: c, Name: clean})), nil
}

// Rename changes a choice's name.
func (m Menu) Rename(id, name string) (Menu, error) {
	target, err := m.find(id)
	if err != nil {
		return m, err
	}
	clean, err := ParseChoiceName(name)
	if err != nil {
		return m, err
	}
	if err := m.checkUnique(target.Category, clean, id); err != nil {
		return m, err
	}
	list := slices.Clone(m.Choices(target.Category))
	for i := range list {
		if list[i].ID == id {
			list[i].Name = clean
		}
	}
	return m.with(target.Category, list), nil
}

// Remove takes a choice off the menu. The last protein stays.
func (m Menu) Remove(id string) (Menu, error) {
	target, err := m.find(id)
	if err != nil {
		return m, err
	}
	list := m.Choices(target.Category)
	if target.Category == Protein && len(list) == 1 {
		return m, Refuse("Keep at least one protein so orders can be built. Nothing changed.")
	}
	rest := slices.DeleteFunc(slices.Clone(list), func(c Choice) bool { return c.ID == id })
	return m.with(target.Category, rest), nil
}

// Move shifts a choice one place; offset is -1 (up) or 1 (down).
func (m Menu) Move(id string, offset int) (Menu, error) {
	target, err := m.find(id)
	if err != nil {
		return m, err
	}
	if offset != -1 && offset != 1 {
		return m, Refuse("A choice moves one place at a time. Nothing changed.")
	}
	list := slices.Clone(m.Choices(target.Category))
	from := slices.IndexFunc(list, func(c Choice) bool { return c.ID == id })
	to := from + offset
	if to < 0 || to >= len(list) {
		edge := "last"
		if offset < 0 {
			edge = "first"
		}
		return m, Refuse("“%s” is already %s. Nothing changed.", target.Name, edge)
	}
	list[from], list[to] = list[to], list[from]
	return m.with(target.Category, list), nil
}
