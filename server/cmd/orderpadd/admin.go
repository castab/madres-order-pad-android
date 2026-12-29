package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"time"

	"orderpad/internal/auth"
	"orderpad/internal/service"
	"orderpad/internal/station"
	"orderpad/internal/store"
)

// The admin interface is reachable only through the socket in the data
// directory. It is how a device is paired the first time, listed and revoked.

type adminService struct {
	station *station.Station
	store   *store.Store
	codes   *auth.Codes
	data    string
	log     *slog.Logger
}

type mintRequest struct{ Print bool }

type mintReply struct{ Code string }

type cancelReply struct{ Voided int }

type statusReply struct {
	Check string
	// SecondsLeft has one entry for each unused code. Codes are never shown.
	SecondsLeft []int
	Devices     []store.Device
}

type revokeRequest struct{ ID string }

type revokeReply struct{ SignedOut, Voided int }

type backupRequest struct{ Directory string }

func adminHandler(a *adminService) http.Handler {
	mux := http.NewServeMux()
	handle := func(pattern string, work func(*http.Request) (any, error)) {
		mux.HandleFunc(pattern, func(w http.ResponseWriter, r *http.Request) {
			reply, err := work(r)
			if err != nil {
				http.Error(w, err.Error(), http.StatusConflict)
				return
			}
			_ = json.NewEncoder(w).Encode(reply)
		})
	}
	handle("POST /mint", a.mint)
	handle("POST /cancel", a.cancel)
	handle("GET /status", a.status)
	handle("POST /revoke", a.revoke)
	handle("POST /backup", a.backup)
	return mux
}

func (a *adminService) mint(r *http.Request) (any, error) {
	var in mintRequest
	if err := json.NewDecoder(r.Body).Decode(&in); err != nil {
		return nil, err
	}
	make := a.station.NewCode
	if in.Print {
		make = a.station.PrintCodeInTurn
	}
	code, err := make()
	if err != nil && in.Print {
		return nil, fmt.Errorf("%w (use -no-print to show a code here instead)", err)
	}
	if err != nil {
		return nil, err
	}
	a.log.Info("sign-in code made", "printed", in.Print)
	return mintReply{Code: auth.Joined(a.station.Check, code)}, nil
}

func (a *adminService) cancel(*http.Request) (any, error) {
	reply := cancelReply{Voided: a.codes.VoidAll()}
	a.log.Info("sign-in codes cancelled", "codes", reply.Voided)
	return reply, nil
}

func (a *adminService) status(*http.Request) (any, error) {
	devices, err := a.store.Devices()
	if err != nil {
		return nil, err
	}
	reply := statusReply{Check: auth.Group(a.station.Check), Devices: devices}
	for _, left := range a.codes.Outstanding() {
		reply.SecondsLeft = append(reply.SecondsLeft, int(left.Seconds()))
	}
	return reply, nil
}

func (a *adminService) revoke(r *http.Request) (any, error) {
	var in revokeRequest
	if err := json.NewDecoder(r.Body).Decode(&in); err != nil {
		return nil, err
	}
	signedOut, err := a.store.Revoke(in.ID, time.Now())
	if err != nil {
		return nil, err
	}
	reply := revokeReply{SignedOut: int(signedOut)}
	if in.ID == "all" {
		reply.Voided = a.codes.VoidAll()
	} else if signedOut == 0 {
		return nil, errors.New("no paired device has that ID")
	}
	a.log.Info("access revoked", "devices", reply.SignedOut, "codes", reply.Voided)
	return reply, nil
}

// backup writes the database and the certificate, which is everything needed to
// rebuild the station without pairing the tablets again.
func (a *adminService) backup(r *http.Request) (any, error) {
	var in backupRequest
	if err := json.NewDecoder(r.Body).Decode(&in); err != nil {
		return nil, err
	}
	// Mkdir, not MkdirAll: never write into an existing backup.
	if err := os.Mkdir(in.Directory, 0o700); err != nil {
		return nil, err
	}
	if err := a.store.Backup(filepath.Join(in.Directory, service.DatabaseName)); err != nil {
		return nil, err
	}
	for _, name := range []string{"cert.pem", "key.pem"} {
		content, err := os.ReadFile(filepath.Join(a.data, name))
		if err != nil {
			return nil, err
		}
		if err := os.WriteFile(filepath.Join(in.Directory, name), content, 0o600); err != nil {
			return nil, err
		}
	}
	return struct{}{}, nil
}

// call sends one request to the running station.
func call(data, method, path string, in, out any) error {
	socket := filepath.Join(data, socketName)
	client := &http.Client{
		Timeout: 3 * time.Minute,
		Transport: &http.Transport{
			DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
				return (&net.Dialer{}).DialContext(ctx, "unix", socket)
			},
		},
	}
	body, err := json.Marshal(in)
	if err != nil {
		return err
	}
	request, err := http.NewRequest(method, "http://orderpadd"+path, bytes.NewReader(body))
	if err != nil {
		return err
	}
	response, err := client.Do(request)
	if err != nil {
		return fmt.Errorf("can't reach a running station in %q (is it started, with the same -data?): %w", data, err)
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		message, _ := io.ReadAll(io.LimitReader(response.Body, 4096))
		return errors.New(string(bytes.TrimSpace(message)))
	}
	return json.NewDecoder(response.Body).Decode(out)
}

func access(action string, args []string) error {
	set, data := flags("access " + action)
	noPrint := set.Bool("no-print", false, "show the code here instead of printing a slip")
	if err := set.Parse(args); err != nil {
		return err
	}
	switch {
	case action == "mint" && set.NArg() == 0:
		var reply mintReply
		if err := call(*data, "POST", "/mint", mintRequest{Print: !*noPrint}, &reply); err != nil {
			return err
		}
		fmt.Println("Code:", reply.Code)
		fmt.Println("It signs in one tablet, once, within 5 minutes. Any code before it no longer works.")
	case action == "cancel" && set.NArg() == 0:
		var reply cancelReply
		if err := call(*data, "POST", "/cancel", struct{}{}, &reply); err != nil {
			return err
		}
		fmt.Printf("Cancelled %d unused code(s). Tablets stay signed in.\n", reply.Voided)
	case action == "status" && set.NArg() == 0:
		var reply statusReply
		if err := call(*data, "GET", "/status", nil, &reply); err != nil {
			return err
		}
		fmt.Println("Station check:", reply.Check)
		fmt.Println("Unused codes: ", len(reply.SecondsLeft))
		for _, seconds := range reply.SecondsLeft {
			fmt.Printf("  expires in %d min\n", (seconds+59)/60)
		}
		fmt.Println("Paired tablets:", len(reply.Devices))
		for _, d := range reply.Devices {
			fmt.Printf("  %s  %q  paired %s, last seen %s\n", d.ID, d.Name,
				time.UnixMilli(d.CreatedAt).Format("2006-01-02 15:04"),
				time.UnixMilli(d.LastSeenAt).Format("2006-01-02 15:04"))
		}
	case action == "revoke" && set.NArg() == 1:
		var reply revokeReply
		if err := call(*data, "POST", "/revoke", revokeRequest{ID: set.Arg(0)}, &reply); err != nil {
			return err
		}
		fmt.Printf("Signed out %d tablet(s), cancelled %d unused code(s).\n", reply.SignedOut, reply.Voided)
	default:
		return errUsage
	}
	return nil
}

func backup(data, directory string) error {
	absolute, err := filepath.Abs(directory)
	if err != nil {
		return err
	}
	if err := call(data, "POST", "/backup", backupRequest{Directory: absolute}, &struct{}{}); err != nil {
		return err
	}
	fmt.Println("Backed up to", absolute)
	fmt.Println("It contains the station's private key: keep it somewhere private.")
	return nil
}
