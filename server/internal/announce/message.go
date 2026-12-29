package announce

import (
	"encoding/hex"
	"net/netip"
	"strings"

	"golang.org/x/net/dns/dnsmessage"
)

// The app's Nearby.kt looks for the same types and attributes.
const (
	// sharing is announced all the time, for tablets that joined to follow the
	// station to a new address.
	sharing = "_orderpad._tcp.local."
	// joinable is announced only while a tablet can join, and is what the app lists.
	joinable = "_orderpad-join._tcp.local."

	browse = "_services._dns-sd._udp.local."

	ttl = 120 // seconds
	// flush marks a record that nobody else has, so it replaces what was heard before.
	flush = dnsmessage.ClassINET | 1<<15
	// unicast is the bit of a question that allows an answer to the asker alone.
	// Everyone gets the answer instead, which is allowed too.
	unicast = 1 << 15
)

// label is the station's name in DNS. It is never shown: it only has to differ
// from any other station's, whatever people named them.
func (s Station) label() string { return "orderpad-" + hex.EncodeToString([]byte(s.ID))[:20] }

func (s Station) types(open bool) []string {
	if open {
		return []string{sharing, joinable}
	}
	return []string{sharing}
}

// wants reports whether message asks for something this station answers.
func (s Station) wants(message []byte, open bool) bool {
	var p dnsmessage.Parser
	header, err := p.Start(message)
	if err != nil || header.Response {
		return false
	}
	names := []string{browse, s.label() + ".local."}
	for _, t := range s.types(open) {
		names = append(names, t, s.label()+"."+t)
	}
	for {
		question, err := p.Question()
		if err != nil {
			return false
		}
		if class := question.Class &^ unicast; class != dnsmessage.ClassINET && class != dnsmessage.ClassANY {
			continue
		}
		for _, name := range names {
			if strings.EqualFold(question.Name.String(), name) {
				return true
			}
		}
	}
}

// records is everything there is to know about the station at one address, so one
// answer does for any question.
func (s Station) records(at netip.Addr, open bool) ([]byte, error) {
	host, err := dnsmessage.NewName(s.label() + ".local.")
	if err != nil {
		return nil, err
	}
	b := builder{Builder: dnsmessage.NewBuilder(nil, dnsmessage.Header{Response: true, Authoritative: true})}
	b.EnableCompression()
	b.keep(b.StartAnswers())
	for _, t := range s.types(open) {
		kind, instance := dnsmessage.MustNewName(t), dnsmessage.MustNewName(s.label()+"."+t)
		b.keep(b.PTRResource(shared(dnsmessage.MustNewName(browse), ttl), dnsmessage.PTRResource{PTR: kind}))
		b.keep(b.PTRResource(shared(kind, ttl), dnsmessage.PTRResource{PTR: instance}))
		b.keep(b.SRVResource(own(instance), dnsmessage.SRVResource{Port: uint16(s.Address.Port), Target: host}))
		b.keep(b.TXTResource(own(instance), dnsmessage.TXTResource{TXT: []string{"id=" + s.ID, "name=" + s.Name}}))
	}
	b.keep(b.AResource(own(host), dnsmessage.AResource{A: at.As4()}))
	return b.finish()
}

// farewell takes the station off the lists of those types.
func (s Station) farewell(types ...string) ([]byte, error) {
	b := builder{Builder: dnsmessage.NewBuilder(nil, dnsmessage.Header{Response: true, Authoritative: true})}
	b.keep(b.StartAnswers())
	for _, t := range types {
		instance := dnsmessage.MustNewName(s.label() + "." + t)
		b.keep(b.PTRResource(shared(dnsmessage.MustNewName(t), 0), dnsmessage.PTRResource{PTR: instance}))
	}
	return b.finish()
}

func shared(name dnsmessage.Name, seconds uint32) dnsmessage.ResourceHeader {
	return dnsmessage.ResourceHeader{Name: name, Class: dnsmessage.ClassINET, TTL: seconds}
}

func own(name dnsmessage.Name) dnsmessage.ResourceHeader {
	return dnsmessage.ResourceHeader{Name: name, Class: flush, TTL: ttl}
}

// builder keeps the first error until the end.
type builder struct {
	dnsmessage.Builder
	err error
}

func (b *builder) keep(err error) {
	if b.err == nil {
		b.err = err
	}
}

func (b *builder) finish() ([]byte, error) {
	if b.err != nil {
		return nil, b.err
	}
	return b.Finish()
}
