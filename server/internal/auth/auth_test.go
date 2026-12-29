package auth

import (
	"crypto/x509"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestCodesWorkOnceAndExpire(t *testing.T) {
	now := time.Now()
	codes := &Codes{Now: func() time.Time { return now }}
	var minted []string
	for range 3 {
		code, err := codes.Mint()
		if err != nil {
			t.Fatal(err)
		}
		minted = append(minted, code)
		if len(code) != 10 || strings.Trim(code, Alphabet) != "" {
			t.Fatalf("odd code %q", code)
		}
	}
	// Typed with the dash, spaces and lowercase.
	if !codes.Redeem(" " + strings.ToLower(Group(minted[0]))) {
		t.Fatal("a good code was refused")
	}
	if codes.Redeem(minted[0]) {
		t.Fatal("a code worked twice")
	}
	now = now.Add(CodeLifetime - time.Second)
	if !codes.Redeem(minted[1]) {
		t.Fatal("expired too soon")
	}
	now = now.Add(time.Second)
	if codes.Redeem(minted[2]) {
		t.Fatal("an expired code worked")
	}
}

func TestCodeLimits(t *testing.T) {
	codes := &Codes{}
	for range OutstandingLimit {
		if _, err := codes.Mint(); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := codes.Mint(); err == nil {
		t.Error("minted past the outstanding limit")
	}
	if n := codes.VoidAll(); n != OutstandingLimit {
		t.Errorf("voided %d", n)
	}
	if _, err := codes.Mint(); err != nil {
		t.Error(err)
	}
}

func TestGuessingIsLimited(t *testing.T) {
	now := time.Now()
	limiter := &Limiter{Now: func() time.Time { return now }}
	for range perAddressMax {
		if ok, _ := limiter.Reserve("a"); !ok {
			t.Fatal("refused too early")
		}
	}
	ok, wait := limiter.Reserve("a")
	if ok || wait <= 0 || wait > window {
		t.Fatal(ok, wait)
	}
	if ok, _ := limiter.Reserve("b"); !ok {
		t.Fatal("one address blocked another")
	}
	limiter.Succeeded("a")
	if ok, _ := limiter.Reserve("a"); !ok {
		t.Fatal("success didn't clear the count")
	}
	// Many addresses together reach the station-wide limit.
	for i := range overallMax {
		limiter.Reserve(string(rune('A' + i)))
	}
	if ok, _ := limiter.Reserve("new"); ok {
		t.Fatal("no overall limit")
	}
	now = now.Add(window)
	if ok, _ := limiter.Reserve("new"); !ok {
		t.Fatal("the limit never lifts")
	}
}

func TestTheIdentityIsKept(t *testing.T) {
	dir := t.TempDir()
	first, err := LoadIdentity(dir)
	if err != nil {
		t.Fatal(err)
	}
	second, err := LoadIdentity(dir)
	if err != nil {
		t.Fatal(err)
	}
	if first.Check != second.Check || len(first.Check) != 8 || strings.Trim(first.Check, Alphabet) != "" {
		t.Fatal(first.Check, second.Check)
	}
	leaf, err := x509.ParseCertificate(first.Certificate.Certificate[0])
	if err != nil {
		t.Fatal(err)
	}
	if again, _ := StationCheck(leaf.RawSubjectPublicKeyInfo); again != first.Check {
		t.Fatal("the check doesn't follow from the public key")
	}
	other, err := LoadIdentity(t.TempDir())
	if err != nil || other.Check == first.Check {
		t.Fatal("two stations share a check", err)
	}
	// Half an identity is not silently replaced.
	if err := os.Remove(filepath.Join(dir, "key.pem")); err != nil {
		t.Fatal(err)
	}
	if _, err := LoadIdentity(dir); err == nil {
		t.Fatal("replaced a lost key")
	}
}

// The app computes the same check; this value pins the algorithm for both.
func TestStationCheckKnownValue(t *testing.T) {
	got, err := StationCheck([]byte("orderpad test public key"))
	if err != nil {
		t.Fatal(err)
	}
	t.Log("check:", got)
	if got != knownCheck {
		t.Fatalf("got %s, want %s", got, knownCheck)
	}
}

// Independently computed with Python hashlib.
const knownCheck = "A59UGYZA"

// The app's NearbyTest has the same vector.
func TestStationIDIsTheStartOfTheRememberedKey(t *testing.T) {
	if got := stationID([]byte("orderpad test key")); got != "69d2g1Qg6/+b/+6F" {
		t.Errorf("got %s", got)
	}
}
