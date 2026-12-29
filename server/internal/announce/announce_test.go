package announce

import (
	"net"
	"net/netip"
	"slices"
	"strings"
	"testing"
	"time"

	"golang.org/x/net/dns/dnsmessage"
)

var about = Station{Name: "José’s station", ID: "ab+/EFGHIJKLMNOP", Address: &net.TCPAddr{Port: 8443}}

func ask(t *testing.T, name string, class dnsmessage.Class) []byte {
	t.Helper()
	m := dnsmessage.Message{Questions: []dnsmessage.Question{
		{Name: dnsmessage.MustNewName("_other._tcp.local."), Type: dnsmessage.TypePTR, Class: dnsmessage.ClassINET},
		{Name: dnsmessage.MustNewName(name), Type: dnsmessage.TypePTR, Class: class},
	}}
	data, err := m.Pack()
	if err != nil {
		t.Fatal(err)
	}
	return data
}

func read(t *testing.T, data []byte, err error) dnsmessage.Message {
	t.Helper()
	var m dnsmessage.Message
	if err == nil {
		err = m.Unpack(data)
	}
	if err != nil {
		t.Fatal(err)
	}
	return m
}

func TestJoiningIsAnsweredOnlyWhileOpen(t *testing.T) {
	for name, want := range map[string][2]bool{
		sharing:                             {true, true},
		strings.ToUpper(sharing):            {true, true},
		about.label() + "." + sharing:       {true, true},
		about.label() + ".local.":           {true, true},
		joinable:                            {false, true},
		about.label() + "." + joinable:      {false, true},
		"orderpad-someone-else._tcp.local.": {false, false},
	} {
		for i, open := range []bool{false, true} {
			for _, class := range []dnsmessage.Class{dnsmessage.ClassINET, dnsmessage.ClassINET | unicast} {
				if got := about.wants(ask(t, name, class), open); got != want[i] {
					t.Errorf("%s with open %v: %v", name, open, got)
				}
			}
		}
	}
	for _, junk := range [][]byte{nil, {1, 2, 3}, make([]byte, 12), []byte(strings.Repeat("\xff", 600))} {
		if about.wants(junk, true) {
			t.Error("answered junk")
		}
	}
	answer, _ := about.records(netip.MustParseAddr("10.0.0.2"), true)
	if about.wants(answer, true) {
		t.Error("answered an answer")
	}
}

func TestWhatIsAnnounced(t *testing.T) {
	for _, open := range []bool{false, true} {
		data, err := about.records(netip.MustParseAddr("10.0.0.2"), open)
		m := read(t, data, err)
		if !m.Response || !m.Authoritative || len(data) > 1400 {
			t.Fatal(m.Header, len(data))
		}
		types := map[string]bool{}
		for _, r := range m.Answers {
			switch body := r.Body.(type) {
			case *dnsmessage.PTRResource:
				types[r.Header.Name.String()] = true
			case *dnsmessage.SRVResource:
				if body.Port != 8443 || body.Target.String() != about.label()+".local." {
					t.Error(body)
				}
			case *dnsmessage.TXTResource:
				if !slices.Equal(body.TXT, []string{"id=" + about.ID, "name=" + about.Name}) {
					t.Error(body.TXT)
				}
			case *dnsmessage.AResource:
				if body.A != [4]byte{10, 0, 0, 2} {
					t.Error(body.A)
				}
			}
		}
		if !types[sharing] || types[joinable] != open {
			t.Errorf("open %v: %v", open, types)
		}
	}
	data, err := about.farewell(joinable)
	bye := read(t, data, err)
	if len(bye.Answers) != 1 || bye.Answers[0].Header.TTL != 0 || bye.Answers[0].Header.Name.String() != joinable {
		t.Error(bye.Answers)
	}
}

func TestNamesAreFitToShow(t *testing.T) {
	for typed, want := range map[string]string{
		" Kitchen\n ": "Kitchen", "a\u202eb\xff": "ab", strings.Repeat("é", 40): strings.Repeat("é", 30),
	} {
		if got := cleanName(typed); got != want {
			t.Errorf("%q: %q", typed, got)
		}
	}
}

func TestNothingIsAnnouncedForThisComputerAlone(t *testing.T) {
	if found := places(net.IPv4(127, 0, 0, 1)); len(found) != 0 {
		t.Error(found)
	}
}

func TestAChangeIsSaidLessAndLessOften(t *testing.T) {
	v := &voice{}
	said := []int{}
	begin := time.Now()
	second := 0
	v.start(func() { said = append(said, second) }, sayings)
	for second = 1; second <= 300; second++ {
		if err := v.repeat(begin.Add(time.Duration(second) * time.Second)); err != nil {
			t.Fatal(err)
		}
	}
	if want := []int{0, 1, 3, 7, 15, 31, 63, 127}; !slices.Equal(said, want) {
		t.Errorf("got %v, want %v", said, want)
	}
}
