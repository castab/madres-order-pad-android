// Package api is the station's HTTPS interface for tablets, under /v1. Nothing
// but health and pairing works without a device token. Request bodies and
// customer names are never logged.
package api

import (
	"context"
	"encoding/json"
	"errors"
	"log/slog"
	"math"
	"net"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"

	"orderpad/internal/auth"
	"orderpad/internal/order"
	"orderpad/internal/printer"
	"orderpad/internal/station"
	"orderpad/internal/store"
)

const (
	maxBody = 64 << 10

	codeRefused      = "refused"
	codeInvalid      = "invalid"
	codeUnauthorized = "unauthorized"
	codeBadCode      = "bad_code"
	codeLimited      = "limited"
	codeProblem      = "problem"
)

// Server answers tablets.
type Server struct {
	Station *station.Station
	Store   *store.Store
	Codes   *auth.Codes
	Limiter *auth.Limiter
	// Simulated is set only when no real printer is configured.
	Simulated *printer.Simulated
	Log       *slog.Logger
	Version   string
	// App is the tablet app to hand out. It is nil when the station carries none.
	App *App

	streams streams
}

type failure struct {
	status  int
	code    string
	message string
}

func (f failure) Error() string { return f.message }

var (
	errSignedOut   = errors.New("the tablet was signed out")
	errStreamEnded = errors.New("replaced by a newer one, or the station is stopping")
)

func invalid(message string) error { return failure{http.StatusBadRequest, codeInvalid, message} }

type handler func(w http.ResponseWriter, r *http.Request, deviceID string) (any, error)

type deviceKey struct{}

// Handler routes /v1.
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	open := func(pattern string, h handler) { mux.Handle(pattern, s.serve(pattern, false, h)) }
	paired := func(pattern string, h handler) { mux.Handle(pattern, s.serve(pattern, true, h)) }

	open("GET /v1/health", s.health)
	open("POST /v1/pair", s.pair)
	paired("POST /v1/unpair", s.unpair)
	paired("POST /v1/codes", s.codes)
	paired("GET /v1/state", s.state)
	paired("GET /v1/orders", s.recent)
	paired("POST /v1/orders", s.submit)
	paired("POST /v1/orders/resolve", s.resolve)
	paired("POST /v1/orders/{id}/reprint", s.reprint)
	paired("GET /v1/orders/{id}/paper", s.paper)
	paired("POST /v1/attempts/{id}/acknowledge", s.acknowledge)
	paired("POST /v1/preview", s.preview)
	paired("POST /v1/printer/test", s.test)
	paired("POST /v1/menu/choices", s.addChoice)
	paired("PATCH /v1/menu/choices/{id}", s.renameChoice)
	paired("DELETE /v1/menu/choices/{id}", s.removeChoice)
	paired("POST /v1/menu/choices/{id}/move", s.moveChoice)
	paired("PUT /v1/queue", s.setQueue)
	paired("POST /v1/queue/done", s.markDone)
	paired("POST /v1/queue/reopen", s.reopen)
	mux.HandleFunc("GET /v1/events", s.events)
	mux.HandleFunc(downloadRoute, s.download)
	paired("POST /v1/tally/reset", s.resetTally)
	paired("POST /v1/numbers/reset", s.resetNumbers)
	if s.Simulated != nil {
		paired("POST /v1/sim", s.sim)
	}
	return mux
}

func address(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

func (s *Server) authenticate(r *http.Request) (string, error) {
	token, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	refused := failure{http.StatusUnauthorized, codeUnauthorized, "This tablet isn't signed in to the station."}
	if !ok || token == "" || len(token) > 128 {
		return "", refused
	}
	id, err := s.Store.DeviceByToken(auth.TokenHash(token), time.Now())
	if err != nil {
		return "", err
	}
	if id == "" {
		return "", refused
	}
	return id, nil
}

func (s *Server) serve(pattern string, needsDevice bool, h handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		started := time.Now()
		r.Body = http.MaxBytesReader(w, r.Body, maxBody)
		w.Header().Set("Cache-Control", "no-store")

		var body any
		var err error
		deviceID := ""
		if needsDevice {
			deviceID, err = s.authenticate(r)
		}
		if err == nil {
			// A print finishes and is recorded even if the tablet goes away.
			body, err = h(w, r.WithContext(context.WithoutCancel(r.Context())), deviceID)
		}
		status := s.reply(w, pattern, body, err)
		s.Log.Info("request", "route", pattern, "status", status, "device", deviceID,
			"ms", time.Since(started).Milliseconds())
	})
}

func (s *Server) reply(w http.ResponseWriter, pattern string, body any, err error) int {
	status := http.StatusOK
	if err != nil {
		var f failure
		var rule *order.RuleViolation
		switch {
		case errors.As(err, &f):
		case errors.As(err, &rule):
			f = failure{http.StatusConflict, codeRefused, rule.Message}
		case errors.Is(err, station.ErrResultUnsaved):
			f = failure{http.StatusInternalServerError, codeProblem, err.Error()}
		default:
			s.Log.Error("request failed", "route", pattern, "error", err)
			f = failure{http.StatusInternalServerError, codeProblem, "The station couldn't save or read its records."}
		}
		status = f.status
		body = map[string]any{"error": map[string]string{"code": f.code, "message": f.message}}
	} else if body == nil {
		body = struct{}{}
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(body)
	return status
}

func decode(r *http.Request, into any) error {
	if err := json.NewDecoder(r.Body).Decode(into); err != nil {
		return invalid("The station couldn't read that request.")
	}
	return nil
}

var identifier = regexp.MustCompile(`^[0-9A-Za-z-]{1,64}$`)

func checkID(values ...string) error {
	for _, v := range values {
		if !identifier.MatchString(v) {
			return invalid("That request is missing an identifier.")
		}
	}
	return nil
}

// clock is the tablet's time. Order times and Today follow it, because the
// router's own clock can't be trusted.
type clock struct {
	At               int64  `json:"at"`
	Zone             string `json:"zone"`
	UTCOffsetSeconds int    `json:"utcOffsetSeconds"`
}

func (c clock) check() error {
	if c.At <= 0 || c.At > math.MaxInt64/int64(time.Millisecond) || len(c.Zone) > 64 || c.Zone == "" ||
		c.UTCOffsetSeconds < -18*3600 || c.UTCOffsetSeconds > 18*3600 {
		return invalid("The tablet's time is missing or invalid.")
	}
	return nil
}

func (c clock) now() time.Time { return time.UnixMilli(c.At) }

func (c clock) location() *time.Location {
	if c.Zone != "Local" {
		if zone, err := time.LoadLocation(c.Zone); err == nil {
			return zone
		}
	}
	return time.FixedZone(c.Zone, c.UTCOffsetSeconds)
}

func (s *Server) health(http.ResponseWriter, *http.Request, string) (any, error) {
	return map[string]any{"ok": true, "version": s.Version}, nil
}

func (s *Server) pair(w http.ResponseWriter, r *http.Request, _ string) (any, error) {
	var in struct{ Code, Name string }
	if err := decode(r, &in); err != nil {
		return nil, err
	}
	from := address(r)
	if ok, wait := s.Limiter.Reserve(from); !ok {
		w.Header().Set("Retry-After", strconv.Itoa(int(wait.Seconds())+1))
		return nil, failure{http.StatusTooManyRequests, codeLimited, "Too many tries. Wait a few minutes, then try again."}
	}
	if !s.Codes.Redeem(in.Code) {
		return nil, failure{http.StatusForbidden, codeBadCode, "That code isn't valid or has expired. Print a new one."}
	}
	s.Limiter.Succeeded(from)
	name := order.Trim(order.CleanCustomerName(in.Name))
	if name == "" {
		name = "Tablet"
	}
	token := auth.NewToken()
	id, err := s.Store.AddDevice(name, auth.TokenHash(token), time.Now())
	if err != nil {
		return nil, err
	}
	s.Log.Info("device paired", "device", id)
	return map[string]string{"deviceId": id, "token": token}, nil
}

func (s *Server) unpair(_ http.ResponseWriter, _ *http.Request, deviceID string) (any, error) {
	_, err := s.Store.Revoke(deviceID, time.Now())
	return nil, err
}

func (s *Server) codes(_ http.ResponseWriter, r *http.Request, _ string) (any, error) {
	var in struct{ Count int }
	if err := decode(r, &in); err != nil {
		return nil, err
	}
	// The codes go to paper only, never back to the tablet.
	printed, err := s.Station.PrintCodes(in.Count)
	if err != nil {
		return nil, err
	}
	return map[string]int{"printed": printed}, nil
}

// queryClock reads the tablet's time from the address of a GET request.
func queryClock(r *http.Request) (clock, error) {
	q := r.URL.Query()
	at, _ := strconv.ParseInt(q.Get("at"), 10, 64)
	offset, _ := strconv.Atoi(q.Get("offset"))
	c := clock{At: at, Zone: q.Get("zone"), UTCOffsetSeconds: offset}
	return c, c.check()
}

func (s *Server) state(_ http.ResponseWriter, r *http.Request, deviceID string) (any, error) {
	c, err := queryClock(r)
	if err != nil {
		return nil, err
	}
	view, err := s.Station.State(deviceID, order.BusinessDayStart(c.now(), c.location()), r.URL.Query().Get("check") == "true")
	if err != nil {
		return nil, err
	}
	out := stateView{View: view}
	if s.App != nil {
		out.App = &s.App.Release
	}
	return out, nil
}

// draft is the part of a tablet's order that the station needs to lay it out.
type draft struct {
	Name         string        `json:"name"`
	Plates       []order.Plate `json:"plates"`
	CustomerCopy bool          `json:"customerCopy"`
}

// clean validates what a tablet sent. Limits on the order as a whole are
// checked when it is made printable.
func (d *draft) clean() error {
	bad := invalid("That order has contents the station doesn't accept.")
	if len(d.Name) > 4096 || len(d.Plates) > 100 {
		return bad
	}
	choice := func(name string) bool {
		clean, err := order.ParseChoiceName(name)
		return err == nil && clean == name
	}
	lines := 0
	for i := range d.Plates {
		p := &d.Plates[i]
		lines += len(p.Lines)
		if lines > 200 || len(p.Sides) > order.MaxChoices {
			return bad
		}
		for j := range p.Lines {
			line := &p.Lines[j]
			if !choice(line.Protein) {
				return bad
			}
			for _, topping := range line.Without {
				if !topping.Valid() {
					return bad
				}
			}
			line.Without = order.CanonicalToppings(line.Without)
		}
		for _, side := range p.Sides {
			if !choice(side) {
				return bad
			}
		}
	}
	return nil
}

// hash identifies the order's content, whatever the builder's plate IDs are.
func (d draft) hash() ([]byte, error) {
	plates := make([]order.Plate, len(d.Plates))
	copy(plates, d.Plates)
	for i := range plates {
		plates[i].ID = 0
	}
	d.Plates = plates
	data, err := json.Marshal(d)
	return auth.TokenHash(string(data)), err
}

func (s *Server) submit(_ http.ResponseWriter, r *http.Request, deviceID string) (any, error) {
	var in struct {
		draft
		clock
		DraftID   string `json:"draftId"`
		AttemptID string `json:"attemptId"`
	}
	if err := decode(r, &in); err != nil {
		return nil, err
	}
	if err := checkID(in.DraftID, in.AttemptID); err != nil {
		return nil, err
	}
	if err := in.clock.check(); err != nil {
		return nil, err
	}
	if err := in.draft.clean(); err != nil {
		return nil, err
	}
	hash, err := in.draft.hash()
	if err != nil {
		return nil, err
	}
	return s.Station.Submit(store.NewOrder{
		DeviceID: deviceID, DraftID: in.DraftID, AttemptID: in.AttemptID, ContentHash: hash,
		CustomerName: order.SubmittedCustomerName(in.Name), Plates: in.Plates, CustomerCopy: in.CustomerCopy,
		Now: in.now(), ZoneID: in.Zone, UTCOffset: in.UTCOffsetSeconds,
	})
}

func (s *Server) preview(_ http.ResponseWriter, r *http.Request, _ string) (any, error) {
	var in struct {
		draft
		clock
	}
	if err := decode(r, &in); err != nil {
		return nil, err
	}
	if err := in.clock.check(); err != nil {
		return nil, err
	}
	if err := in.draft.clean(); err != nil {
		return nil, err
	}
	return s.Station.Preview(order.SubmittedCustomerName(in.Name), in.Plates, in.CustomerCopy,
		in.now(), in.Zone, in.UTCOffsetSeconds)
}

func (s *Server) recent(_ http.ResponseWriter, _ *http.Request, deviceID string) (any, error) {
	orders, err := s.Station.Recent(deviceID)
	if err != nil {
		return nil, err
	}
	return map[string]any{"orders": orders}, nil
}

// resolve settles a print request whose reply was lost.
func (s *Server) resolve(_ http.ResponseWriter, r *http.Request, _ string) (any, error) {
	var in struct {
		AttemptID string `json:"attemptId"`
	}
	if err := decode(r, &in); err != nil {
		return nil, err
	}
	if err := checkID(in.AttemptID); err != nil {
		return nil, err
	}
	if err := s.Station.Flush(); err != nil {
		return nil, err
	}
	attempt, ticket, err := s.Store.Resolve(in.AttemptID, time.Now())
	if err != nil {
		return nil, err
	}
	return map[string]any{"found": attempt != nil, "attempt": attempt, "ticket": ticket}, nil
}

func (s *Server) reprint(_ http.ResponseWriter, r *http.Request, deviceID string) (any, error) {
	var in struct {
		AttemptID     string `json:"attemptId"`
		CheckedOutput bool   `json:"checkedOutput"`
		CustomerCopy  bool   `json:"customerCopy"`
	}
	if err := decode(r, &in); err != nil {
		return nil, err
	}
	if err := checkID(r.PathValue("id"), in.AttemptID); err != nil {
		return nil, err
	}
	return s.Station.Reprint(deviceID, r.PathValue("id"), in.AttemptID, in.CheckedOutput, in.CustomerCopy)
}

func (s *Server) paper(_ http.ResponseWriter, r *http.Request, deviceID string) (any, error) {
	q := r.URL.Query()
	return s.Station.Paper(deviceID, r.PathValue("id"), q.Get("reprint") == "true", q.Get("customerCopy") == "true")
}

func (s *Server) acknowledge(_ http.ResponseWriter, r *http.Request, deviceID string) (any, error) {
	var in struct {
		CheckedOutput bool `json:"checkedOutput"`
	}
	if err := decode(r, &in); err != nil {
		return nil, err
	}
	if err := s.Station.Flush(); err != nil {
		return nil, err
	}
	return nil, s.Store.Acknowledge(deviceID, r.PathValue("id"), in.CheckedOutput, time.Now())
}

func (s *Server) test(_ http.ResponseWriter, r *http.Request, _ string) (any, error) {
	var in clock
	if err := decode(r, &in); err != nil {
		return nil, err
	}
	if err := in.check(); err != nil {
		return nil, err
	}
	return s.Station.TestPrint(in.now(), in.UTCOffsetSeconds)
}

func (s *Server) addChoice(_ http.ResponseWriter, r *http.Request, _ string) (any, error) {
	var in struct {
		Category order.Category
		Name     string
	}
	if err := decode(r, &in); err != nil {
		return nil, err
	}
	return s.Store.EditMenu(func(m order.Menu) (order.Menu, error) { return m.Add(in.Category, in.Name, store.NewID()) })
}

func (s *Server) renameChoice(_ http.ResponseWriter, r *http.Request, _ string) (any, error) {
	var in struct{ Name string }
	if err := decode(r, &in); err != nil {
		return nil, err
	}
	return s.Store.EditMenu(func(m order.Menu) (order.Menu, error) { return m.Rename(r.PathValue("id"), in.Name) })
}

func (s *Server) removeChoice(_ http.ResponseWriter, r *http.Request, _ string) (any, error) {
	return s.Store.EditMenu(func(m order.Menu) (order.Menu, error) { return m.Remove(r.PathValue("id")) })
}

func (s *Server) moveChoice(_ http.ResponseWriter, r *http.Request, _ string) (any, error) {
	var in struct{ Offset int }
	if err := decode(r, &in); err != nil {
		return nil, err
	}
	return s.Store.EditMenu(func(m order.Menu) (order.Menu, error) { return m.Move(r.PathValue("id"), in.Offset) })
}

func (s *Server) setQueue(_ http.ResponseWriter, r *http.Request, _ string) (any, error) {
	var in struct{ Enabled *bool }
	if err := decode(r, &in); err != nil {
		return nil, err
	}
	if in.Enabled == nil {
		return nil, invalid("That request doesn't say whether to show the queue.")
	}
	return nil, s.Store.SetQueueEnabled(*in.Enabled)
}

func ticketIDs(r *http.Request) ([]string, error) {
	var in struct{ TicketIDs []string }
	if err := decode(r, &in); err != nil {
		return nil, err
	}
	if len(in.TicketIDs) == 0 {
		return nil, invalid("That request is missing an identifier.")
	}
	return in.TicketIDs, checkID(in.TicketIDs...)
}

func (s *Server) markDone(_ http.ResponseWriter, r *http.Request, deviceID string) (any, error) {
	ids, err := ticketIDs(r)
	if err != nil {
		return nil, err
	}
	return nil, s.Store.MarkDone(deviceID, ids, time.Now())
}

func (s *Server) reopen(_ http.ResponseWriter, r *http.Request, _ string) (any, error) {
	ids, err := ticketIDs(r)
	if err != nil {
		return nil, err
	}
	return nil, s.Store.Reopen(ids)
}

func (s *Server) resetTally(_ http.ResponseWriter, _ *http.Request, deviceID string) (any, error) {
	if err := s.Station.Flush(); err != nil {
		return nil, err
	}
	return nil, s.Store.ResetTally(deviceID, time.Now())
}

func (s *Server) resetNumbers(_ http.ResponseWriter, _ *http.Request, deviceID string) (any, error) {
	if err := s.Station.Flush(); err != nil {
		return nil, err
	}
	return nil, s.Store.ResetNumbers(deviceID)
}

func (s *Server) sim(_ http.ResponseWriter, r *http.Request, _ string) (any, error) {
	var in struct{ Mode printer.Mode }
	if err := decode(r, &in); err != nil {
		return nil, err
	}
	if !in.Mode.Valid() {
		return nil, invalid("Unknown printer mode.")
	}
	s.Simulated.SetMode(in.Mode)
	s.Station.PrinterState()
	return nil, nil
}
