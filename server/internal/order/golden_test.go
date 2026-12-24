package order_test

import (
	"encoding/json"
	"os"
	"reflect"
	"testing"
	"time"
	_ "time/tzdata"

	"orderpad/internal/order"
)

// The fixtures record what the Kotlin rules did.

type fixtures struct {
	ToppingNotes []struct {
		Without []order.Topping
		Note    string
	}
	Names []struct {
		In, Clean, Typed string
		Submitted        *string
	}
	ChoiceNames []struct{ In, Out, Error string }
	SeedMenu    order.Menu
	MenuSteps   []struct {
		Op       string
		Category order.Category
		ID, Name string
		Offset   int
		Menu     *order.Menu
		Error    string
	}
	Plates []struct {
		Name                       string
		Plates, Ordered, Printable []order.Plate
		Error                      string
	}
	BusinessDays []struct {
		Zone       string
		Now, Start int64
	}
	Tallies []struct {
		Tickets   []order.Ticket
		Tacos     int
		ByProtein []order.ProteinCount
	}
}

func load(t *testing.T) fixtures {
	t.Helper()
	data, err := os.ReadFile("../../testdata/golden/domain.json")
	if err != nil {
		t.Fatal(err)
	}
	var f fixtures
	if err := json.Unmarshal(data, &f); err != nil {
		t.Fatal(err)
	}
	v := reflect.ValueOf(f)
	for i := range v.NumField() {
		if field := v.Field(i); field.Kind() == reflect.Slice && field.Len() == 0 {
			t.Fatalf("fixture list %s is empty", v.Type().Field(i).Name)
		}
	}
	return f
}

func message(err error) string {
	if err == nil {
		return ""
	}
	return err.Error()
}

// same compares by JSON, where an empty list and a missing one are alike.
func same(a, b any) bool {
	encode := func(v any) string {
		out, err := json.Marshal(v)
		if err != nil {
			panic(err)
		}
		return string(out)
	}
	return encode(a) == encode(b)
}

func TestMatchesKotlinNames(t *testing.T) {
	f := load(t)
	for _, c := range f.ToppingNotes {
		if got := order.ToppingNote(c.Without); got != c.Note {
			t.Errorf("ToppingNote(%v) = %q, want %q", c.Without, got, c.Note)
		}
	}
	for _, c := range f.Names {
		if got := order.CleanCustomerName(c.In); got != c.Clean {
			t.Errorf("CleanCustomerName(%q) = %q, want %q", c.In, got, c.Clean)
		}
		if got := order.TypedCustomerName(c.In); got != c.Typed {
			t.Errorf("TypedCustomerName(%q) = %q, want %q", c.In, got, c.Typed)
		}
		if got := order.SubmittedCustomerName(c.In); !reflect.DeepEqual(got, c.Submitted) {
			t.Errorf("SubmittedCustomerName(%q) = %v, want %v", c.In, got, c.Submitted)
		}
	}
	for _, c := range f.ChoiceNames {
		got, err := order.ParseChoiceName(c.In)
		if got != c.Out || message(err) != c.Error {
			t.Errorf("ParseChoiceName(%q) = %q, %q; want %q, %q", c.In, got, message(err), c.Out, c.Error)
		}
	}
}

func TestMatchesKotlinMenu(t *testing.T) {
	f := load(t)
	menu := f.SeedMenu
	for i, step := range f.MenuSteps {
		var next order.Menu
		var err error
		switch step.Op {
		case "add":
			next, err = menu.Add(step.Category, step.Name, step.ID)
		case "rename":
			next, err = menu.Rename(step.ID, step.Name)
		case "remove":
			next, err = menu.Remove(step.ID)
		default:
			next, err = menu.Move(step.ID, step.Offset)
		}
		if message(err) != step.Error {
			t.Fatalf("step %d %s: refused %q, want %q", i, step.Op, message(err), step.Error)
		}
		if err == nil {
			menu = next
			if !same(menu, step.Menu) {
				t.Fatalf("step %d %s: menu %+v, want %+v", i, step.Op, menu, *step.Menu)
			}
		}
	}
}

func TestMatchesKotlinPlates(t *testing.T) {
	f := load(t)
	for _, c := range f.Plates {
		ordered := make([]order.Plate, len(c.Plates))
		for i, p := range c.Plates {
			ordered[i] = order.OrderPlate(p, f.SeedMenu)
		}
		if !same(ordered, c.Ordered) {
			t.Errorf("%s: ordered %+v, want %+v", c.Name, ordered, c.Ordered)
		}
		printable, err := order.PrintablePlates(c.Plates, f.SeedMenu)
		if message(err) != c.Error {
			t.Errorf("%s: refused %q, want %q", c.Name, message(err), c.Error)
		}
		if err == nil && !same(printable, c.Printable) {
			t.Errorf("%s: printable %+v, want %+v", c.Name, printable, c.Printable)
		}
	}
}

func TestMatchesKotlinTally(t *testing.T) {
	f := load(t)
	for _, c := range f.BusinessDays {
		zone, err := time.LoadLocation(c.Zone)
		if err != nil {
			t.Fatal(err)
		}
		got := order.BusinessDayStart(time.UnixMilli(c.Now), zone).UnixMilli()
		if got != c.Start {
			t.Errorf("%s at %s: day starts %s, want %s", c.Zone, time.UnixMilli(c.Now).In(zone),
				time.UnixMilli(got).In(zone), time.UnixMilli(c.Start).In(zone))
		}
	}
	for _, c := range f.Tallies {
		got := order.TallyOf(c.Tickets)
		if got.Tacos != c.Tacos || !reflect.DeepEqual(got.ByProtein, c.ByProtein) {
			t.Errorf("tally %+v, want %d %+v", got, c.Tacos, c.ByProtein)
		}
	}
}
