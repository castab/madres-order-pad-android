package api

import (
	"bytes"
	"encoding/json"
	"fmt"
	"net/http"
	"sync"
	"time"

	"orderpad/internal/order"
)

const (
	// pingEvery tells a tablet the stream still works. The app gives up after
	// three of these pass in silence.
	pingEvery = 15 * time.Second
	// writeWithin is how long a tablet that stopped reading may hold its stream.
	writeWithin = 10 * time.Second
)

// streams is the open live streams, one per tablet.
type streams struct {
	mu     sync.Mutex
	closed bool
	each   map[string]chan struct{}
}

// open ends the tablet's earlier stream, which it has lost track of. ended is
// closed when this one must stop.
func (s *streams) open(deviceID string) (ended <-chan struct{}, release func(), ok bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.closed {
		return nil, nil, false
	}
	if s.each == nil {
		s.each = map[string]chan struct{}{}
	}
	if earlier := s.each[deviceID]; earlier != nil {
		close(earlier)
	}
	mine := make(chan struct{})
	s.each[deviceID] = mine
	return mine, func() {
		s.mu.Lock()
		defer s.mu.Unlock()
		if s.each[deviceID] == mine {
			delete(s.each, deviceID)
		}
	}, true
}

// CloseStreams ends every live stream and refuses new ones, so that stopping
// the station needn't wait for tablets that are only listening.
func (s *Server) CloseStreams() {
	s.streams.mu.Lock()
	defer s.streams.mu.Unlock()
	s.streams.closed = true
	for id, ended := range s.streams.each {
		close(ended)
		delete(s.streams.each, id)
	}
}

// joinedDevice is what the tablets are told of each other.
type joinedDevice struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

// events streams the queue, who is signed in and the printer's state as server-sent events: all of
// each at once, then all of it again whenever it changes. A tablet that lost its
// connection is up to date as soon as it has a new one.
func (s *Server) events(w http.ResponseWriter, r *http.Request) {
	const route = "GET /v1/events"
	deviceID, err := s.authenticate(r)
	if err != nil {
		s.reply(w, route, nil, err)
		return
	}
	c, err := queryClock(r)
	if err != nil {
		s.reply(w, route, nil, err)
		return
	}
	// Watching starts before the first read, so nothing falls between them.
	changes, stop := s.Store.Watch()
	defer stop()
	looks, stopLooking := s.Station.WatchPrinter()
	defer stopLooking()
	ended, release, ok := s.streams.open(deviceID)
	if !ok {
		s.reply(w, route, nil, failure{http.StatusServiceUnavailable, codeProblem, "The station is stopping."})
		return
	}
	defer release()

	started := time.Now()
	control := http.NewResponseController(w)
	// The limits of an ordinary request would cut this one off.
	if err := control.SetReadDeadline(time.Time{}); err != nil {
		s.reply(w, route, nil, err)
		return
	}
	header := w.Header()
	header.Set("Content-Type", "text/event-stream; charset=utf-8")
	header.Set("Cache-Control", "no-store")
	send := func(event string, data []byte) error {
		// Each write gets its own limit, lifted again while there is nothing to say.
		if err := control.SetWriteDeadline(time.Now().Add(writeWithin)); err != nil {
			return err
		}
		if _, err := fmt.Fprintf(w, "event: %s\ndata: %s\n\n", event, data); err != nil {
			return err
		}
		if err := control.Flush(); err != nil {
			return err
		}
		return control.SetWriteDeadline(time.Time{})
	}

	var last []byte
	update := func() (sent bool, err error) {
		// The tablet may have been signed out since. Only the ID it had counts.
		if id, err := s.authenticate(r); err != nil || id != deviceID {
			return false, errSignedOut
		}
		// The day turns by the tablet's clock, which this stream knows the start of.
		now := c.now().Add(time.Since(started))
		queue, err := s.Store.Queue(order.BusinessDayStart(now, c.location()))
		if err != nil {
			return false, err
		}
		data, err := json.Marshal(queue)
		if err != nil || bytes.Equal(data, last) {
			return false, err
		}
		last = data
		return true, send("queue", data)
	}

	var lastDevices []byte
	updateDevices := func() error {
		all, err := s.Store.Devices()
		if err != nil {
			return err
		}
		devices := make([]joinedDevice, len(all))
		for i, d := range all {
			devices[i] = joinedDevice{d.ID, d.Name}
		}
		data, err := json.Marshal(map[string]any{"devices": devices})
		if err != nil || bytes.Equal(data, lastDevices) {
			return err
		}
		lastDevices = data
		return send("devices", data)
	}

	var lastPrinter []byte
	updatePrinter := func() error {
		state, ok := s.Station.LastPrinterState()
		if !ok {
			return nil // a look at it is on its way
		}
		data, err := json.Marshal(state)
		if err != nil || bytes.Equal(data, lastPrinter) {
			return err
		}
		lastPrinter = data
		return send("printer", data)
	}

	s.Log.Info("live stream opened", "device", deviceID)
	if _, err = update(); err == nil {
		err = updatePrinter()
	}
	if err == nil {
		err = updateDevices()
	}
	ping := time.NewTicker(pingEvery)
	defer ping.Stop()
	for err == nil {
		select {
		case <-r.Context().Done():
			err = r.Context().Err()
		case <-ended:
			err = errStreamEnded
		case <-changes:
			if _, err = update(); err == nil {
				err = updateDevices()
			}
		case <-looks:
			err = updatePrinter()
		case <-ping.C:
			var sent bool
			if sent, err = update(); err == nil && !sent {
				err = send("ping", []byte("{}"))
			}
		}
	}
	s.Log.Info("live stream closed", "device", deviceID, "reason", err, "seconds", int(time.Since(started).Seconds()))
}
