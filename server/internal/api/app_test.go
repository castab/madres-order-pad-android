package api_test

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"os"
	"path/filepath"
	"testing"

	"orderpad/internal/api"
)

// writeApp puts a package and its description in a new directory.
func writeApp(t *testing.T, content, hashOf string) string {
	t.Helper()
	dir := t.TempDir()
	sum := sha256.Sum256([]byte(hashOf))
	info, err := json.Marshal(map[string]any{
		"versionCode": 21, "versionName": "2.0.0", "sha256": hex.EncodeToString(sum[:]),
	})
	if err != nil {
		t.Fatal(err)
	}
	for name, data := range map[string][]byte{"app.apk": []byte(content), "app.json": info} {
		if err := os.WriteFile(filepath.Join(dir, name), data, 0o600); err != nil {
			t.Fatal(err)
		}
	}
	return dir
}

func TestAStationWithNoAppOffersNone(t *testing.T) {
	r := newRig(t)
	r.pair()
	if _, offered := r.want(200, "GET", "/v1/state"+clockQuery, nil).body["app"]; offered {
		t.Fatal("an app was offered")
	}
	got := r.want(404, "GET", "/v1/app/apk", nil)
	if code, _ := got.error(); code != "refused" {
		t.Fatalf("code %q", code)
	}
}

func TestSignedInTabletsGetTheApp(t *testing.T) {
	const content = "a pretend package \x00\x01\x02"
	app, err := api.LoadApp(writeApp(t, content, content))
	if err != nil {
		t.Fatal(err)
	}
	r := newRig(t, func(s *api.Server) { s.App = app })
	for _, token := range []string{"", "made-up"} {
		r.token = token
		r.want(401, "GET", "/v1/app/apk", nil)
	}

	r.pair()
	offered, _ := r.want(200, "GET", "/v1/state"+clockQuery, nil).body["app"].(map[string]any)
	sum := sha256.Sum256([]byte(content))
	if offered["versionCode"] != 21.0 || offered["versionName"] != "2.0.0" ||
		offered["size"] != float64(len(content)) || offered["sha256"] != hex.EncodeToString(sum[:]) {
		t.Fatalf("offered %v", offered)
	}
	got := r.want(200, "GET", "/v1/app/apk", nil)
	if got.raw != content {
		t.Fatalf("sent %q", got.raw)
	}
	if kind := got.header.Get("Content-Type"); kind != "application/vnd.android.package-archive" {
		t.Fatalf("sent as %q", kind)
	}
}

func TestAPackageThatDoesNotMatchItsDescriptionIsNotLoaded(t *testing.T) {
	if _, err := api.LoadApp(writeApp(t, "half a pack", "half a package")); err == nil {
		t.Fatal("loaded a damaged package")
	}
	if _, err := api.LoadApp(t.TempDir()); err == nil {
		t.Fatal("loaded nothing")
	}
}
