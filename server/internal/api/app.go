package api

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"

	"orderpad/internal/station"
)

// AppRelease is the tablet app the station carries, as tablets are told of it.
type AppRelease struct {
	VersionCode int    `json:"versionCode"`
	VersionName string `json:"versionName"`
	Size        int64  `json:"size"`
	SHA256      string `json:"sha256"`
}

// App is a checked app package, ready to hand out.
type App struct {
	Release AppRelease
	path    string
}

// LoadApp reads the app package in dir. app.json says which version app.apk is
// and what it hashes to, so that a half-copied package is not handed out.
func LoadApp(dir string) (*App, error) {
	info, err := os.ReadFile(filepath.Join(dir, "app.json"))
	if err != nil {
		return nil, err
	}
	var release AppRelease
	if err := json.Unmarshal(info, &release); err != nil {
		return nil, fmt.Errorf("reading app.json: %w", err)
	}
	if release.VersionCode < 1 || release.VersionName == "" {
		return nil, errors.New("app.json doesn't say which version the app is")
	}
	path := filepath.Join(dir, "app.apk")
	file, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer file.Close()
	hash := sha256.New()
	size, err := io.Copy(hash, file)
	if err != nil {
		return nil, err
	}
	sum := hex.EncodeToString(hash.Sum(nil))
	if !strings.EqualFold(release.SHA256, sum) {
		return nil, errors.New("app.apk doesn't match app.json")
	}
	release.Size, release.SHA256 = size, sum
	return &App{Release: release, path: path}, nil
}

// stateView is the tablet's view with the app the station has for it, if any.
type stateView struct {
	station.View
	App *AppRelease `json:"app,omitempty"`
}

const downloadRoute = "GET /v1/app/apk"

// download sends the app package to a signed-in tablet.
func (s *Server) download(w http.ResponseWriter, r *http.Request) {
	started := time.Now()
	w.Header().Set("Cache-Control", "no-store")
	deviceID, err := s.authenticate(r)
	var file *os.File
	if err == nil {
		if s.App == nil {
			err = failure{http.StatusNotFound, codeRefused, "The station has no app to send."}
		} else {
			file, err = os.Open(s.App.path)
		}
	}
	status := http.StatusOK
	if err != nil {
		status = s.reply(w, downloadRoute, nil, err)
	} else {
		defer file.Close()
		w.Header().Set("Content-Type", "application/vnd.android.package-archive")
		http.ServeContent(w, r, "", time.Time{}, file)
	}
	s.Log.Info("request", "route", downloadRoute, "status", status, "device", deviceID,
		"ms", time.Since(started).Milliseconds())
}
