package printer

import "testing"

func TestAddress(t *testing.T) {
	for typed, want := range map[string]string{
		" 192.168.1.50 ": "192.168.1.50:9100", "printer.lan": "printer.lan:9100", "10.0.0.5:9101": "10.0.0.5:9101",
		"fe80::1": "[fe80::1]:9100", "": "", "two words": "", "host:0": "", "http://x": "", "a/b": "", "x@y": "",
	} {
		if got, err := Address(typed); got != want || (err == nil) != (want != "") {
			t.Errorf("%q: %q %v, want %q", typed, got, err, want)
		}
	}
}
