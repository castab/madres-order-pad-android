// Package ticket lays out what goes on paper and encodes it for the printer. It is
// held to the fixtures in testdata/golden byte for byte. It began as a port of the
// Android app's formatter; the kitchen ticket has since been laid out anew.
package ticket

import (
	"strings"
	"unicode"
	"unicode/utf8"

	"golang.org/x/text/unicode/norm"
)

var punctuation = map[rune]string{
	0x2018: "'", 0x2019: "'", 0x201C: "\"", 0x201D: "\"",
	0x2013: "-", 0x2014: "-", 0x2026: "...", 0x00A0: " ", 0x2022: "·",
}

// The WPC1252 characters that live in 0x80–0x9F.
var highRange = map[rune]byte{
	0x20AC: 0x80, 0x201A: 0x82, 0x0192: 0x83, 0x201E: 0x84, 0x2020: 0x86,
	0x2021: 0x87, 0x02C6: 0x88, 0x2030: 0x89, 0x0160: 0x8A, 0x2039: 0x8B,
	0x0152: 0x8C, 0x017D: 0x8E, 0x02DC: 0x98, 0x2122: 0x99, 0x0161: 0x9A,
	0x203A: 0x9B, 0x0153: 0x9C, 0x017E: 0x9E, 0x0178: 0x9F,
}

func byteFor(r rune) (byte, bool) {
	if (r >= 0x20 && r <= 0x7E) || (r >= 0xA0 && r <= 0xFF) {
		return byte(r), true
	}
	b, ok := highRange[r]
	return b, ok
}

// Sanitize turns staff-entered text into printer text: one code point is one
// column is one WPC1252 byte, and no control byte survives, so names can't
// inject commands. Characters the printer can't draw lose their accents when
// that gives a printable letter, and otherwise print as "?".
func Sanitize(value string) string {
	var out strings.Builder
	for _, r := range norm.NFC.String(value) {
		switch {
		case r == 0x2028 || r == 0x2029 || unicode.In(r, unicode.Cc, unicode.Cf):
		case punctuation[r] != "":
			out.WriteString(punctuation[r])
		default:
			if _, ok := byteFor(r); ok {
				out.WriteRune(r)
			} else {
				out.WriteString(unaccented(r))
			}
		}
	}
	return out.String()
}

func unaccented(r rune) string {
	// A stray combining mark has nothing to sit on.
	if unicode.Is(unicode.Mn, r) {
		return ""
	}
	base, _ := utf8.DecodeRuneInString(norm.NFD.String(string(r)))
	if _, ok := byteFor(base); ok && base != r {
		return string(base)
	}
	return "?"
}

// Encode returns the bytes for already sanitized text.
func Encode(sanitized string) []byte {
	out := make([]byte, 0, len(sanitized))
	for _, r := range sanitized {
		b, ok := byteFor(r)
		if !ok {
			b = '?'
		}
		out = append(out, b)
	}
	return out
}

// Only ASCII whitespace separates words.
func isWordBreak(r rune) bool { return r == ' ' || (r >= '\t' && r <= '\r') }

// Wrap breaks at spaces, and inside uninterrupted words, without splitting a
// code point.
func Wrap(value string, columns int) []string {
	if columns < 1 {
		columns = 1
	}
	lines := []string{}
	var line []rune
	for _, word := range strings.FieldsFunc(value, isWordBreak) {
		points := []rune(word)
		if len(line) > 0 && len(line)+len(points)+1 > columns {
			lines = append(lines, string(line))
			line = nil
		}
		for len(points) > columns {
			lines = append(lines, string(points[:columns]))
			points = points[columns:]
		}
		if len(points) > 0 {
			if len(line) > 0 {
				line = append(line, ' ')
			}
			line = append(line, points...)
		}
	}
	if len(line) > 0 {
		lines = append(lines, string(line))
	}
	return lines
}
