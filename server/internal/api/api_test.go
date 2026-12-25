package api_test

import (
	"bytes"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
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

type rig struct {
	t       *testing.T
	server  *httptest.Server
	client  *http.Client
	codes   *auth.Codes
	store   *store.Store
	station *station.Station
	printer *printer.Simulated
	logs    *bytes.Buffer
	token   string
}

// newRig serves the API over TLS with a real station identity, and connects the
// way the app does: by comparing the station check, not a certificate authority.
func newRig(t *testing.T, options ...func(*api.Server)) *rig {
	t.Helper()
	dir := t.TempDir()
	identity, err := auth.LoadIdentity(dir)
	if err != nil {
		t.Fatal(err)
	}
	records, err := store.Open(filepath.Join(dir, "station.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { records.Close() })
	simulated := printer.NewSimulated()
	simulated.Delay = 0
	codes := &auth.Codes{}
	logs := &bytes.Buffer{}
	s := &api.Server{
		Station: &station.Station{Store: records, Printer: simulated, Codes: codes, Check: identity.Check},
		Store:   records, Codes: codes, Limiter: &auth.Limiter{}, Simulated: simulated,
		Log: slog.New(slog.NewTextHandler(logs, nil)), Version: "test",
	}
	for _, option := range options {
		option(s)
	}
	server := httptest.NewUnstartedServer(s.Handler())
	server.TLS = &tls.Config{Certificates: []tls.Certificate{identity.Certificate}}
	server.StartTLS()
	t.Cleanup(server.Close)
	client := &http.Client{Transport: &http.Transport{TLSClientConfig: &tls.Config{
		InsecureSkipVerify: true, // replaced by the check below
		VerifyConnection: func(state tls.ConnectionState) error {
			return matches(state.PeerCertificates[0], identity.Check)
		},
	}}}
	return &rig{t: t, server: server, client: client, codes: codes, store: records, station: s.Station, printer: simulated, logs: logs}
}

func matches(certificate *x509.Certificate, want string) error {
	got, err := auth.StationCheck(certificate.RawSubjectPublicKeyInfo)
	if err != nil || got != want {
		return errors.New("station check mismatch")
	}
	return nil
}

type reply struct {
	status int
	body   map[string]any
	raw    string
	header http.Header
}

func (r reply) error() (code, message string) {
	e, _ := r.body["error"].(map[string]any)
	code, _ = e["code"].(string)
	message, _ = e["message"].(string)
	return
}

func (r *rig) do(method, path string, body any) reply {
	r.t.Helper()
	var content io.Reader
	switch b := body.(type) {
	case nil:
	case string:
		content = strings.NewReader(b)
	default:
		data, err := json.Marshal(b)
		if err != nil {
			r.t.Fatal(err)
		}
		content = bytes.NewReader(data)
	}
	request, err := http.NewRequest(method, r.server.URL+path, content)
	if err != nil {
		r.t.Fatal(err)
	}
	if r.token != "" {
		request.Header.Set("Authorization", "Bearer "+r.token)
	}
	response, err := r.client.Do(request)
	if err != nil {
		r.t.Fatal(err)
	}
	defer response.Body.Close()
	raw, _ := io.ReadAll(response.Body)
	out := reply{status: response.StatusCode, raw: string(raw), header: response.Header}
	_ = json.Unmarshal(raw, &out.body)
	return out
}

func (r *rig) want(status int, method, path string, body any) reply {
	r.t.Helper()
	got := r.do(method, path, body)
	if got.status != status {
		r.t.Fatalf("%s %s: %d %s, want %d", method, path, got.status, got.raw, status)
	}
	return got
}

func (r *rig) pair() {
	r.t.Helper()
	codes, err := r.codes.Mint(1)
	if err != nil {
		r.t.Fatal(err)
	}
	got := r.want(200, "POST", "/v1/pair", map[string]string{"code": codes[0], "name": "Counter"})
	r.token = got.body["token"].(string)
}

var at = time.Date(2026, 12, 20, 18, 0, 0, 0, time.UTC).UnixMilli()

func order(draft, attempt string) map[string]any {
	return map[string]any{
		"draftId": draft, "attemptId": attempt, "name": "josé secretname", "customerCopy": true,
		"plates": []any{map[string]any{"id": 1, "sides": []string{"Grilled onions"},
			"lines": []any{map[string]any{"protein": "Asada", "quantity": 2, "without": []string{"ONION"}}}}},
		"at": at, "zone": "America/Chicago", "utcOffsetSeconds": -21600,
	}
}

const clockQuery = "?at=1797789600000&zone=America%2FChicago&offset=-21600"

func TestNothingWorksWithoutSigningIn(t *testing.T) {
	r := newRig(t)
	r.want(200, "GET", "/v1/health", nil)
	for _, call := range [][2]string{
		{"GET", "/v1/state" + clockQuery}, {"GET", "/v1/orders"}, {"POST", "/v1/orders"}, {"POST", "/v1/codes"},
		{"POST", "/v1/unpair"}, {"POST", "/v1/printer/test"}, {"POST", "/v1/menu/choices"},
		{"DELETE", "/v1/menu/choices/x"}, {"POST", "/v1/numbers/reset"}, {"POST", "/v1/sim"},
		{"GET", "/v1/orders/x/paper"}, {"POST", "/v1/preview"}, {"POST", "/v1/orders/resolve"},
		{"PUT", "/v1/queue"}, {"GET", "/v1/events" + clockQuery}, {"POST", "/v1/queue/done"}, {"POST", "/v1/queue/reopen"},
		{"GET", "/v1/app/apk"},
	} {
		for _, token := range []string{"", "made-up"} {
			r.token = token
			if got := r.do(call[0], call[1], nil); got.status != 401 {
				t.Errorf("%s %s with %q: %d", call[0], call[1], token, got.status)
			}
		}
	}
	if len(r.printer.Jobs()) != 0 {
		t.Fatal("something printed")
	}
}

func TestPairingSpendsACodeAndUnpairingEndsIt(t *testing.T) {
	r := newRig(t)
	codes, _ := r.codes.Mint(1)
	got := r.want(200, "POST", "/v1/pair", map[string]string{"code": codes[0], "name": "Counter"})
	r.want(403, "POST", "/v1/pair", map[string]string{"code": codes[0]})
	r.token = got.body["token"].(string)
	r.want(200, "GET", "/v1/state"+clockQuery, nil)
	r.want(200, "POST", "/v1/unpair", nil)
	r.want(401, "GET", "/v1/state"+clockQuery, nil)
	if devices, _ := r.store.Devices(); len(devices) != 0 {
		t.Fatal(devices)
	}
	if strings.Contains(r.logs.String(), codes[0]) || strings.Contains(r.logs.String(), r.token) {
		t.Fatal("a secret was logged")
	}
}

func TestGuessingCodesIsRateLimited(t *testing.T) {
	r := newRig(t)
	for range 5 {
		r.want(403, "POST", "/v1/pair", map[string]string{"code": "AAAAAAAAAA"})
	}
	codes, _ := r.codes.Mint(1)
	got := r.want(429, "POST", "/v1/pair", map[string]string{"code": codes[0]})
	if got.header.Get("Retry-After") == "" {
		t.Error("no Retry-After")
	}
}

func TestOrderingEndToEnd(t *testing.T) {
	r := newRig(t)
	r.pair()

	preview := r.want(200, "POST", "/v1/preview", order("", ""))
	if !strings.Contains(preview.raw, `"type":"line"`) || !strings.Contains(preview.raw, "JOSÉ SECRETNAME") {
		t.Fatal(preview.raw)
	}

	first := r.want(200, "POST", "/v1/orders", order("draft-1", "attempt-1"))
	ticket := first.body["ticket"].(map[string]any)
	outcome := first.body["outcome"].(map[string]any)
	if ticket["number"] != 1.0 || ticket["customerName"] != "Josésecretname" && ticket["customerName"] != "José secretname" ||
		outcome["status"] != "accepted" || outcome["simulated"] != true || first.body["replay"] != false {
		t.Fatal(first.raw)
	}
	again := r.want(200, "POST", "/v1/orders", order("draft-1", "attempt-1"))
	if again.body["replay"] != true || len(r.printer.Jobs()) != 1 {
		t.Fatal(again.raw)
	}

	state := r.want(200, "GET", "/v1/state"+clockQuery, nil)
	if state.body["nextNumber"] != 2.0 || state.body["today"].(map[string]any)["tacos"] != 2.0 ||
		state.body["printer"].(map[string]any)["kind"] != "SIMULATED" {
		t.Fatal(state.raw)
	}

	id := ticket["id"].(string)
	paper := r.want(200, "GET", "/v1/orders/"+id+"/paper?reprint=true", nil)
	if !strings.Contains(paper.raw, "REPRINT") {
		t.Fatal(paper.raw)
	}
	r.want(200, "POST", "/v1/orders/"+id+"/reprint", map[string]any{"attemptId": "attempt-2"})
	if len(r.printer.Jobs()) != 2 {
		t.Fatal("no reprint")
	}
	recent := r.want(200, "GET", "/v1/orders", nil).body["orders"].([]any)
	if len(recent) != 1 || recent[0].(map[string]any)["ticket"].(map[string]any)["id"] != id ||
		len(recent[0].(map[string]any)["attempts"].([]any)) != 2 {
		t.Fatal(recent)
	}
	if strings.Contains(strings.ToLower(r.logs.String()), "secretname") {
		t.Fatal("a customer name was logged:\n" + r.logs.String())
	}
}

func TestAnUnknownOutcomeAndALostRequest(t *testing.T) {
	r := newRig(t)
	r.pair()
	r.want(200, "POST", "/v1/sim", map[string]string{"mode": "DIES_MID_SEND"})
	r.want(200, "POST", "/v1/orders", order("draft-1", "attempt-1"))
	r.want(200, "POST", "/v1/sim", map[string]string{"mode": "READY"})
	_, message := r.want(409, "POST", "/v1/orders", order("draft-2", "attempt-2")).error()
	if message != "Check the printed output first." {
		t.Fatal(message)
	}
	r.want(409, "POST", "/v1/attempts/attempt-1/acknowledge", map[string]bool{"checkedOutput": false})
	r.want(200, "POST", "/v1/attempts/attempt-1/acknowledge", map[string]bool{"checkedOutput": true})

	lost := r.want(200, "POST", "/v1/orders/resolve", map[string]string{"attemptId": "attempt-3"})
	if lost.body["found"] != false {
		t.Fatal(lost.raw)
	}
	r.want(409, "POST", "/v1/orders", order("draft-2", "attempt-3"))
	found := r.want(200, "POST", "/v1/orders/resolve", map[string]string{"attemptId": "attempt-1"})
	if found.body["found"] != true {
		t.Fatal(found.raw)
	}
	// Signed in again, the tablet is a new device and must still hear the truth.
	r.pair()
	again := r.want(200, "POST", "/v1/orders/resolve", map[string]string{"attemptId": "attempt-1"})
	if again.body["found"] != true {
		t.Fatal(again.raw)
	}
}

func TestBadRequestsAreRefused(t *testing.T) {
	r := newRig(t)
	r.pair()
	for name, change := range map[string]func(map[string]any){
		"no draft id":  func(o map[string]any) { o["draftId"] = "" },
		"no time":      func(o map[string]any) { delete(o, "at") },
		"odd topping":  func(o map[string]any) { o["plates"] = plates("Asada", "CHEESE") },
		"long protein": func(o map[string]any) { o["plates"] = plates(strings.Repeat("a", 41), "ONION") },
		"control byte": func(o map[string]any) { o["plates"] = plates("Asa\x1bda", "ONION") },
	} {
		body := order("draft-1", "attempt-1")
		change(body)
		if got := r.do("POST", "/v1/orders", body); got.status != 400 {
			t.Errorf("%s: %d %s", name, got.status, got.raw)
		}
	}
	r.want(400, "POST", "/v1/orders", "{not json")
	r.want(400, "POST", "/v1/orders", `{"name":"`+strings.Repeat("a", 70<<10)+`"}`)
	r.want(400, "GET", "/v1/state", nil)
	empty := order("draft-1", "attempt-1")
	empty["plates"] = []any{}
	if _, message := r.want(409, "POST", "/v1/orders", empty).error(); message != "Tap a protein to start your order." {
		t.Error(message)
	}
	if len(r.printer.Jobs()) != 0 {
		t.Fatal("something printed")
	}
}

func plates(protein, topping string) []any {
	return []any{map[string]any{"lines": []any{
		map[string]any{"protein": protein, "quantity": 1, "without": []string{topping}},
	}}}
}

func TestMenuTallyAndCodes(t *testing.T) {
	r := newRig(t)
	r.pair()
	menu := r.want(200, "POST", "/v1/menu/choices", map[string]string{"category": "PROTEIN", "name": "Lengua"})
	proteins := menu.body["proteins"].([]any)
	id := proteins[len(proteins)-1].(map[string]any)["id"].(string)
	r.want(200, "POST", "/v1/menu/choices/"+id+"/move", map[string]int{"offset": -1})
	r.want(200, "PATCH", "/v1/menu/choices/"+id, map[string]string{"name": "Tongue"})
	r.want(409, "PATCH", "/v1/menu/choices/"+id, map[string]string{"name": "asada"})
	r.want(200, "DELETE", "/v1/menu/choices/"+id, nil)

	r.want(200, "POST", "/v1/orders", order("draft-1", "attempt-1"))
	r.want(200, "POST", "/v1/tally/reset", nil)
	r.want(200, "POST", "/v1/numbers/reset", nil)
	state := r.want(200, "GET", "/v1/state"+clockQuery, nil)
	if state.body["nextNumber"] != 1.0 || state.body["today"].(map[string]any)["tacos"] != 0.0 {
		t.Fatal(state.raw)
	}

	before := len(r.printer.Jobs())
	codes := r.want(200, "POST", "/v1/codes", map[string]int{"count": 2})
	if strings.TrimSpace(codes.raw) != `{"printed":2}` || len(r.printer.Jobs()) != before+2 {
		t.Fatal(codes.raw)
	}
	r.want(200, "POST", "/v1/printer/test", map[string]any{"at": at, "zone": "America/Chicago", "utcOffsetSeconds": -21600})
}
