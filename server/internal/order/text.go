package order

import (
	"strings"
	"unicode"
	"unicode/utf8"

	"golang.org/x/text/cases"
	"golang.org/x/text/language"
)

// Upper and Lower apply the full Unicode case mappings (ß becomes SS), as the
// app's uppercase and lowercase do.
func Upper(s string) string { return cases.Upper(language.Und).String(s) }

// Lower is the lowercase counterpart of Upper.
func Lower(s string) string { return cases.Lower(language.Und).String(s) }

// IsSpace matches Kotlin's idea of whitespace.
func IsSpace(r rune) bool {
	return (r >= 0x09 && r <= 0x0D) || (r >= 0x1C && r <= 0x1F) ||
		unicode.In(r, unicode.Zs, unicode.Zl, unicode.Zp)
}

// Trim removes leading and trailing whitespace.
func Trim(s string) string { return strings.TrimFunc(s, IsSpace) }

func isStripped(r rune) bool { return unicode.IsControl(r) || r == 0x2028 || r == 0x2029 }

// StripControls removes control characters and line separators.
func StripControls(s string) string {
	return strings.Map(func(r rune) rune {
		if isStripped(r) {
			return -1
		}
		return r
	}, s)
}

func takeRunes(s string, n int) string {
	count := 0
	for i := range s {
		if count == n {
			return s[:i]
		}
		count++
	}
	return s
}

// CleanCustomerName strips controls and keeps at most 80 code points.
func CleanCustomerName(input string) string {
	return takeRunes(StripControls(input), MaxCustomerName)
}

// TypedCustomerName is the cleaned name with the first letter capitalized.
func TypedCustomerName(input string) string {
	clean := CleanCustomerName(input)
	if clean == "" {
		return clean
	}
	first, size := utf8.DecodeRuneInString(clean)
	return string(unicode.ToUpper(first)) + clean[size:]
}

// SubmittedCustomerName is the name as submitted, or nil when blank.
func SubmittedCustomerName(input string) *string {
	name := Trim(TypedCustomerName(Trim(input)))
	if name == "" {
		return nil
	}
	return &name
}

// ParseChoiceName validates a protein or side name: trimmed, 1–40 printable
// code points.
func ParseChoiceName(input string) (string, error) {
	clean := Trim(input)
	if clean == "" || utf8.RuneCountInString(clean) > MaxChoiceName || clean != StripControls(clean) {
		return "", Refuse("Names must be 1–%d printable characters.", MaxChoiceName)
	}
	return clean, nil
}
