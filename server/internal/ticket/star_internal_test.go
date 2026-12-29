package ticket

import (
	"bytes"
	"testing"
)

func TestAPictureCannotEndTheDocument(t *testing.T) {
	row := append([]byte{0xFF}, append(bytes.Clone(starEnd), 0xFF)...)
	got := withoutEnd(row)
	if bytes.Contains(got, starEnd[:4]) || len(got) != len(row) {
		t.Errorf("% X", got)
	}
	if plain := []byte{0x1B, 0x1D, 0x03, 0x05}; !bytes.Equal(withoutEnd(plain), plain) {
		t.Error("changed a row for nothing")
	}
}
