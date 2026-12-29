// Package announce lets tablets on the same network find the station by name
// (mDNS), as tablets that are stations of their own do. What it says is only a
// hint of where to look: a tablet still needs a sign-in code, and checks the
// station's key before it sends one.
package announce

import (
	"log/slog"
	"net"
	"net/netip"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode"
)

const (
	// lookEvery is how soon a tablet can find the station once it may join.
	lookEvery = time.Second
	// addressesEvery is how soon a new address is noticed.
	addressesEvery = 10 * time.Second
	// quiet is how long one answer does for everyone who asks.
	quiet = time.Second
	// sayings is how often a change is said, each time after twice the wait before.
	// Wi-Fi loses some of it, and a tablet may only start to listen later.
	sayings = 8
	// nameLength is the longest name that the app shows.
	nameLength = 30
)

var group = &net.UDPAddr{IP: net.IPv4(224, 0, 0, 251), Port: 5353}

// Station is what is announced: nothing secret, as anyone on the network hears it.
type Station struct {
	Name string
	ID   string
	// Address is where the station listens. Without an IP address, that is every network.
	Address *net.TCPAddr
}

// Start announces the station until stop is called. open reports whether a tablet
// can join right now. A network that can't be used is logged, and tried again.
func Start(about Station, open func() bool, log *slog.Logger) (stop func()) {
	about.Name = cleanName(about.Name)
	a := &announcer{Station: about, open: open, log: log, voices: map[place]*voice{}, told: map[place]string{}}
	ending, ended := make(chan struct{}), make(chan struct{})
	go func() {
		defer close(ended)
		a.run(ending)
	}()
	return sync.OnceFunc(func() {
		close(ending)
		<-ended
	})
}

func cleanName(name string) string {
	kept := strings.Map(func(r rune) rune {
		if unicode.IsPrint(r) {
			return r
		}
		return -1
	}, strings.ToValidUTF8(name, ""))
	runes := []rune(strings.TrimSpace(kept))
	return strings.TrimSpace(string(runes[:min(len(runes), nameLength)]))
}

// place is an address of this computer on one of its networks.
type place struct {
	network int
	prefix  netip.Prefix
}

type announcer struct {
	Station
	open   func() bool
	log    *slog.Logger
	voices map[place]*voice
	// told is what was last logged about each place, to say it once.
	told map[place]string
}

func (a *announcer) run(ending <-chan struct{}) {
	tick := time.NewTicker(lookEvery)
	defer tick.Stop()
	open := a.open()
	a.look(open)
	looked := time.Now()
	for {
		select {
		case <-ending:
			for _, v := range a.voices {
				v.leave(sharing, joinable)
			}
			return
		case <-tick.C:
		}
		for at, v := range a.voices {
			if err := v.repeat(time.Now()); err != nil {
				a.tell(at, "the station can't be announced on a network", err)
				v.conn.Close()
				delete(a.voices, at) // the next look tries again
			}
		}
		if now := a.open(); now != open {
			open = now
			if open {
				// Connections as old as the computer's start may have gone deaf since.
				a.renew()
			} else {
				for _, v := range a.voices {
					v.shut()
				}
			}
		}
		if time.Since(looked) >= addressesEvery {
			a.look(open)
			looked = time.Now()
		}
	}
}

// tell logs what became of a place, once and not every few seconds.
func (a *announcer) tell(at place, what string, err error) {
	reason := ""
	if err != nil {
		reason = err.Error()
	}
	if last, ok := a.told[at]; ok && last == reason {
		return
	}
	a.told[at] = reason
	if err != nil {
		a.log.Warn(what, "address", at.prefix.Addr().String(), "error", err)
	} else {
		a.log.Info(what, "name", a.Name, "address", at.prefix.Addr().String())
	}
}

// renew begins anew on every network, now that a tablet can join.
func (a *announcer) renew() {
	for at, v := range a.voices {
		v.conn.Close()
		delete(a.voices, at)
	}
	a.look(true)
}

// look starts on networks that are new and ends on those that are gone.
func (a *announcer) look(open bool) {
	found := places(a.Address.IP)
	for at, v := range a.voices {
		if !slices.Contains(found, at) {
			v.leave(sharing, joinable)
			delete(a.voices, at)
			delete(a.told, at)
		}
	}
	for _, at := range found {
		if a.voices[at] != nil {
			continue
		}
		v, err := speak(a.Station, at, open)
		if err != nil {
			a.tell(at, "the station can't be announced on a network", err)
			continue
		}
		a.voices[at] = v
		a.tell(at, "station announced", nil)
	}
}

// places lists where tablets can reach a station that listens on ip. Only private
// addresses count, so nothing is said to the internet.
func places(ip net.IP) []place {
	networks, err := net.Interfaces()
	if err != nil {
		return nil
	}
	const usable = net.FlagUp | net.FlagMulticast
	var out []place
	for _, network := range networks {
		if network.Flags&usable != usable || network.Flags&net.FlagLoopback != 0 {
			continue
		}
		addresses, err := network.Addrs()
		if err != nil {
			continue
		}
		for _, address := range addresses {
			prefix, err := netip.ParsePrefix(address.String())
			if err != nil || !prefix.Addr().Is4() || !prefix.Addr().IsPrivate() {
				continue
			}
			if ip == nil || ip.IsUnspecified() || ip.Equal(prefix.Addr().AsSlice()) {
				out = append(out, place{network.Index, prefix})
				break // one address of a network is enough to find the station
			}
		}
	}
	return out
}

// voice announces the station on one network and answers those who ask there.
type voice struct {
	about Station
	at    place
	conn  *net.UDPConn

	mu     sync.Mutex
	open   bool
	spoken time.Time
	// again is what to repeat, left more times, the next at due.
	again func()
	left  int
	due   time.Time
	wait  time.Duration
	// failed is why something couldn't be sent.
	failed error
}

func speak(about Station, at place, open bool) (*voice, error) {
	network, err := net.InterfaceByIndex(at.network)
	if err != nil {
		return nil, err
	}
	conn, err := net.ListenMulticastUDP("udp4", network, group)
	if err != nil {
		return nil, err
	}
	v := &voice{about: about, at: at, conn: conn, open: open}
	go v.answer()
	v.mu.Lock()
	defer v.mu.Unlock()
	v.start(v.say, sayings)
	if v.failed != nil {
		conn.Close()
		return nil, v.failed
	}
	return v, nil
}

// answer runs until the connection is closed.
func (v *voice) answer() {
	buffer := make([]byte, 9000)
	for {
		n, from, err := v.conn.ReadFromUDPAddrPort(buffer)
		if err != nil {
			return
		}
		// Questions from this computer's other networks arrive here as well.
		if !v.at.prefix.Contains(from.Addr().Unmap()) {
			continue
		}
		v.mu.Lock()
		if v.about.wants(buffer[:n], v.open) && time.Since(v.spoken) >= quiet {
			v.say()
		}
		v.mu.Unlock()
	}
}

// shut says that no tablet can join any more.
func (v *voice) shut() {
	v.mu.Lock()
	defer v.mu.Unlock()
	v.open = false
	v.start(func() { v.send(v.about.farewell(joinable)) }, 3)
}

// start says something now, and then again until it was said times over.
func (v *voice) start(what func(), times int) {
	v.again, v.left, v.wait = what, times-1, time.Second
	v.due = time.Now().Add(v.wait)
	what()
}

// repeat says again what is due, and returns why anything couldn't be sent.
func (v *voice) repeat(now time.Time) error {
	v.mu.Lock()
	defer v.mu.Unlock()
	// The clock that calls this isn't exact to the millisecond.
	if v.left > 0 && !now.Before(v.due.Add(-lookEvery/4)) {
		v.left--
		v.wait *= 2
		v.due = now.Add(v.wait)
		v.again()
	}
	return v.failed
}

func (v *voice) leave(types ...string) {
	v.mu.Lock()
	defer v.mu.Unlock()
	v.send(v.about.farewell(types...))
	v.conn.Close()
}

func (v *voice) say() {
	v.spoken = time.Now()
	v.send(v.about.records(v.at.prefix.Addr(), v.open))
}

func (v *voice) send(message []byte, err error) {
	if err == nil {
		_, err = v.conn.WriteToUDP(message, group)
	}
	if err != nil {
		v.failed = err
	}
}
