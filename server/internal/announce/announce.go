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
	a := &announcer{Station: about, open: open, log: log, voices: map[place]*voice{}, failed: map[place]string{}}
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
	failed map[place]string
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
		// What is sent can get lost, so each change is said twice.
		for _, v := range a.voices {
			v.repeat()
		}
		if now := a.open(); now != open {
			open = now
			for _, v := range a.voices {
				v.change(open)
			}
		}
		if time.Since(looked) >= addressesEvery {
			a.look(open)
			looked = time.Now()
		}
	}
}

// look starts on networks that are new and ends on those that are gone.
func (a *announcer) look(open bool) {
	found := places(a.Address.IP)
	for at, v := range a.voices {
		if !slices.Contains(found, at) {
			v.leave(sharing, joinable)
			delete(a.voices, at)
		}
	}
	for _, at := range found {
		if a.voices[at] != nil {
			continue
		}
		v, err := speak(a.Station, at, open)
		if err != nil {
			// Once for each reason, not every few seconds.
			if a.failed[at] != err.Error() {
				a.failed[at] = err.Error()
				a.log.Warn("the station can't be announced on a network", "error", err)
			}
			continue
		}
		delete(a.failed, at)
		a.voices[at] = v
		a.log.Info("station announced", "name", a.Name, "address", at.prefix.Addr().String())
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
	again  func()
	spoken time.Time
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
	v.say()
	v.again = v.say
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

// change says whether a tablet can join.
func (v *voice) change(open bool) {
	v.mu.Lock()
	defer v.mu.Unlock()
	v.open = open
	v.again = v.say
	if !open {
		v.again = func() { v.send(v.about.farewell(joinable)) }
	}
	v.again()
}

func (v *voice) repeat() {
	v.mu.Lock()
	defer v.mu.Unlock()
	if v.again != nil {
		v.again()
		v.again = nil
	}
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

// send tries once. A tablet that is looking asks again.
func (v *voice) send(message []byte, err error) {
	if err == nil {
		_, _ = v.conn.WriteToUDP(message, group)
	}
}
