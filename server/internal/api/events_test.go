package api_test

import (
	"bufio"
	"context"
	"crypto/tls"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"orderpad/internal/api"
	"orderpad/internal/auth"
	"orderpad/internal/printer"
	"orderpad/internal/station"
	"orderpad/internal/store"
)

type savedOrder struct {
	Ticket struct {
		ID     string
		Number int
	}
	Attempts []struct{ Status *string }
}

type queue struct {
	Enabled    bool
	Open, Done []savedOrder
}

func numbers(orders []savedOrder) string {
	out := []string{}
	for _, o := range orders {
		out = append(out, fmt.Sprint(o.Ticket.Number))
	}
	return strings.Join(out, " ")
}

func (q queue) String() string {
	return fmt.Sprintf("%v open [%s] done [%s]", q.Enabled, numbers(q.Open), numbers(q.Done))
}

// stream is a tablet listening to the station.
type stream struct {
	t      *testing.T
	events chan queue
	// printer has each message about the printer.
	printer chan string
	// devices has the names of the tablets signed in, each time that changes.
	devices chan string
	ended   chan struct{}
	close   func()
}

func listen(t *testing.T, client *http.Client, url, token string, when int64) *stream {
	t.Helper()
	ctx, cancel := context.WithCancel(context.Background())
	request, err := http.NewRequestWithContext(ctx, "GET",
		fmt.Sprintf("%s/v1/events?at=%d&zone=America%%2FChicago&offset=-21600", url, when), nil)
	if err != nil {
		t.Fatal(err)
	}
	request.Header.Set("Authorization", "Bearer "+token)
	response, err := client.Do(request)
	if err != nil {
		t.Fatal(err)
	}
	if response.StatusCode != 200 || !strings.HasPrefix(response.Header.Get("Content-Type"), "text/event-stream") {
		t.Fatalf("got %d %s", response.StatusCode, response.Header)
	}
	s := &stream{t: t, events: make(chan queue, 100), printer: make(chan string, 100), devices: make(chan string, 100), ended: make(chan struct{}), close: cancel}
	t.Cleanup(cancel)
	go func() {
		defer close(s.ended)
		defer response.Body.Close()
		lines := bufio.NewScanner(response.Body)
		lines.Buffer(nil, 1<<20)
		event := ""
		for lines.Scan() {
			if name, ok := strings.CutPrefix(lines.Text(), "event: "); ok {
				event = name
			}
			if data, ok := strings.CutPrefix(lines.Text(), "data: "); ok && event == "queue" {
				var q queue
				if json.Unmarshal([]byte(data), &q) == nil {
					s.events <- q
				}
			}
			if data, ok := strings.CutPrefix(lines.Text(), "data: "); ok && event == "devices" {
				var all struct{ Devices []struct{ ID, Name string } }
				if json.Unmarshal([]byte(data), &all) == nil {
					names := []string{}
					for _, d := range all.Devices {
						names = append(names, d.Name)
					}
					s.devices <- strings.Join(names, " ")
				}
			}
			if data, ok := strings.CutPrefix(lines.Text(), "data: "); ok && event == "printer" {
				var state struct{ Message string }
				if json.Unmarshal([]byte(data), &state) == nil {
					s.printer <- state.Message
				}
			}
		}
	}()
	return s
}

// until waits for the queue to look like want, however many steps it takes.
func (s *stream) until(want string) queue {
	s.t.Helper()
	latest := queue{}
	timeout := time.After(5 * time.Second)
	for {
		select {
		case latest = <-s.events:
			if latest.String() == want {
				return latest
			}
		case <-timeout:
			s.t.Fatalf("waited for %q, last heard %q", want, latest)
		}
	}
}

// hears waits for the next word about the printer, which must be want.
func (s *stream) hears(want string) {
	s.t.Helper()
	select {
	case got := <-s.printer:
		if got != want {
			s.t.Fatalf("got %q, want %q", got, want)
		}
	case <-time.After(5 * time.Second):
		s.t.Fatalf("nothing said about the printer, want %q", want)
	}
}

func (s *stream) ends() {
	s.t.Helper()
	select {
	case <-s.ended:
	case <-time.After(5 * time.Second):
		s.t.Fatal("the stream is still open")
	}
}

func (r *rig) listen() *stream {
	r.t.Helper()
	return listen(r.t, r.client, r.server.URL, r.token, at)
}

func id(r reply) string { return r.body["ticket"].(map[string]any)["id"].(string) }

func TestTheQueueIsLiveOnEveryTablet(t *testing.T) {
	r := newRig(t)
	r.pair()
	counter := r.token
	r.pair()
	grill := r.token
	screen := r.listen()
	screen.until("false open [] done []")

	r.token = counter
	r.want(400, "PUT", "/v1/queue", map[string]any{})
	r.want(200, "PUT", "/v1/queue", map[string]bool{"enabled": true})
	screen.until("true open [] done []")

	first := id(r.want(200, "POST", "/v1/orders", order("draft-1", "attempt-1")))
	second := id(r.want(200, "POST", "/v1/orders", order("draft-2", "attempt-2")))
	latest := screen.until("true open [1 2] done []")
	for latest.Open[1].Attempts[0].Status == nil {
		latest = screen.until("true open [1 2] done []") // then its print result
	}
	if *latest.Open[1].Attempts[0].Status != "accepted" {
		t.Fatal(*latest.Open[1].Attempts[0].Status)
	}

	r.token = grill
	r.want(200, "POST", "/v1/queue/done", map[string][]string{"ticketIds": {first}})
	screen.until("true open [2] done [1]")
	r.want(200, "POST", "/v1/queue/done", map[string][]string{"ticketIds": {first, second}})
	screen.until("true open [] done [2 1]")
	r.want(200, "POST", "/v1/queue/reopen", map[string][]string{"ticketIds": {first}})
	r.want(200, "POST", "/v1/queue/reopen", map[string][]string{"ticketIds": {first}})
	screen.until("true open [1] done [2]")

	// Neither resets nor a reprint touch the queue.
	r.token = counter
	r.want(200, "POST", "/v1/tally/reset", nil)
	r.want(200, "POST", "/v1/numbers/reset", nil)
	r.want(200, "POST", "/v1/orders/"+second+"/reprint", map[string]any{"attemptId": "attempt-3"})
	other := r.listen()
	other.until("true open [1] done [2]")

	r.want(409, "POST", "/v1/queue/done", map[string][]string{"ticketIds": {first, "missing"}})
	r.want(409, "POST", "/v1/queue/reopen", map[string][]string{"ticketIds": {second, "missing"}})
	r.want(400, "POST", "/v1/queue/done", map[string][]string{"ticketIds": {}})
	r.want(200, "PUT", "/v1/queue", map[string]bool{"enabled": false})
	screen.until("false open [] done []")
	// Hidden by accident: nothing was lost, and the refused request did nothing.
	r.want(200, "PUT", "/v1/queue", map[string]bool{"enabled": true})
	screen.until("true open [1] done [2]")
}

func TestOnlyOrdersSentWhileTheQueueIsOnJoinIt(t *testing.T) {
	r := newRig(t)
	r.pair()
	screen := r.listen()
	turn := func(on bool) { r.want(200, "PUT", "/v1/queue", map[string]bool{"enabled": on}) }

	before := id(r.want(200, "POST", "/v1/orders", order("draft-1", "attempt-1")))
	turn(true)
	screen.until("true open [] done []")
	r.want(200, "POST", "/v1/orders", order("draft-2", "attempt-2"))
	screen.until("true open [2] done []")

	turn(false)
	screen.until("false open [] done []")
	r.want(200, "POST", "/v1/orders", order("draft-3", "attempt-3"))
	turn(true)
	screen.until("true open [2] done []")
	// Asking again for one sent while it was off, or reprinting it, doesn't add it.
	r.want(200, "POST", "/v1/orders", order("draft-3", "attempt-3"))
	r.want(200, "POST", "/v1/orders/"+before+"/reprint", map[string]any{"attemptId": "attempt-4"})
	r.want(200, "POST", "/v1/queue/done", map[string][]string{"ticketIds": {before}})
	r.want(200, "POST", "/v1/queue/reopen", map[string][]string{"ticketIds": {before}})
	r.listen().until("true open [2] done []")
}

func TestAnUnprintedOrderStillJoinsTheQueue(t *testing.T) {
	r := newRig(t)
	r.pair()
	r.want(200, "PUT", "/v1/queue", map[string]bool{"enabled": true})
	screen := r.listen()
	r.want(200, "POST", "/v1/sim", map[string]string{"mode": "FAILS_BEFORE_SEND"})
	r.want(200, "POST", "/v1/orders", order("draft-1", "attempt-1"))
	for q := screen.until("true open [1] done []"); ; q = screen.until("true open [1] done []") {
		if status := q.Open[0].Attempts[0].Status; status != nil {
			if *status != "failed" {
				t.Fatal(*status)
			}
			return
		}
	}
}

func TestTheQueueStartsOverAtFourInTheMorning(t *testing.T) {
	r := newRig(t)
	r.pair()
	r.want(200, "PUT", "/v1/queue", map[string]bool{"enabled": true})
	r.want(200, "POST", "/v1/orders", order("draft-1", "attempt-1")) // at noon in Chicago
	fourAM := time.Date(2026, 12, 21, 10, 0, 0, 0, time.UTC)
	late := listen(t, r.client, r.server.URL, r.token, fourAM.Add(-time.Second).UnixMilli())
	late.until("true open [1] done []")
	time.Sleep(1100 * time.Millisecond)
	r.want(200, "PUT", "/v1/queue", map[string]bool{"enabled": true}) // anything that makes it look again
	late.until("true open [] done []")
}

func TestEveryTabletHearsOfThePrinterUnasked(t *testing.T) {
	r := newRig(t)
	ctx, stop := context.WithCancel(context.Background())
	defer stop()
	go r.station.ObservePrinter(ctx, 20*time.Millisecond)
	r.pair()
	first := r.listen()
	first.hears("Ready (simulated).")
	r.pair()
	second := r.listen()
	second.hears("Ready (simulated).")

	r.printer.SetMode(printer.ModeCoverOpen)
	first.hears("The printer cover is open.")
	second.hears("The printer cover is open.")
	r.printer.SetMode(printer.ModeReady)
	first.hears("Ready (simulated).")
	// Only changes are sent.
	time.Sleep(200 * time.Millisecond)
	if len(first.printer) != 0 {
		t.Fatalf("said again: %q", <-first.printer)
	}
}

func TestAStreamEndsWithItsSignIn(t *testing.T) {
	r := newRig(t)
	if got := r.do("GET", "/v1/events"+clockQuery, nil); got.status != 401 {
		t.Fatal(got.status)
	}
	r.pair()
	if got := r.do("GET", "/v1/events", nil); got.status != 400 {
		t.Fatal(got.status)
	}
	earlier := r.listen()
	later := r.listen()
	earlier.ends() // one per tablet
	later.until("false open [] done []")
	r.want(200, "POST", "/v1/unpair", nil)
	later.ends()
	if strings.Contains(r.logs.String(), r.token) {
		t.Fatal("a secret was logged")
	}
}

// The limits that protect ordinary requests must not cut a stream off, over
// either version of HTTP, and a stream must not keep the station from stopping.
func TestAStreamOutlastsTheServersLimits(t *testing.T) {
	for _, version := range []string{"HTTP/1.1", "HTTP/2.0"} {
		t.Run(version, func(t *testing.T) {
			dir := t.TempDir()
			identity, err := auth.LoadIdentity(dir)
			if err != nil {
				t.Fatal(err)
			}
			records, err := store.Open(filepath.Join(dir, "station.db"))
			if err != nil {
				t.Fatal(err)
			}
			defer records.Close()
			s := &api.Server{
				Station: &station.Station{Store: records, Printer: printer.NewSimulated(), Codes: &auth.Codes{}},
				Store:   records, Codes: &auth.Codes{}, Limiter: &auth.Limiter{}, Log: slog.New(slog.NewTextHandler(io.Discard, nil)),
			}
			server := &http.Server{
				Handler: s.Handler(), TLSConfig: &tls.Config{Certificates: []tls.Certificate{identity.Certificate}},
				ReadTimeout: 300 * time.Millisecond, WriteTimeout: 300 * time.Millisecond, IdleTimeout: 300 * time.Millisecond,
				ErrorLog: slog.NewLogLogger(slog.NewTextHandler(io.Discard, nil), slog.LevelError),
			}
			server.RegisterOnShutdown(s.CloseStreams)
			listener, err := net.Listen("tcp", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			go server.ServeTLS(listener, "", "")
			defer server.Close()

			token := auth.NewToken()
			if _, err := records.AddDevice("Counter", auth.TokenHash(token), time.Now()); err != nil {
				t.Fatal(err)
			}
			client := &http.Client{Transport: &http.Transport{
				TLSClientConfig:   &tls.Config{InsecureSkipVerify: true}, // this test is about time, not trust
				ForceAttemptHTTP2: version == "HTTP/2.0",
			}}
			url := "https://" + listener.Addr().String()
			health, err := client.Get(url + "/v1/health")
			if err != nil || health.Proto != version {
				t.Fatal(health, err)
			}
			health.Body.Close()

			screen := listen(t, client, url, token, at)
			screen.until("false open [] done []")
			time.Sleep(time.Second)
			if err := records.SetQueueEnabled(true); err != nil {
				t.Fatal(err)
			}
			screen.until("true open [] done []")

			started := time.Now()
			ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
			defer cancel()
			if err := server.Shutdown(ctx); err != nil || time.Since(started) > 3*time.Second {
				t.Fatalf("stopping took %s: %v", time.Since(started), err)
			}
			screen.ends()
		})
	}
}

func TestATabletThatStopsReadingHoldsNobodyUp(t *testing.T) {
	r := newRig(t)
	r.pair()
	r.want(200, "PUT", "/v1/queue", map[string]bool{"enabled": true})
	// Connected, and never read from.
	request, _ := http.NewRequest("GET", r.server.URL+"/v1/events"+clockQuery, nil)
	request.Header.Set("Authorization", "Bearer "+r.token)
	stalled, err := r.client.Do(request)
	if err != nil {
		t.Fatal(err)
	}
	defer stalled.Body.Close()
	r.pair()
	for i := range 60 {
		started := time.Now()
		r.want(200, "POST", "/v1/orders", order(fmt.Sprintf("draft-%d", i), fmt.Sprintf("attempt-%d", i)))
		if took := time.Since(started); took > 2*time.Second {
			t.Fatalf("order %d took %s", i, took)
		}
	}
}

func TestTabletsHearWhoJoined(t *testing.T) {
	r := newRig(t)
	r.pair()
	s := listen(t, r.client, r.server.URL, r.token, at)
	hears := func(want string) {
		t.Helper()
		select {
		case got := <-s.devices:
			if got != want {
				t.Fatalf("got %q, want %q", got, want)
			}
		case <-time.After(5 * time.Second):
			t.Fatalf("nobody said %q", want)
		}
	}
	hears("Counter")
	code, _ := r.codes.Mint()
	joined := r.want(200, "POST", "/v1/pair", map[string]string{"code": code, "name": "Stranger"})
	hears("Counter Stranger")
	if _, err := r.store.Revoke(joined.body["deviceId"].(string), time.Now()); err != nil {
		t.Fatal(err)
	}
	hears("Counter")
}
