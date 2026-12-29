package mobile

import (
	"bytes"
	"crypto/tls"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"testing"
	"time"
)

func begin(t *testing.T, dir string) *Host {
	t.Helper()
	h, err := Start(dir)
	if err != nil {
		t.Fatal(err)
	}
	return h
}

var client = &http.Client{Transport: &http.Transport{
	TLSClientConfig: &tls.Config{InsecureSkipVerify: true}, DisableKeepAlives: true,
}}

func call(t *testing.T, address, token, method, path string, body any) (int, map[string]any) {
	t.Helper()
	data, _ := json.Marshal(body)
	request, err := http.NewRequest(method, "https://"+address+path, bytes.NewReader(data))
	if err != nil {
		t.Fatal(err)
	}
	request.Header.Set("Authorization", "Bearer "+token)
	response, err := client.Do(request)
	if err != nil {
		return 0, nil
	}
	defer response.Body.Close()
	raw, _ := io.ReadAll(response.Body)
	var out map[string]any
	_ = json.Unmarshal(raw, &out)
	return response.StatusCode, out
}

func join(t *testing.T, address, code string) (status int, id, token string) {
	t.Helper()
	status, got := call(t, address, "", "POST", "/v1/pair", map[string]string{"code": code, "name": "Second"})
	id, _ = got["deviceId"].(string)
	token, _ = got["token"].(string)
	return
}

func order(attempt string) map[string]any {
	return map[string]any{
		"draftId": "d-" + attempt, "attemptId": attempt, "at": time.Now().UnixMilli(), "zone": "America/Chicago",
		"plates": []any{map[string]any{"id": 1, "lines": []any{map[string]any{"protein": "Asada", "quantity": 1}}}},
	}
}

func freePort(t *testing.T) int {
	t.Helper()
	l, err := net.Listen("tcp", ":0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	return l.Addr().(*net.TCPAddr).Port
}

func TestAHostKeepsItsRecordsAndSignInsAcrossRestarts(t *testing.T) {
	dir := t.TempDir()
	h := begin(t, dir)
	if _, err := Start(dir); err == nil {
		t.Fatal("a second station started")
	}
	code, err := h.NewCode(60)
	if err != nil {
		t.Fatal(err)
	}
	_, _, token := join(t, h.Address(), code)

	if status, _ := call(t, h.Address(), token, "POST", "/v1/orders", order("a1")); status != 409 {
		t.Fatalf("an order without a printer: %d", status)
	}
	h.UseSimulatedPrinter()
	status, got := call(t, h.Address(), token, "POST", "/v1/orders", order("a2"))
	if status != 200 || got["ticket"].(map[string]any)["number"] != 1.0 {
		t.Fatalf("%d %v", status, got)
	}
	check := h.Check()
	h.Stop()

	h = begin(t, dir)
	defer h.Stop()
	status, got = call(t, h.Address(), token, "GET", "/v1/state?at=1797805500000&zone=UTC&offset=0", nil)
	if status != 200 || got["nextNumber"] != 2.0 || h.Check() != check {
		t.Fatalf("%d %v", status, got)
	}
	// Nothing prints until the printer is chosen again.
	if kind := got["printer"].(map[string]any)["kind"]; kind != nil {
		t.Errorf("printer is %v", kind)
	}
}

func TestACodeStopsWorkingWhenItIsNoLongerShown(t *testing.T) {
	h := begin(t, t.TempDir())
	defer h.Stop()
	first, _ := h.NewCode(60)
	second, _ := h.NewCode(60)
	if status, _, _ := join(t, h.Address(), first); status != 403 {
		t.Errorf("a replaced code: %d", status)
	}
	if !h.CodeUnused() {
		t.Error("the new code isn't waiting")
	}
	if status, _, _ := join(t, h.Address(), second); status != 200 || h.CodeUnused() {
		t.Errorf("the code shown: %d, unused %v", status, h.CodeUnused())
	}
	cancelled, _ := h.NewCode(60)
	h.CancelCode()
	if status, _, _ := join(t, h.Address(), cancelled); status != 403 {
		t.Errorf("a cancelled code: %d", status)
	}
	// By itself, even if the app does nothing.
	expired, _ := h.NewCode(1)
	time.Sleep(1200 * time.Millisecond)
	if status, _, _ := join(t, h.Address(), expired); status != 403 || h.CodeUnused() {
		t.Errorf("an expired code: %d", status)
	}
}

func TestOthersReachItOnlyWhileItShares(t *testing.T) {
	h := begin(t, t.TempDir())
	defer h.Stop()
	if !strings.HasPrefix(h.Address(), "127.0.0.1:") {
		t.Fatalf("open to the network at %s", h.Address())
	}
	port := freePort(t)
	shared := fmt.Sprintf("127.0.0.1:%d", port)
	if status, _ := call(t, shared, "", "GET", "/v1/health", nil); status != 0 {
		t.Fatal("shared from the start")
	}
	if err := h.Share(port); err != nil {
		t.Fatal(err)
	}
	code, _ := h.NewCode(60)
	_, id, token := join(t, shared, code)
	const state = "/v1/state?at=1797805500000&zone=UTC&offset=0"
	if status, _ := call(t, shared, token, "GET", state, nil); status != 200 {
		t.Fatalf("signed in: %d", status)
	}
	if list, err := h.Devices(); err != nil || !strings.Contains(list, id) || !strings.Contains(list, `"Second"`) {
		t.Errorf("devices: %s %v", list, err)
	}
	h.StopSharing()
	if status, _ := call(t, shared, token, "GET", state, nil); status != 0 {
		t.Error("still shared")
	}
	// Still signed in when it shares again, until signed out.
	if err := h.Share(port); err != nil {
		t.Fatal(err)
	}
	if status, _ := call(t, shared, token, "GET", state, nil); status != 200 {
		t.Errorf("after sharing again: %d", status)
	}
	if err := h.SignOut(id); err != nil {
		t.Fatal(err)
	}
	if status, _ := call(t, shared, token, "GET", state, nil); status != 401 {
		t.Errorf("signed out: %d", status)
	}
}

func TestPrinterAddresses(t *testing.T) {
	for typed, want := range map[string]string{
		" 192.168.1.50 ": "192.168.1.50:9100", "printer.lan": "printer.lan:9100", "10.0.0.5:9101": "10.0.0.5:9101",
		"fe80::1": "[fe80::1]:9100", "": "", "two words": "", "host:0": "", "http://x": "", "a/b": "", "x@y": "",
	} {
		if got, err := PrinterAddress(typed); got != want || (err == nil) != (want != "") {
			t.Errorf("%q: %q %v, want %q", typed, got, err, want)
		}
	}
}
