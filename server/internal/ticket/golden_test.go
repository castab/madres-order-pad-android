package ticket_test

import (
	"encoding/base64"
	"encoding/json"
	"os"
	"reflect"
	"slices"
	"strings"
	"testing"

	"orderpad/internal/order"
	"orderpad/internal/ticket"
)

// text.json and domain.json record what the Kotlin formatter produced. tickets.json
// did too, until the kitchen ticket got its own layout here.

func load(t *testing.T, name string, into any) {
	t.Helper()
	data, err := os.ReadFile("../../testdata/golden/" + name)
	if err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal(data, into); err != nil {
		t.Fatal(err)
	}
}

type paper struct {
	Job         ticket.Job `json:"job"`
	ESCPOS      string     `json:"escpos"`
	EstimatedMM int        `json:"estimatedMm"`
}

func check(t *testing.T, got ticket.Job, want paper) {
	t.Helper()
	text := func(job ticket.Job) string {
		var out []string
		for _, e := range job.Elements {
			if e.IsLine() {
				out = append(out, e.Text())
			} else {
				out = append(out, "--- cut ---")
			}
		}
		return strings.Join(out, "\n")
	}
	if !reflect.DeepEqual(got, want.Job) {
		t.Errorf("layout differs\n--- got\n%s\n--- want\n%s", text(got), text(want.Job))
	}
	bytes, err := base64.StdEncoding.DecodeString(want.ESCPOS)
	if err != nil {
		t.Fatal(err)
	}
	if !slices.Equal(ticket.ESCPOS(got), bytes) {
		t.Errorf("printer bytes differ: got %d, want %d", len(ticket.ESCPOS(got)), len(bytes))
	}
	if got.EstimatedMM() != want.EstimatedMM {
		t.Errorf("length: got %d mm, want %d mm", got.EstimatedMM(), want.EstimatedMM)
	}
}

func TestMatchesGoldenTickets(t *testing.T) {
	var fixtures struct {
		Orders []struct {
			Name         string       `json:"name"`
			Ticket       order.Ticket `json:"ticket"`
			Reprint      bool         `json:"reprint"`
			CustomerCopy bool         `json:"customerCopy"`
			paper
		} `json:"orders"`
		TestSlips []struct {
			CreatedAtMillis  int64 `json:"createdAtMillis"`
			UTCOffsetSeconds int   `json:"utcOffsetSeconds"`
			paper
		} `json:"testSlips"`
		Printable []struct {
			Name    string       `json:"name"`
			Ticket  order.Ticket `json:"ticket"`
			Refusal *string      `json:"refusal"`
		} `json:"printable"`
	}
	load(t, "tickets.json", &fixtures)
	if len(fixtures.Orders) == 0 || len(fixtures.TestSlips) == 0 || len(fixtures.Printable) == 0 {
		t.Fatal("fixtures are empty")
	}
	for _, c := range fixtures.Orders {
		t.Run(c.Name, func(t *testing.T) { check(t, ticket.Order(c.Ticket, c.Reprint, c.CustomerCopy), c.paper) })
	}
	for _, c := range fixtures.TestSlips {
		check(t, ticket.TestSlip(c.CreatedAtMillis, c.UTCOffsetSeconds), c.paper)
	}
	for _, c := range fixtures.Printable {
		got := ""
		if err := ticket.RequirePrintable(c.Ticket); err != nil {
			got = err.Error()
		}
		want := ""
		if c.Refusal != nil {
			want = *c.Refusal
		}
		if got != want {
			t.Errorf("%s: got %q, want %q", c.Name, got, want)
		}
	}
}

func TestMatchesKotlinText(t *testing.T) {
	var fixtures struct {
		Sanitize []struct{ In, Out, Bytes string }
		Wrap     []struct {
			In      string
			Columns int
			Out     []string
		}
	}
	load(t, "text.json", &fixtures)
	if len(fixtures.Sanitize) == 0 || len(fixtures.Wrap) == 0 {
		t.Fatal("fixtures are empty")
	}
	for _, c := range fixtures.Sanitize {
		got := ticket.Sanitize(c.In)
		if got != c.Out {
			t.Errorf("Sanitize(%q) = %q, want %q", c.In, got, c.Out)
		}
		if b := base64.StdEncoding.EncodeToString(ticket.Encode(got)); b != c.Bytes {
			t.Errorf("Encode(%q) = %s, want %s", got, b, c.Bytes)
		}
	}
	for _, c := range fixtures.Wrap {
		if got := ticket.Wrap(c.In, c.Columns); !slices.Equal(got, c.Out) {
			t.Errorf("Wrap(%q, %d) = %q, want %q", c.In, c.Columns, got, c.Out)
		}
	}
}

func TestMatchesKotlinPrinterStatus(t *testing.T) {
	var fixtures struct {
		Statuses []struct {
			Bytes  []int
			Status *struct {
				ticket.HardwareStatus
				Blocker *string
			}
		}
	}
	load(t, "domain.json", &fixtures)
	if len(fixtures.Statuses) == 0 {
		t.Fatal("fixtures are empty")
	}
	for _, c := range fixtures.Statuses {
		got := ticket.ParseStatus(byte(c.Bytes[0]), byte(c.Bytes[1]), byte(c.Bytes[2]))
		if (got == nil) != (c.Status == nil) {
			t.Errorf("% x: parsed %v, want %v", c.Bytes, got != nil, c.Status != nil)
			continue
		}
		if got == nil {
			continue
		}
		blocker := ""
		if c.Status.Blocker != nil {
			blocker = *c.Status.Blocker
		}
		if *got != c.Status.HardwareStatus || got.Blocker() != blocker {
			t.Errorf("% x: got %+v %q, want %+v %q", c.Bytes, *got, got.Blocker(), c.Status.HardwareStatus, blocker)
		}
	}
}

func TestCodeSlipShowsTheCodeOnOneLine(t *testing.T) {
	job := ticket.CodeSlip("MNPQ-RSTU-ABCDE-FGHJK")
	var text []string
	for _, e := range job.Elements {
		if e.IsLine() {
			text = append(text, e.Text())
			if len([]rune(e.Text()))*e.WidthScale > e.Font.Columns() {
				t.Errorf("%q is too wide", e.Text())
			}
		}
	}
	joined := strings.Join(text, "\n")
	for _, want := range []string{"MNPQ-RSTU-ABCDE-FGHJK", "5 minutes"} {
		if !strings.Contains(joined, want) {
			t.Errorf("slip is missing %s:\n%s", want, joined)
		}
	}
}
